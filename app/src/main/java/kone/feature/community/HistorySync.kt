package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Instant

/**
 * Turns reading positions into the history this device keeps.
 *
 * A position is matched to a local work by the same title id the ratings use, and to a local chapter by its
 * number (or its name). When the work is not on the device at all, it is created from what the position knows
 * about it, with the source it names when that source is installed here, so that the work shows up in the
 * history instead of being dropped. The newest position wins: an entry older than what is already on the device
 * leaves it alone, and a chapter that is already in the history is updated rather than added twice.
 */
@Inject
@SingleIn(AppScope::class)
class HistorySync(
    private val api: CommunityApi,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val sourceManager: SourceManager,
) {

    /** The newest change the account has reported so far, so a later pull asks only for what came after it. */
    private var seenUntil: Long? = null

    /** Pulls all of the account's history and merges it into the local one. Returns how many entries were merged. */
    suspend fun importFromAccount(): Int = pull(since = null)

    /** Pulls what the account changed since the last pull, or all of its history when there was none yet. */
    suspend fun importChanges(): Int = pull(since = seenUntil)

    private suspend fun pull(since: Long?): Int {
        val changed = if (since == null) api.allHistory() else api.history(since = since).records
        val newest = changed.mapNotNull { it.serverUpdatedAt }.maxOrNull()
        val merged = importRecords(changed)
        seenUntil = newest?.let { maxOf(it, since ?: 0L) } ?: since
        return merged
    }

    private suspend fun importRecords(changed: List<HistoryRecord>): Int {
        if (changed.isEmpty()) return 0
        val covers = coversInKomaBackup()
        val records = changed.map(::fromAccount).map { record ->
            val cover = record.cover ?: covers[record.workId]
            if (cover.isNullOrBlank()) record else record.copy(cover = cover)
        }
        return import(records)
    }

    /**
     * The covers Koma's own backup carries, by the account's work id.
     *
     * The account's history records say what was read and how far, but not what the work looks like, so a row
     * built from one would have no picture. Koma's backup, which the account also holds, names the cover of every
     * work it saved, and this reads those instead of inventing one.
     */
    private suspend fun coversInKomaBackup(): Map<String, String> = try {
        val backup = api.savedProgress()
        val sections = backup?.let { KomaBackup.read(it) }
        if (sections == null) {
            emptyMap()
        } else {
            buildMap {
                (sections.history + sections.favourites).forEach { entry ->
                    val manga = entry["manga"] as? JsonObject ?: return@forEach
                    val title = (manga["title"] as? JsonPrimitive)?.contentOrNull
                    val cover = (manga["cover_url"] as? JsonPrimitive)?.contentOrNull
                    if (!title.isNullOrBlank() && !cover.isNullOrBlank()) {
                        put(api.workIdOf(title), cover)
                    }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Without the backup the rows simply have no picture, which is how they were before
        logcat(LogPriority.ERROR, e)
        emptyMap()
    }

    /** The account's own record of a position, as the import reads it. */
    fun fromAccount(record: HistoryRecord): ImportedHistory = ImportedHistory(
        workId = record.workId ?: api.workIdOf(record.title),
        title = record.title,
        sourceName = record.source,
        chapterName = record.chapter?.name,
        chapterNumber = record.chapter?.number,
        chapterUrl = record.chapter?.url,
        page = record.page,
        percent = record.percent,
        readAt = record.updatedAt ?: 0L,
    )

    /** Merges [records] into the local history. Returns how many entries were merged. */
    suspend fun import(records: List<ImportedHistory>): Int = withContext(Dispatchers.IO) {
        if (records.isEmpty() || !api.isSignedIn) return@withContext 0

        val localWorks = (mangaRepository.getFavorites() + mangaRepository.getReadMangaNotInLibrary())
            .distinctBy { it.id }
        val worksById = localWorks.associateBy { api.workIdOf(it.title) }.toMutableMap()
        val chaptersByManga = chapterRepository.getChaptersByMangaIds(localWorks.map { it.id }).toMutableMap()
        val historyByManga = historyRepository.getHistoryByMangaIds(localWorks.map { it.id }).toMutableMap()
        val sources = sourceManager.getAll().associateBy { it.name.lowercase() }

        var merged = 0
        records.forEach { record ->
            if (record.readAt <= 0L || record.title.isBlank()) return@forEach
            val manga = worksById[record.workId]
                ?: stubManga(record, sources)?.also {
                    worksById[record.workId] = it
                    chaptersByManga[it.id] = emptyList()
                    historyByManga[it.id] = emptyList()
                }
                ?: return@forEach
            val chapters = chaptersByManga[manga.id].orEmpty()
            val chapter = matchChapter(chapters, record) ?: stubChapter(manga, record) ?: return@forEach
            val readAt = Instant.fromEpochMilliseconds(record.readAt)
            val known = historyByManga[manga.id]?.firstOrNull { it.chapterId == chapter.id }?.readAt
            if (known != null && known >= readAt) return@forEach

            historyRepository.upsertHistory(HistoryUpdate(chapter.id, readAt, 0))
            record.page?.takeIf { it >= 0 && it != chapter.lastPageRead }?.let { page ->
                chapterRepository.update(ChapterUpdate(chapter.id) { lastPageRead = page })
            }
            merged++
        }
        merged
    }

    /** The work this device holds for [record], created from the record when it holds none. */
    private suspend fun stubManga(record: ImportedHistory, sources: Map<String, Source>): Manga? {
        val sourceId = sourceIdOf(record.sourceName, sources)
        val url = record.mangaUrl?.takeIf { it.isNotBlank() } ?: "kone-koma://${record.workId}"
        mangaRepository.getMangaByUrlAndSourceId(url, sourceId)?.let { known ->
            val cover = record.cover
            if (known.thumbnailUrl.isNullOrBlank() && !cover.isNullOrBlank()) {
                // A work imported before the cover was known: give it the picture rather than add it again
                val withCover = known.copy(thumbnailUrl = cover)
                return mangaRepository.insertNetworkManga(listOf(withCover)).firstOrNull() ?: withCover
            }
            return known
        }
        return mangaRepository.insertNetworkManga(listOf(record.toStubManga(sourceId, favoriteAt = null))).firstOrNull()
    }

    /**
     * A chapter standing in for the one the other app read. Koma saved the row that chapter sits in and not what
     * it is called, so the chapter carries no name and no number; the position inside it is kept.
     */
    private suspend fun stubChapter(manga: Manga, record: ImportedHistory): Chapter? {
        val stub = Chapter.create().copy(
            mangaId = manga.id,
            name = record.chapterName.orEmpty(),
            number = record.chapterNumber,
            url = record.chapterUrl?.takeIf { it.isNotBlank() } ?: "kone-koma://${record.workId}",
            dateFetch = Instant.fromEpochMilliseconds(record.readAt),
            sourceOrder = 0,
            lastPageRead = record.page?.coerceAtLeast(0) ?: 0,
        )
        return chapterRepository.updateFromRemote(emptyList(), listOf(stub), emptyList()).firstOrNull()
    }

    /**
     * The local chapter [wanted] points at: the same number when both know it, otherwise the same name. A
     * record that names no chapter that exists here is left out rather than pinned to a chapter it isn't.
     */
    private fun matchChapter(chapters: List<Chapter>, wanted: ImportedHistory): Chapter? {
        if (chapters.isEmpty()) return null

        val number = wanted.chapterNumber?.toDoubleOrNull()
        if (number != null) {
            chapters.firstOrNull { it.isRecognizedNumber && it.chapterNumber == number }?.let { return it }
        }
        val name = wanted.chapterName
        if (!name.isNullOrBlank()) {
            chapters.firstOrNull { it.name == name }?.let { return it }
        }
        return null
    }
}
