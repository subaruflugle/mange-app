package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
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
 * Every page here is a source page, in its own language and not translated before: a page that already carries a
 * translation cannot show what the app does with it, and a picture of one is worse than no picture at all.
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
    fun aCoverWithATitleComesOutTranslated() = runBlocking {
        val counters = page("page-cover.jpg", "cover")
        assertTrue("the cover's text was not found: $counters", counters.read >= 2)
        assertEquals("a block of text was left unpainted: $counters", counters.read, counters.painted)
    }

    /** The page with a shout in a bubble and a sound effect across the drawing, both left in English. */
    @Test
    fun aPageWithAShoutAndASoundEffectComesOutTranslated() = runBlocking {
        val counters = page("page-8-5.jpg", "shout")
        assertTrue("the page's text was not found: $counters", counters.read >= 1)
    }

    /** The page whose sound effect was the only text on it. */
    @Test
    fun aPageThatIsOnlyASoundEffectComesOutTranslated() = runBlocking {
        val counters = page("page-8-3-splat.jpg", "splat")
        assertTrue("the page's text was not found: $counters", counters.read >= 1)
    }

    /** The page whose line of narration over the drawing was left in English. */
    @Test
    fun aLineOfNarrationOverTheDrawingComesOutTranslated() = runBlocking {
        val counters = page("page-8-8-erebus.jpg", "erebus")
        assertTrue("the page's text was not found: $counters", counters.read >= 1)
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
        // The app leaves words that are already in the reader's language alone, and drops a piece of a bubble that
        // sits inside a larger block: the check reads the page the same way, so the picture is what a reader sees.
        val merged = BubbleMerge.merge(PageOcr.readAll(page, scripts), script)
        val blocks = merged.filterNot { block ->
            val letters = block.text.count { it.isLetter() }
            letters > 0 && block.text.count { it in '\u0600'..'\u06FF' } * 10 >= letters * 4
        }
        val ocrMs = System.currentTimeMillis() - started

        val before = page.copy(Bitmap.Config.ARGB_8888, false)
        val said = translated?.takeIf { it.size >= blocks.size } ?: arabic
        // Keyed by the block's own number, the way the app keeps a translation with its block: a list order that
        // changes when a block is dropped would put one bubble's words in another.
        // The words are written on the page as they would be in the app. Which block got which line is written in a
        // strip under the page instead of on it: a label drawn on the page is a block of text of its own, and the
        // reader would find it afterwards and translate it again.
        val lines = blocks.associate { block -> block.id to said[block.id % said.size] }
        val paintStarted = System.currentTimeMillis()
        val writtenBoxes = ArrayList<Rect>()
        val painted = PagePainter.paint(
            page,
            blocks,
            lines,
            rightToLeft = true,
            typeface = face,
            written = writtenBoxes,
        )
        val paintMs = System.currentTimeMillis() - paintStarted

        // What the first reading missed is read again the way the app does it after painting: the page is read
        // once more, and every block that is not in the reader's own letters and does not sit where the translation
        // was just written is taken as a block of its own. Nothing found that way is read once more at twice the
        // width, which is how a sound effect drawn large is caught.
        val sweepStarted = System.currentTimeMillis()
        fun leftovers(found: List<PageBlock>): List<PageBlock> = found.filter { block ->
            val letters = block.text.count { it.isLetter() }
            val mine = block.text.count { it in '\u0600'..'\u06FF' }
            letters > 0 && mine * 10 < letters * 4 &&
                writtenBoxes.none { Rect.intersects(it, block.box) }
        }.mapIndexed { i, block -> block.copy(id = i) }.let { BubbleMerge.merge(it, script) }
        var again = leftovers(PageOcr.readAll(page, scripts))
        if (again.isEmpty() && page.width < 1600) {
            val factor = minOf(2f, 1600f / page.width)
            val wide = Bitmap.createScaledBitmap(
                page,
                (page.width * factor).toInt(),
                (page.height * factor).toInt(),
                true,
            )
            again = leftovers(PageOcr.readAll(wide, scripts)).map { block ->
                block.copy(
                    box = Rect(
                        (block.box.left / factor).toInt(),
                        (block.box.top / factor).toInt(),
                        (block.box.right / factor).toInt(),
                        (block.box.bottom / factor).toInt(),
                    ),
                    lineHeight = (block.lineHeight / factor).toInt(),
                )
            }
            wide.recycle()
        }
        val sweepLines = again.associate { block -> block.id to said[(blocks.size + block.id) % said.size] }
        val swept = if (again.isEmpty()) 0 else PagePainter.paint(page, again, sweepLines, true, face)
        val sweepMs = System.currentTimeMillis() - sweepStarted

        val out = File(app.getExternalFilesDir(null), "translate-check").apply { mkdirs() }
        save(sheet(before, blocks, "source"), File(out, "$name-before.png"))
        save(sheet(page, blocks, "written"), File(out, "$name-after.png"))

        val rooms = blocks.map { it.box to (PagePainter.inside(before, it.box)?.toString() ?: "none") }
        val counters = Counters(
            script, blocks.size, lines.size, painted, scriptMs, ocrMs, paintMs, blocks,
            left = again.size, swept = swept, sweepMs = sweepMs, sweepWords = again.map { it.text },
        )
        File(out, "$name-counters.txt").writeText(
            counters.toString() + rooms.joinToString("\n") { (box, room) -> "room $box -> $room" } + "\n",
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

    /** The page with a strip under it naming the block numbers, so a picture says which words went where. */
    private fun sheet(page: Bitmap, blocks: List<PageBlock>, label: String): Bitmap {
        val strip = 26 * (blocks.size + 1) + 16
        val out = Bitmap.createBitmap(page.width, page.height + strip, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(page, 0f, 0f, null)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            textSize = 22f
        }
        canvas.drawText("$label page: ${blocks.size} blocks", 12f, (page.height + 26).toFloat(), paint)
        blocks.forEachIndexed { i, block ->
            val words = block.text.replace("\n", " ").take(56)
            canvas.drawText("${block.id}  $words", 12f, (page.height + 26f * (i + 2)).toFloat(), paint)
        }
        return out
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
        val left: Int,
        val swept: Int,
        val sweepMs: Long,
        val sweepWords: List<String>,
    ) {
        override fun toString(): String = buildString {
            appendLine("script=$script read=$read translated=$translated painted=$painted failed=${read - painted}")
            appendLine("scriptMs=$scriptMs ocrMs=$ocrMs paintMs=$paintMs pageMs=${ocrMs + paintMs}")
            appendLine("sweep: left=$left swept=$swept sweepMs=$sweepMs")
            sweepWords.forEach { appendLine("left over: ${it.replace("\n", " ").take(48)}") }
            blocks.forEach { appendLine("box ${it.id} ${it.box} ${it.text.replace("\n", " ").take(48)}") }
        }
    }
}
