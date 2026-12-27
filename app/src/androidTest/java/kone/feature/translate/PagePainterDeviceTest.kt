package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A page of a chapter, painted on the phone itself by the reader's own painter, and kept as a picture.
 *
 * The page is a real page image and the boxes are the ones a reader finds on it: four speech bubbles. The test
 * checks what a reader checks - every bubble was painted, and the translation is inside it - and it leaves the two
 * pictures in the app's files directory so a person can look at them.
 */
@RunWith(AndroidJUnit4::class)
class PagePainterDeviceTest {

    /** The four bubbles on the page, and what the page says in each of them once it is translated. */
    private val bubbles = listOf(
        Rect(95, 85, 395, 185) to "إزاي جيت كل الطريق ده لوحدك؟",
        Rect(505, 275, 825, 375) to "مكانش قدامي حل تاني، الكوبري كان اتقطع.",
        Rect(115, 525, 415, 635) to "ارتاح الليلة، هنمشي الفجر.",
        Rect(495, 725, 815, 825) to "شكراً ليك، مش هنسى ده.",
    )

    @Test
    fun aPageComesOutTranslated() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val bytes = instrumentation.context.assets.open("page.jpg").use { it.readBytes() }

        val page = decode(bytes)
        val before = page.copy(Bitmap.Config.ARGB_8888, false)
        val blocks = bubbles.mapIndexed { id, (box, _) -> PageBlock(id, "original", Rect(box)) }
        val lines = bubbles.mapIndexed { id, (_, arabic) -> id to arabic }.toMap()
        val face = Typeface.createFromAsset(app.assets, "fonts/noto_naskh_arabic.ttf")

        PagePainter.paint(page, blocks, lines, rightToLeft = true, typeface = face)

        val out = File(app.getExternalFilesDir(null), "translate-check").apply { mkdirs() }
        save(before, File(out, "page-before.png"))
        save(page, File(out, "page-after.png"))

        bubbles.forEachIndexed { id, (box, _) ->
            val share = changedInside(before, page, box).toDouble() / (box.width() * box.height())
            println("box $id: changed=${"%.1f".format(share * 100)}%")
            assertTrue("box $id was not painted", share > 0.05)
            assertTrue("box $id has no translated words", darkInside(page, box) > 0)
        }
    }

    private fun decode(bytes: ByteArray): Bitmap {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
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

    private fun save(page: Bitmap, file: File) {
        file.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
