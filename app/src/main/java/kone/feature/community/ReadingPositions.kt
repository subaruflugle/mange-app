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

/**
 * Where a history row points on this device, so that tapping one opens what the reader can actually show.
 *
 * A row that names a chapter this device has not fetched yet, or only the work, opens the work so its own source
 * can name its chapters; a work with no readable source at all is sent to a search instead.
 */
@Inject
@SingleIn(AppScope::class)
class ReadingPositions(
    private val getManga: GetManga,
    private val chapterRepository: ChapterRepository,
) {

    /** What tapping a row should open. */
    sealed interface Target {
        /** A chapter this device can read, from the page it was left on. */
        data class InChapter(val manga: Manga, val chapter: Chapter) : Target

        /** The work itself, for a row whose chapter this device cannot name yet. */
        data class AtWork(val mangaId: Long) : Target

        /** Nothing this device can open: the work has to be looked for. */
        data class AtSearch(val title: String) : Target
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
        // A chapter that only stands in for a row holds a page but no page list: the work has to be opened so its
        // source can name its own chapters
        if (chapter.isStandIn) return@withContext Target.AtWork(mangaId)
        Target.InChapter(manga, chapter)
    }

    private companion object {
        /** The URL every chapter that only stands in for a row is given. */
        const val STAND_IN_URL = "kone-koma://"
    }

    private val Chapter.isStandIn: Boolean
        get() = url.startsWith(STAND_IN_URL)
}
