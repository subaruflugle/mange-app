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
 * Pages read and painted on the phone itself by the reader's own code, and kept as pictures.
 *
 * One page is dialogue in four bubbles, the other a cover with a title and a drawing. The text is found by the
 * same reader the app uses and written back with the app's own painter and font; the words are fixed here because
 * the test machine has no account to translate with. What it reports is what a reader would want to know: how
 * much text was found, how much was written back, how long it took, and pictures to look at.
 */
@RunWith(AndroidJUnit4::class)
class PagePainterDeviceTest {

    // One line per block, and no line twice on a page: a repeated sentence would read as two bubbles merged,
    // which is exactly what these pictures are meant to show is not happening.
    private val arabic = listOf(
        "إزاي جيت كل الطريق ده لوحدك؟",
        "مكانش قدامي حل تاني، الكوبري كان اتقطع.",
        "ارتاح الليلة، هنمشي الفجر.",
        "شكراً ليك، مش هنسى ده.",
        "استنى، فيه حاجة مش طبيعية.",
        "مش وقته دلوقتي، لازم نمشي.",
        "قولتلي إنك مش هترجع تاني.",
        "كل حاجة اتغيرت من يومها.",
        "مين قالك إني نسيت؟",
        "أنا بس كنت مستني إشارة منك.",
        "خلاص، مفيش داعي نتكلم تاني.",
        "لازم نلحق القطر قبل ما يسيب.",
        "هو ده اللي كان مخبيه عني؟",
        "مقدرتش أقولك الحقيقة وقتها.",
        "وأنا كنت فاكره إنك عارف.",
        "تعالى نقعد شوية بعيد عن الناس.",
        "الجو هنا أهدى من بره بكتير.",
        "لسه فاضل وقت قبل ما يفتحوا.",
        "مش هسيبك تروح لوحدك تاني.",
        "خلينا نتفق إن ده آخر مرة.",
    )

    @Test
    fun aPageOfDialogueComesOutTranslated() = runBlocking {
        val counters = page("page.jpg", "dialogue")
        assertTrue("the page's text was not found: $counters", counters.read >= 3)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    /** The page a reader sent in, whose two English bubbles the app could not read. */
    @Test
    fun aPageFromAChapterComesOutTranslated() = runBlocking {
        val counters = page("page-real.jpg", "real")
        assertTrue("the chapter page's text was not found: $counters", counters.read >= 2)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    /** The page from the app's own screenshot, where part of the page stayed in English. */
    @Test
    fun aPageWithColumnsComesOutTranslated() = runBlocking {
        val counters = page("page-2.jpg", "columns")
        assertTrue("the column page's text was not found: $counters", counters.read >= 2)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    @Test
    fun aBigPageWithSmallWordsComesOutTranslated() = runBlocking {
        val counters = page("page-big.jpg", "big")
        assertTrue("the big page's text was not found: $counters", counters.read >= 2)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    /** One page of every bubble shape a chapter uses, so words never leave their own bubble. */
    @Test
    fun everyBubbleShapeKeepsItsWordsInside() = runBlocking {
        val counters = page("page-shapes.jpg", "shapes")
        assertTrue("the page's text was not found: $counters", counters.read >= 3)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    /** The pages a reader sent in from a phone, where the words landed in the wrong bubble. */
    @Test
    fun aPageFromTheAppKeepsEveryBubbleInItsOwnPlace() = runBlocking {
        val counters = page("page-user-3.jpg", "user3")
        assertTrue("the page's text was not found: $counters", counters.read >= 1)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    @Test
    fun aSecondPageFromTheAppKeepsEveryBubbleInItsOwnPlace() = runBlocking {
        val counters = page("page-user-2.jpg", "user2")
        assertTrue("the page's text was not found: $counters", counters.read >= 1)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    @Test
    fun aCoverWithATitleComesOutTranslated() = runBlocking {
        val counters = page("page-cover.jpg", "cover")
        assertTrue("the cover's text was not found: $counters", counters.read >= 2)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    private fun page(asset: String, name: String): Counters = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val bytes = instrumentation.context.assets.open(asset).use { it.readBytes() }
        // The lines the page's own text translates to, so the picture shows what a reader would see. Kept as an
        // asset because the test machine has no account to translate with; the fallback is the list below.
        val translated = runCatching {
            val raw = instrumentation.context.assets.open("translated-lines.json").use { it.readBytes() }
            org.json.JSONObject(String(raw)).optJSONArray(asset)?.let { array ->
                List(array.length()) { array.getString(it) }
            }
        }.getOrNull()
        val face = Typeface.createFromAsset(app.assets, "fonts/noto_naskh_arabic.ttf")

        val page = decode(bytes)
        val started = System.currentTimeMillis()
        val script = PageOcr.script(page)
        val scriptMs = System.currentTimeMillis() - started
        val scripts = if (script == PageScript.LATIN) listOf(script) else listOf(script, PageScript.LATIN)
        val blocks = BubbleMerge.merge(PageOcr.readAll(page, scripts), script)
        val ocrMs = System.currentTimeMillis() - started

        val before = page.copy(Bitmap.Config.ARGB_8888, false)
        val said = translated?.takeIf { it.size >= blocks.size } ?: arabic
        val lines = blocks.mapIndexed { i, block -> block.id to said[i % said.size] }.toMap()
        val paintStarted = System.currentTimeMillis()
        val painted = PagePainter.paint(page, blocks, lines, rightToLeft = true, typeface = face)
        val paintMs = System.currentTimeMillis() - paintStarted

        val out = File(app.getExternalFilesDir(null), "translate-check").apply { mkdirs() }
        save(before, File(out, "$name-before.png"))
        save(page, File(out, "$name-after.png"))

        val rooms = blocks.map { it.box to PagePainter.inside(before, it.box) }
        val counters = Counters(script, blocks.size, lines.size, painted, scriptMs, ocrMs, paintMs, blocks)
        File(out, "$name-counters.txt").writeText(
            counters.toString() + rooms.joinToString("\n") { (box, room) -> "room $box -> ${room ?: "none"}" } + "\n",
        )
        println(counters)
        page.recycle()
        before.recycle()
        counters
    }

    /** The page as the reader reads it: the same size the app settles on, and a bitmap it can paint on. */
    private fun decode(bytes: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 2400 ||
            (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > 12_000_000L
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    }

    private fun save(page: Bitmap, file: File) {
        file.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private data class Counters(
        val script: PageScript,
        val read: Int,
        val translated: Int,
        val painted: Int,
        val scriptMs: Long,
        val ocrMs: Long,
        val paintMs: Long,
        val blocks: List<PageBlock>,
    ) {
        override fun toString(): String = buildString {
            appendLine("script=$script read=$read translated=$translated painted=$painted failed=${read - painted}")
            appendLine("scriptMs=$scriptMs ocrMs=$ocrMs paintMs=$paintMs pageMs=${ocrMs + paintMs}")
            blocks.forEach { appendLine("box ${it.id} ${it.box} ${it.text.replace("\n", " ").take(48)}") }
        }
    }
}
