package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository
import kotlin.time.Instant

/**
 * Turns the account's history records into the reading history this device keeps.
 *
 * A record is matched to a local work by the same title id the ratings use, and to a local chapter by its
 * number (or its name). The newest record wins: an entry that is older than what is already on the device
 * leaves it alone, and a chapter that is already in the history is updated rather than added twice.
 */
@Inject
@SingleIn(AppScope::class)
class HistorySync(
    private val api: CommunityApi,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
) {

    /** Pulls the account's history and merges it into the local one. Returns how many entries were merged. */
    suspend fun importFromAccount(): Int = import(api.allHistory())

    /** Merges [records] into the local history. Returns how many entries were merged. */
    suspend fun import(records: List<HistoryRecord>): Int = withContext(Dispatchers.IO) {
        if (records.isEmpty() || !api.isSignedIn) return@withContext 0

        val localWorks = (mangaRepository.getFavorites() + mangaRepository.getReadMangaNotInLibrary())
            .distinctBy { it.id }
        if (localWorks.isEmpty()) return@withContext 0

        val worksById = localWorks.associateBy { api.workIdOf(it.title) }
        val workIds = worksById.values.map { it.id }
        val chaptersByManga = chapterRepository.getChaptersByMangaIds(workIds)
        val historyByManga = historyRepository.getHistoryByMangaIds(workIds)

        var merged = 0
        records.forEach { record ->
            val manga = worksById[record.workId ?: api.workIdOf(record.title)] ?: return@forEach
            val chapter = matchChapter(chaptersByManga[manga.id].orEmpty(), record.chapter) ?: return@forEach
            val readAt = Instant.fromEpochMilliseconds(record.updatedAt ?: return@forEach)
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

    /**
     * The local chapter [wanted] points at: the same number when both know it, otherwise the same name. A
     * record that names no chapter that exists here is left out rather than pinned to a chapter it isn't.
     */
    private fun matchChapter(chapters: List<Chapter>, wanted: HistoryChapter?): Chapter? {
        if (chapters.isEmpty() || wanted == null) return null

        val number = wanted.number?.toDoubleOrNull()
        if (number != null) {
            chapters.firstOrNull { it.isRecognizedNumber && it.chapterNumber == number }?.let { return it }
        }
        val name = wanted.name
        if (!name.isNullOrBlank()) {
            chapters.firstOrNull { it.name == name }?.let { return it }
        }
        return null
    }
}
