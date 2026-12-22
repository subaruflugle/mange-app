package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.time.Instant

/**
 * Brings the library and the reading positions Koma left in its own backup on the account over to this device.
 *
 * Koma saves its data as a zip of JSON sections. The parts of it that mean something here are `categories` (the
 * shelves), `favourites` (the library, with the shelf each work sits on) and `history` (what was read, and how
 * far). A work whose source is not installed here is still kept, under a stand-in source, so that the library
 * and the history show it instead of dropping it; nothing can be read from that source, and the screens send it
 * to a search instead.
 *
 * There is nothing in the backup about downloaded files - it holds no file names or paths - so downloads cannot
 * be brought over, and this does not pretend otherwise.
 *
 * It runs once per device and leaves what kone already holds alone: a work it already has is not added twice, and
 * a reading position older than the one on the device does not replace it.
 */
@Inject
@SingleIn(AppScope::class)
class KomaBackupImport(
    private val api: CommunityApi,
    private val historySync: HistorySync,
    private val mangaRepository: MangaRepository,
    private val categoryRepository: CategoryRepository,
    private val sourceManager: SourceManager,
    preferenceStore: PreferenceStore,
) {

    private val imported = preferenceStore.getBoolean(Preference.privateKey(IMPORTED_KEY), false)

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        allowSpecialFloatingPointValues = true
    }

    /**
     * Reads the backup Koma left on the account and imports the library, the shelves and the history from it.
     * Returns how many works it added. It does nothing once it has run, and nothing at all while the account has
     * no backup to read.
     */
    suspend fun import(): Int = withContext(Dispatchers.IO) {
        if (!api.isSignedIn || imported.get()) return@withContext 0

        val backup = try {
            api.savedProgress()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The account may answer next time, so this stays undone
            logcat(LogPriority.ERROR, e)
            return@withContext 0
        }
        if (backup == null) return@withContext 0

        val sections = readSections(backup)
        if (sections.isEmpty) return@withContext 0

        val sources = sourceManager.getAll().associateBy { it.name.lowercase(Locale.ROOT) }
        val shelves = importCategories(sections.categories)
        val added = importFavourites(sections.favourites, shelves, sources)
        val read = historySync.import(sections.history.mapNotNull { it.positionOf(api) })

        imported.set(true)
        added + read
    }

    /** The sections of the backup this reads, by the name Koma gave each one. */
    private fun readSections(backup: ByteArray): Sections {
        val entries = runCatching {
            ZipInputStream(backup.inputStream()).use { zip ->
                val found = HashMap<String, String>()
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name.replace('\\', '/').substringAfterLast('/').removeSuffix(".json")
                    if (name in WANTED) found[name] = zip.readBytes().toString(Charsets.UTF_8)
                    entry = zip.nextEntry
                }
                found
            }
        }.getOrNull().orEmpty()

        return Sections(
            categories = entries["categories"].orEmpty().objects(),
            favourites = entries["favourites"].orEmpty().objects(),
            history = entries["history"].orEmpty().objects(),
        )
    }

    /** The shelves, created here when this device does not have one of that name. Koma's id to this device's id. */
    private suspend fun importCategories(entries: List<JsonObject>): Map<Long, Long> {
        if (entries.isEmpty()) return emptyMap()

        val existing = categoryRepository.getAll().associateBy { it.name.lowercase(Locale.ROOT) }.toMutableMap()
        val shelves = HashMap<Long, Long>()
        entries.forEach { entry ->
            val id = entry.long("category_id") ?: return@forEach
            val title = entry.string("title")?.takeIf { it.isNotBlank() } ?: return@forEach
            val known = existing[title.lowercase(Locale.ROOT)]
            if (known != null) {
                shelves[id] = known.id
                return@forEach
            }
            categoryRepository.insert(NewCategory(name = title, flags = 0L))
            // The insert does not answer with the row, so the shelf is read back by the name just written
            categoryRepository.getAll()
                .firstOrNull { it.name.equals(title, ignoreCase = true) }
                ?.let { created ->
                    existing[title.lowercase(Locale.ROOT)] = created
                    shelves[id] = created.id
                }
        }
        return shelves
    }

    /** The library: each work is added once, marked as a favourite, and put on the shelves it sat on in Koma. */
    private suspend fun importFavourites(
        entries: List<JsonObject>,
        shelves: Map<Long, Long>,
        sources: Map<String, Source>,
    ): Int {
        if (entries.isEmpty()) return 0

        var added = 0
        entries.forEach { entry ->
            val manga = entry["manga"] as? JsonObject ?: return@forEach
            val work = manga.workOf(api, entry.long("created_at") ?: System.currentTimeMillis())
                ?: return@forEach
            val sourceId = sourceIdOf(work.sourceName, sources)
            val url = work.mangaUrl?.takeIf { it.isNotBlank() } ?: "kone-koma://${work.workId}"

            val known = mangaRepository.getMangaByUrlAndSourceId(url, sourceId)
            val stub = work.toStubManga(sourceId, favoriteAt = Instant.fromEpochMilliseconds(work.readAt))
            val stored = known ?: mangaRepository.insertNetworkManga(listOf(stub))
                .firstOrNull()
                ?.also { added++ }
                ?: return@forEach

            if (known != null && !known.favorite) {
                // Already on the device from before: it only needs the library mark Koma had on it
                val favoriteAt = Instant.fromEpochMilliseconds(work.readAt)
                mangaRepository.update(MangaUpdate(known.id) { this.favoriteAt = favoriteAt })
            }
            val categoryIds = listOfNotNull(entry.long("category_id")?.let { shelves[it] }).filter { it > 0 }
            if (categoryIds.isNotEmpty()) {
                mangaRepository.setMangaCategories(stored.id, categoryIds)
            }
        }
        return added
    }

    /** One section's entries, or nothing when it is not there. */
    private fun String.objects(): List<JsonObject> = runCatching {
        json.parseToJsonElement(this).jsonArray.mapNotNull { it as? JsonObject }
    }.getOrNull().orEmpty()

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    /** A work as Koma saved it, read into the shape the history import already understands. */
    private fun JsonObject.workOf(api: CommunityApi, readAt: Long = 0L): ImportedHistory? {
        val title = string("title")?.takeIf { it.isNotBlank() } ?: return null
        val tags = (this["tags"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.string("title")?.takeIf(String::isNotBlank) }
            .orEmpty()
        return ImportedHistory(
            workId = api.workIdOf(title),
            title = title,
            sourceName = string("source"),
            mangaUrl = string("url"),
            cover = string("cover_url"),
            author = string("author"),
            genre = tags,
            readAt = readAt,
        )
    }

    /** A reading position as Koma saved it: the work, how far in, and when. */
    private fun JsonObject.positionOf(api: CommunityApi): ImportedHistory? {
        val manga = this["manga"] as? JsonObject ?: return null
        val readAt = long("updated_at")?.takeIf { it > 0L } ?: return null
        val work = manga.workOf(api, readAt) ?: return null
        return work.copy(
            page = int("page")?.takeIf { it >= 0 },
            percent = double("percent")?.takeIf { it in 0.0..1.0 },
        )
    }

    private class Sections(
        val categories: List<JsonObject>,
        val favourites: List<JsonObject>,
        val history: List<JsonObject>,
    ) {
        val isEmpty: Boolean
            get() = categories.isEmpty() && favourites.isEmpty() && history.isEmpty()
    }

    private companion object {
        const val IMPORTED_KEY = "community_koma_backup_imported"
        val WANTED = setOf("categories", "favourites", "history")
    }
}
