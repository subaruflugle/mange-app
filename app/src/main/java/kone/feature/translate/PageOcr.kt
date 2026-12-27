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
        for (script in PageScript.entries) {
            val score = runCatching { read(small, script).sumOf { it.text.length } }.getOrDefault(0)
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
                PageBlock(id++, body, box)
            }
        } finally {
            recognizer.close()
        }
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

    private const val DETECT_WIDTH = 1200
}
