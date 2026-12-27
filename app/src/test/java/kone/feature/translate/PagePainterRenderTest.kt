package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A page of a chapter, painted here the way the reader paints it, so the result can be looked at.
 *
 * The page is a real page image read from the test files, and the boxes are the ones a reader finds on it: four
 * speech bubbles. What the test checks is what the reader checks - the original words are gone and the translation
 * sits where they were - and it leaves the two pictures in app/build/translate-check for a person to see.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PagePainterRenderTest {

    /** The four bubbles on the page, and what the page says in each of them once it is translated. */
    private val bubbles = listOf(
        Rect(95, 85, 395, 185) to "إزاي جيت كل الطريق ده لوحدك؟",
        Rect(505, 275, 825, 375) to "مكانش قدامي حل تاني، الكوبري كان اتقطع.",
        Rect(115, 525, 415, 635) to "ارتاح الليلة، هنمشي الفجر.",
        Rect(495, 725, 815, 825) to "شكراً ليك، مش هنسى ده.",
    )

    @Test
    fun `a page comes out in the language it was translated into`() {
        val page = decode(immutable = false)
        val before = page.copy(Bitmap.Config.ARGB_8888, false)
        val blocks = bubbles.mapIndexed { id, (box, _) -> PageBlock(id, "original", Rect(box)) }
        val lines = bubbles.mapIndexed { id, (_, arabic) -> id to arabic }.toMap()

        PagePainter.paint(page, blocks, lines, rightToLeft = true, typeface = face())

        save(before, "page-before.png")
        save(page, "page-after.png")

        bubbles.forEachIndexed { id, (box, _) ->
            val changed = changedInside(before, page, box)
            val share = changed.toDouble() / (box.width() * box.height())
            println("box $id: ${box.width()}x${box.height()} changed=${"%.1f".format(share * 100)}%")
            assertTrue("box $id was not painted", share > 0.05)
            assertTrue("box $id has no translated words in it", darkInside(page, box) > 0)
        }
        assertTrue("the page was not written", File("build/translate-check/page-after.png").length() > 0L)
    }

    @Test
    fun `a page read from a file has to be made writable before it can be painted on`() {
        val readOnly = decode(immutable = true)
        assertFalse(readOnly.isMutable)
        try {
            Canvas(readOnly)
            fail("a read-only page was painted on, which is what left the reader showing the original page")
        } catch (expected: IllegalStateException) {
            assertEquals("Immutable bitmap passed to Canvas constructor", expected.message)
        }
    }

    /** The face the app writes its translations in, from the app's own assets. */
    private fun face(): Typeface {
        val assets = RuntimeEnvironment.getApplication().assets
        return Typeface.createFromAsset(assets, "fonts/noto_naskh_arabic.ttf")
    }

    /** The page as the reader reads it: a page that can be painted on. */
    private fun decode(immutable: Boolean): Bitmap {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/page.jpg")) { "no page in the test files" }
            .use { it.readBytes() }
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = !immutable
        }
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    }

    private fun changedInside(a: Bitmap, b: Bitmap, box: Rect): Int {
        var changed = 0
        for (x in box.left until box.right) {
            for (y in box.top until box.bottom) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) changed++
            }
        }
        return changed
    }

    private fun darkInside(page: Bitmap, box: Rect): Int {
        var dark = 0
        for (x in box.left until box.right) {
            for (y in box.top until box.bottom) {
                val c = page.getPixel(x, y)
                val luma = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                if (luma < 110) dark++
            }
        }
        return dark
    }

    private fun save(page: Bitmap, name: String) {
        val file = File("build/translate-check/$name")
        file.parentFile?.mkdirs()
        file.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
