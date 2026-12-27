package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizerOptionsInterface
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reading a page's text on the phone: which script it is written in, and where its blocks of text sit.
 *
 * Each of the four scripts has its own on-device model, so a page is first read with all four on a small copy
 * and the one that found the most text wins. That answer is kept for the chapter, because a chapter is written
 * in one language even when a page has little on it.
 */
internal object PageOcr {

    /** The script a page is written in, guessed from how much each model can read on it. */
    suspend fun script(page: Bitmap): PageScript {
        val small = shrink(page, DETECT_WIDTH)
        var best = PageScript.LATIN
        var bestScore = -1
        // The four models read the same small copy side by side, so the first page of a chapter waits for one.
        val scores = coroutineScope {
            PageScript.entries.map { script ->
                async { script to runCatching { read(small, script).sumOf { it.text.length } }.getOrDefault(0) }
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

    /** Every block of text on [page], with the box it sits in. */
    suspend fun read(page: Bitmap, script: PageScript): List<PageBlock> {
        val recognizer = TextRecognition.getClient(options(script))
        return try {
            val text = recognizer.process(InputImage.fromBitmap(page, 0)).await()
            var id = 0
            text.textBlocks.mapNotNull { block ->
                val body = block.text.trim()
                if (body.isEmpty()) return@mapNotNull null
                val boxes = block.lines.mapNotNull { it.boundingBox }
                val box = boxes.reduceOrNull { a, b -> Rect(a).apply { union(b) } } ?: return@mapNotNull null
                val heights = boxes.map { it.height() }.sorted()
                val letter = if (heights.isEmpty()) 0 else heights[heights.size / 2]
                PageBlock(id++, body, box, letter)
            }
        } finally {
            recognizer.close()
        }
    }

    /**
     * Every block of text on [page], read with each of [scripts] and merged into one list in reading order, so a
     * page that mixes scripts - a translation note, a sound effect in latin letters - is read whole.
     */
    suspend fun readAll(page: Bitmap, scripts: List<PageScript>): List<PageBlock> {
        // The models are independent, so they run side by side: the page waits for the slowest, not for all.
        val found = ArrayList<PageBlock>()
        val reads = coroutineScope { scripts.map { script -> async { read(page, script) } }.awaitAll() }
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
