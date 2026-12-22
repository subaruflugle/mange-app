package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * Where a reading position points on this device, so that tapping one opens what the reader can actually show.
 *
 * A position read here knows its chapter and its page, and opens in the reader at that page. A position that
 * came over from Koma may name a chapter this device has not fetched yet, or only the work: then the work is
 * opened so its own source can name its chapters, and only a work with no readable source at all is sent to a
 * search instead.
 */
@Inject
@SingleIn(AppScope::class)
class ReadingPositions(
    private val api: CommunityApi,
    private val getManga: GetManga,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
) {

    /** What tapping a position should open. */
    sealed interface Target {
        /** A chapter this device can read, from the page it was left on. */
        data class InChapter(val manga: Manga, val chapter: Chapter) : Target

        /** The work itself, for a position whose chapter this device cannot name yet. */
        data class AtWork(val mangaId: Long) : Target

        /** Nothing this device can open: the work has to be looked for. */
        data class AtSearch(val title: String) : Target
    }

    /** Where a position the account holds points here. */
    suspend fun targetOf(record: HistoryRecord): Target = withContext(Dispatchers.IO) {
        val title = record.title
        if (title.isBlank()) return@withContext Target.AtSearch(title)

        val workId = record.workId ?: api.workIdOf(title)
        val manga = works().firstOrNull { api.workIdOf(it.title) == workId }
            ?: return@withContext Target.AtSearch(title)
        if (manga.source < 0) return@withContext Target.AtSearch(title)

        val chapter = matchChapter(chapterRepository.getChapterByMangaId(manga.id), record.chapter)
        if (chapter != null) Target.InChapter(manga, chapter) else Target.AtWork(manga.id)
    }

    /** Where the work a history row names points here. */
    suspend fun workTargetOf(mangaId: Long): Target = withContext(Dispatchers.IO) {
        val manga = getManga.await(mangaId) ?: return@withContext Target.AtSearch("")
        if (manga.source < 0) return@withContext Target.AtSearch(manga.title)
        Target.AtWork(manga.id)
    }

    /** Where the chapter a history row names points here. */
    suspend fun chapterTargetOf(mangaId: Long, chapterId: Long): Target = withContext(Dispatchers.IO) {
        val manga = getManga.await(mangaId) ?: return@withContext Target.AtSearch("")
        if (manga.source < 0) return@withContext Target.AtSearch(manga.title)

        val chapter = chapterRepository.getChapterById(chapterId) ?: return@withContext Target.AtWork(mangaId)
        // A chapter that only stands in for a row in Koma's backup holds a page but no page list: the work has
        // to be opened so its source can name its own chapters
        if (chapter.isStandIn) return@withContext Target.AtWork(mangaId)
        Target.InChapter(manga, chapter)
    }

    /**
     * The chapter [wanted] names: the same URL when both know it, then the same number, then the same name.
     * A chapter that only stands in for one is never a match.
     */
    private fun matchChapter(chapters: List<Chapter>, wanted: HistoryChapter?): Chapter? {
        if (wanted == null || chapters.isEmpty()) return null
        val readable = chapters.filterNot { it.isStandIn }

        wanted.url?.takeIf { it.isNotBlank() }?.let { url ->
            readable.firstOrNull { it.url == url }?.let { return it }
        }
        wanted.number?.takeIf { it.isNotBlank() }?.toDoubleOrNull()?.let { number ->
            readable.firstOrNull { it.isRecognizedNumber && it.chapterNumber == number }?.let { return it }
        }
        wanted.name?.takeIf { it.isNotBlank() }?.let { name ->
            readable.firstOrNull { it.name == name }?.let { return it }
        }
        return null
    }

    /** Every work this device holds a position for, the ones with a readable source first. */
    private suspend fun works(): List<Manga> =
        (mangaRepository.getFavorites() + mangaRepository.getReadMangaNotInLibrary())
            .distinctBy { it.id }
            .sortedBy { it.source < 0 }

    private companion object {
        /** The URL every chapter that only stands in for a Koma row is given. */
        const val STAND_IN_URL = "kone-koma://"
    }

    private val Chapter.isStandIn: Boolean
        get() = url.startsWith(STAND_IN_URL)
}
