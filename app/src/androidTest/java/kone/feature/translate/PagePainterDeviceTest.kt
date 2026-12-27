package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A page of a chapter, read and painted on the phone itself by the reader's own code, and kept as a picture.
 *
 * The page is a real page image with four speech bubbles on it. The text on it is found by the same reader the
 * app uses, and the translation is written with the app's own painter and its own font; the words are fixed here
 * because the test machine has no account to translate with. What it reports is what a reader would want to
 * know: how much text was found, how much was written back, how long it took, and a picture to look at.
 */
@RunWith(AndroidJUnit4::class)
class PagePainterDeviceTest {

    private val arabic = listOf(
        "إزاي جيت كل الطريق ده لوحدك؟",
        "مكانش قدامي حل تاني، الكوبري كان اتقطع.",
        "ارتاح الليلة، هنمشي الفجر.",
        "شكراً ليك، مش هنسى ده.",
        "استنى، فيه حاجة مش طبيعية.",
        "مش وقته دلوقتي، لازم نمشي.",
    )

    @Test
    fun aPageComesOutTranslated() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val bytes = instrumentation.context.assets.open("page.jpg").use { it.readBytes() }
        val page = decode(bytes)
        val face = Typeface.createFromAsset(app.assets, "fonts/noto_naskh_arabic.ttf")

        val started = System.currentTimeMillis()
        val script = PageOcr.script(page)
        val scripts = if (script == PageScript.LATIN) listOf(script) else listOf(script, PageScript.LATIN)
        val blocks = PageOcr.readAll(page, scripts)
        val ocrMs = System.currentTimeMillis() - started

        val before = page.copy(Bitmap.Config.ARGB_8888, false)
        val lines = blocks.mapIndexed { i, block -> block.id to arabic[i % arabic.size] }.toMap()
        val paintStarted = System.currentTimeMillis()
        val painted = PagePainter.paint(page, blocks, lines, rightToLeft = true, typeface = face)
        val paintMs = System.currentTimeMillis() - paintStarted

        val out = File(app.getExternalFilesDir(null), "translate-check").apply { mkdirs() }
        save(before, File(out, "page-before.png"))
        save(page, File(out, "page-after.png"))

        // a chapter of twenty pages, read and painted the same way, so the time of one chapter is known
        val chapterStarted = System.currentTimeMillis()
        repeat(20) {
            val copy = decode(bytes)
            val more = PageOcr.readAll(copy, scripts)
            PagePainter.paint(copy, more, more.mapIndexed { i, b -> b.id to arabic[i % arabic.size] }.toMap(), true, face)
            copy.recycle()
        }
        val chapterMs = System.currentTimeMillis() - chapterStarted

        val counters = buildString {
            appendLine("script=$script")
            appendLine("read=${blocks.size} translated=${lines.size} painted=$painted failed=${blocks.size - painted}")
            appendLine("ocrMs=$ocrMs paintMs=$paintMs pageMs=${ocrMs + paintMs}")
            appendLine("chapter20Ms=$chapterMs")
            blocks.forEach { appendLine("box ${it.id} ${it.box} ${it.text.replace("\n", " ").take(48)}") }
        }
        File(out, "counters.txt").writeText(counters)
        println(counters)

        assertTrue("the page's text was not found", blocks.size >= 4)
        assertEquals("a box of text was left unpainted", blocks.size, painted)
    }

    private fun decode(bytes: ByteArray): Bitmap {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    }

    private fun save(page: Bitmap, file: File) {
        file.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
