package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import java.util.zip.ZipInputStream

/**
 * Brings the reading history Koma keeps inside its own backup over into the account's history records.
 *
 * Koma saves its history in its backup zip at the old progress slot and never wrote the record store, so a
 * device that reads the records shows no history at all. The entries are pushed once per device; the server
 * keeps the newer record of each work, so pushing them again cannot undo a position read after the backup.
 */
@Inject
@SingleIn(AppScope::class)
class KomaHistoryMigration(
    private val api: CommunityApi,
    preferenceStore: PreferenceStore,
) {

    private val migrated = preferenceStore.getBoolean(Preference.privateKey(MIGRATED_KEY), false)

    private val json = Json {
        isLenient = true
        allowSpecialFloatingPointValues = true
        ignoreUnknownKeys = true
    }

    /**
     * Pushes the history in Koma's saved backup to the account and returns how many records it took. It does
     * nothing once it has run, and nothing at all while there is no backup to read.
     */
    suspend fun migrate(): Int = withContext(Dispatchers.IO) {
        if (!api.isSignedIn || migrated.get()) return@withContext 0

        val backup = try {
            api.savedProgress()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The account may answer next time, so this stays undone
            logcat(LogPriority.ERROR, e)
            return@withContext 0
        }
        // Nothing saved at the old slot yet: a backup that appears later is still brought over
        if (backup == null) return@withContext 0

        val records = historyEntries(backup).orEmpty().mapNotNull(::recordOf)

        var pushed = 0
        try {
            records.chunked(PUSH_MAX).forEach { batch ->
                pushed += api.pushHistory(batch).saved
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return@withContext 0
        }

        migrated.set(true)
        pushed
    }

    /** The `history` entry of a Koma backup, or null when the zip holds none or cannot be read. */
    private fun historyEntries(backup: ByteArray): List<JsonObject>? {
        val text = runCatching {
            ZipInputStream(backup.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null && entry.name.substringAfterLast('/') != HISTORY_ENTRY) {
                    entry = zip.nextEntry
                }
                entry?.let { zip.readBytes().toString(Charsets.UTF_8) }
            }
        }.getOrNull() ?: return null

        val entries = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonArray ?: return null
        return entries.mapNotNull { it as? JsonObject }
    }

    /** One Koma history entry as a record, or null when it names no work or no time to keep it at. */
    private fun recordOf(entry: JsonObject): JsonObject? {
        val manga = entry["manga"] as? JsonObject ?: return null
        val title = (manga["title"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val updatedAt = (entry["updated_at"] as? JsonPrimitive)?.longOrNull ?: return null
        val page = (entry["page"] as? JsonPrimitive)?.intOrNull
        val percent = (entry["percent"] as? JsonPrimitive)?.doubleOrNull
        // The entry names only the chapter row Koma kept, never what the chapter is called
        val chapterId = (entry["chapter_id"] as? JsonPrimitive)?.longOrNull

        return buildJsonObject {
            put("work_id", api.workIdOf(title))
            put("title", title)
            put("source", SOURCE_NAME)
            put("updated_at", updatedAt)
            page?.takeIf { it >= 0 }?.let { put("page", it) }
            percent?.takeIf { it in 0.0..1.0 }?.let { put("percent", it) }
            chapterId?.takeIf { it > 0 }?.let { id ->
                put("chapter", buildJsonObject { put("id", id.toString()) })
            }
        }
    }

    private companion object {
        const val MIGRATED_KEY = "community_koma_history_migrated"
        const val HISTORY_ENTRY = "history"
        const val SOURCE_NAME = "koma"

        /** The server takes 200 records in one call. */
        const val PUSH_MAX = 200
    }
}
