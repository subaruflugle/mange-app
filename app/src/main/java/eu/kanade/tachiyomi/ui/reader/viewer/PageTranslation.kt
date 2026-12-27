package eu.kanade.tachiyomi.ui.reader.viewer

import android.content.Context
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kone.app.di.appGraph
import java.io.InputStream

/**
 * The page as the reader should draw it.
 *
 * While translation is on this waits for the page's translation and hands that over in place of the original;
 * when translation is off, or the page could not be translated, the page is drawn as it always was.
 */
internal fun translatedStream(context: Context, page: ReaderPage): (() -> InputStream)? {
    val controller = context.appGraph.translationController
    if (!controller.mode.value) return null
    val chapterId = page.chapter.chapter.id
    val index = page.index
    return {
        controller.streamFor(chapterId, index) { page.stream?.invoke() }
            ?: page.stream?.invoke()
            ?: error("no image for page ${page.index}")
    }
}
