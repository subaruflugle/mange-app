package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognizerOptionsInterface
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reading a page's text on the phone: which script it is written in, and where its blocks of text sit.
 *
 * Each of the four scripts has its own on-device model, so a page is first read with all four on a small copy
 * and the one that found the most text in its own script wins. That answer is kept for the chapter, because a
 * chapter is written in one language even when a page has little on it.
 */
internal object PageOcr {

    private val recognizers = ConcurrentHashMap<PageScript, TextRecognizer>()

    /** Chinese is asked before Japanese, so a page of hanzi with no kana is not taken for Japanese on a tie. */
    private val DETECT_ORDER = listOf(PageScript.LATIN, PageScript.KOREAN, PageScript.CHINESE, PageScript.JAPANESE)
    private val KANA = '\u3040'..'\u30FF'
    private val HAN = '\u4E00'..'\u9FFF'
    private val HANGUL = '\uAC00'..'\uD7AF'

    /** The script a page is written in, guessed from how much each model can read on it. */
    suspend fun script(page: Bitmap): PageScript {
        val small = shrink(page, DETECT_WIDTH)
        var best = PageScript.LATIN
        var bestScore = -1
        // The four models read the same small copy side by side, so the first page of a chapter waits for one.
        val scores = coroutineScope {
            DETECT_ORDER.map { script ->
                async { script to runCatching { ownLetters(script, read(small, script)) }.getOrDefault(0) }
            }.awaitAll()
        }
        for ((script, score) in scores) {
            if (score > bestScore) {
                bestScore = score
                best = script
            }
        }
        if (small !== page) small.recycle()
        return best
    }

    /**
     * How much of what a model read is written in that model's own script. The Japanese, Chinese and Korean models
     * read latin letters too, so counting everything would make a page of English with one small Japanese line
     * look Japanese. A kana, a hanzi or a hangul says more than a latin letter, so it counts for three.
     */
    private fun ownLetters(script: PageScript, blocks: List<PageBlock>): Int = blocks.sumOf { block ->
        block.text.sumOf { letter -> weightOf(script, letter) }
    }

    private fun weightOf(script: PageScript, letter: Char): Int = when (script) {
        PageScript.LATIN -> if (letter in 'A'..'Z' || letter in 'a'..'z') 1 else 0
        PageScript.KOREAN -> if (letter in HANGUL) 3 else 0
        PageScript.CHINESE -> if (letter in HAN) 3 else 0
        PageScript.JAPANESE -> if (letter in KANA) {
            3
        } else if (letter in HAN) {
            3
        } else {
            0
        }
    }

    /** Every block of text on [page], with the box it sits in. */
    suspend fun read(page: Bitmap, script: PageScript): List<PageBlock> {
        // A recognizer loads its model when it is made, which costs more than reading a band, so it is kept.
        val recognizer = recognizers.computeIfAbsent(script) { TextRecognition.getClient(options(it)) }
        val text = recognizer.process(InputImage.fromBitmap(page, 0)).await()
        var id = 0
        return text.textBlocks.mapNotNull { block ->
            val body = block.text.trim()
            if (body.isEmpty()) return@mapNotNull null
            val boxes = block.lines.mapNotNull { it.boundingBox }
            val box = boxes.reduceOrNull { a, b -> Rect(a).apply { union(b) } } ?: return@mapNotNull null
            val heights = boxes.map { it.height() }.sorted()
            val letter = if (heights.isEmpty()) 0 else heights[heights.size / 2]
            PageBlock(id++, body, box, letter)
        }
    }

    /**
     * Every block of text on [page], read with each of [scripts] and merged into one list in reading order, so a
     * page that mixes scripts - a translation note, a sound effect in latin letters - is read whole.
     */
    suspend fun readAll(page: Bitmap, scripts: List<PageScript>): List<PageBlock> {
        // The models are independent, so they run side by side: the page waits for the slowest, not for all.
        val reads = coroutineScope { scripts.map { script -> async { read(page, script) } }.awaitAll() }
        return merge(reads)
    }

    /**
     * Several readings of the same page as one list, in reading order. A piece of text found by more than one of
     * them is kept once, and what the readings found apart is all kept.
     */
    fun merge(reads: List<List<PageBlock>>): List<PageBlock> {
        val found = ArrayList<PageBlock>()
        for (blocks in reads) {
            for (block in blocks) {
                val at = found.indexOfFirst { overlaps(it.box, block.box) }
                if (at < 0) {
                    found.add(PageBlock(found.size, block.text, Rect(block.box), block.lineHeight))
                } else {
                    val kept = found[at]
                    val box = Rect(kept.box).apply { union(block.box) }
                    val text = if (block.text.length > kept.text.length) block.text else kept.text
                    found[at] = PageBlock(kept.id, text, box, maxOf(kept.lineHeight, block.lineHeight))
                }
            }
        }
        return found.sortedWith(compareBy({ it.box.top }, { it.box.left }))
            .mapIndexed { id, block -> block.copy(id = id) }
    }

    /** Whether two boxes are the same piece of text found twice, rather than two pieces of text. */
    private fun overlaps(a: Rect, b: Rect): Boolean {
        val left = maxOf(a.left, b.left)
        val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return false
        val shared = (right - left).toLong() * (bottom - top)
        val smaller = minOf(a.width().toLong() * a.height(), b.width().toLong() * b.height()).coerceAtLeast(1)
        return shared * 100 / smaller >= 50
    }

    private fun options(script: PageScript): TextRecognizerOptionsInterface = when (script) {
        PageScript.LATIN -> TextRecognizerOptions.DEFAULT_OPTIONS
        PageScript.JAPANESE -> JapaneseTextRecognizerOptions.Builder().build()
        PageScript.KOREAN -> KoreanTextRecognizerOptions.Builder().build()
        PageScript.CHINESE -> ChineseTextRecognizerOptions.Builder().build()
    }

    private fun shrink(page: Bitmap, width: Int): Bitmap {
        if (page.width <= width) return page
        val height = (page.height.toLong() * width / page.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(page, width, height, true)
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }

    private const val DETECT_WIDTH = 700
}
