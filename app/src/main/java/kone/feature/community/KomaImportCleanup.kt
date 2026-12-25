package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * Takes out what kone once brought over from Koma.
 *
 * An older build copied Koma's reading history into the account's record store and from there into this device's
 * history. Those records are the only ones that say `source: "koma"` - kone writes `"kone"` - so they can be
 * picked out exactly rather than guessed at.
 *
 * It runs once. The account's records go first, so a fresh install can no longer read them back in, and then the
 * rows those records created on this device go with them. A row is only removed when the work, the chapter and
 * the very time the record carries all match: anything that does not match all three is left alone.
 */
@Inject
@SingleIn(AppScope::class)
class KomaImportCleanup(
    private val api: CommunityApi,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    preferenceStore: PreferenceStore,
) {

    private val done = preferenceStore.getBoolean(Preference.privateKey(DONE_KEY), false)

    /**
     * Removes the account's Koma records and the history rows they put on this device, and answers how many
     * records it took off the account. It does nothing once it has run, and nothing while it is signed out.
     */
    suspend fun run(): Int = withContext(Dispatchers.IO) {
        if (!api.isSignedIn || done.get()) return@withContext 0

        val records = try {
            api.allHistory()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The account may answer next time, so this stays undone
            logcat(LogPriority.ERROR, e)
            return@withContext 0
        }

        val fromKoma = records.filter { it.source.equals(SOURCE_KOMA, ignoreCase = true) }
        if (fromKoma.isEmpty()) {
            done.set(true)
            return@withContext 0
        }

        // A record with no work id is one this cannot name on the account, so it is left where it is
        val targets = fromKoma.mapNotNull { record -> record.workId?.let { it to record } }
        val deleted = ArrayList<HistoryRecord>(targets.size)
        for ((workId, record) in targets) {
            try {
                api.deleteHistory(workId)
                deleted += record
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One record that would not go does not stop the rest
                logcat(LogPriority.ERROR, e)
            }
        }

        val reset = forgetLocally(deleted)
        // Only a pass that took every record off the account is finished; a partial one is tried again
        if (deleted.size == targets.size) done.set(true)
        logcat { "Koma import removed: ${deleted.size} account records, $reset local history rows" }
        deleted.size
    }

    /** The rows on this device that one of these records wrote, matched by work, chapter and time. */
    private suspend fun forgetLocally(records: List<HistoryRecord>): Int {
        val works = (mangaRepository.getFavorites() + mangaRepository.getReadMangaNotInLibrary())
            .distinctBy { it.id }
            .associateBy { api.workIdOf(it.title) }

        var reset = 0
        for (record in records) {
            val at = record.updatedAt?.takeIf { it > 0 } ?: continue
            val workId = record.workId ?: continue
            val manga = works[workId] ?: continue
            val chapter = matchChapter(chapterRepository.getChapterByMangaId(manga.id), record) ?: continue
            val row = historyRepository.getHistoryByMangaId(manga.id)
                .firstOrNull { it.chapterId == chapter.id && it.readAt?.toEpochMilliseconds() == at }
                ?: continue
            historyRepository.resetHistory(row.id)
            reset++
        }
        if (reset > 0) {
            // A reset row keeps its place for the stats but leaves the history screen; the row itself can go
            historyRepository.deleteResetHistory()
        }
        return reset
    }

    /** The chapter a record names: the same URL first, then the same number, then the same name. */
    private fun matchChapter(chapters: List<Chapter>, record: HistoryRecord): Chapter? {
        if (chapters.isEmpty()) return null
        val wanted = record.chapter ?: return null

        wanted.url?.takeIf { it.isNotBlank() }?.let { url ->
            chapters.firstOrNull { it.url == url }?.let { return it }
        }
        wanted.number?.takeIf { it.isNotBlank() }?.toDoubleOrNull()?.let { number ->
            chapters.firstOrNull { it.isRecognizedNumber && it.chapterNumber == number }?.let { return it }
        }
        wanted.name?.takeIf { it.isNotBlank() }?.let { name ->
            chapters.firstOrNull { it.name == name }?.let { return it }
        }
        return null
    }

    private companion object {
        const val DONE_KEY = "community_koma_import_removed"
        const val SOURCE_KOMA = "koma"
    }
}
