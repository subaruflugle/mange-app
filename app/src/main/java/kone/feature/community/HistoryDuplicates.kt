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
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository
import java.util.Locale

/**
 * Takes out the rows the old full pass wrote twice.
 *
 * Until this version the app imported the account's whole history every few seconds, and a work that was
 * already on the phone came back as a second row with the same time next to the first one. One reading is one
 * row: when the same work shows the same instant more than once, the row that still knows its chapter is kept
 * and the others are dropped, which is what the History screen then shows.
 *
 * It runs once per install and only touches rows it can match exactly - same work, same instant - so a history
 * that was never duplicated is left as it is.
 */
@Inject
@SingleIn(AppScope::class)
class HistoryDuplicates(
    private val mangaRepository: MangaRepository,
    private val historyRepository: HistoryRepository,
    preferenceStore: PreferenceStore,
) {

    private val cleaned = preferenceStore.getBoolean(Preference.privateKey(CLEANED_KEY), false)

    /** Drops the duplicate rows and returns how many went, or 0 when there was nothing to do. */
    suspend fun cleanOnce(): Int = withContext(Dispatchers.IO) {
        if (cleaned.get()) return@withContext 0

        val removed = try {
            removeDuplicates()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A history that cannot be read now is tried again on the next start
            logcat(LogPriority.ERROR, e)
            return@withContext 0
        }

        cleaned.set(true)
        removed
    }

    private suspend fun removeDuplicates(): Int {
        val works = (mangaRepository.getFavorites() + mangaRepository.getReadMangaNotInLibrary())
            .distinctBy { it.id }
        if (works.isEmpty()) return 0

        val historyByManga = historyRepository.getHistoryByMangaIds(works.map { it.id })
        if (historyByManga.isEmpty()) return 0

        val titles = works.associate { it.id to it.title.trim().lowercase(Locale.ROOT) }

        // One work at one instant is one reading: the first row of each pair is kept
        val kept = mutableSetOf<Pair<String, Long>>()
        val duplicates = mutableListOf<Long>()
        historyByManga.forEach { (mangaId, rows) ->
            val title = titles[mangaId] ?: return@forEach
            rows.sortedBy { it.id }.forEach row@{ row ->
                val readAt = row.readAt ?: return@row
                if (!kept.add(title to readAt.toEpochMilliseconds())) duplicates.add(row.id)
            }
        }

        if (duplicates.isEmpty()) return 0
        duplicates.forEach { historyRepository.resetHistory(it) }
        historyRepository.deleteResetHistory()
        return duplicates.size
    }

    private companion object {
        /** Set once the rows the old full pass duplicated have been taken out. */
        const val CLEANED_KEY = "community_history_duplicates_cleaned"
    }
}
