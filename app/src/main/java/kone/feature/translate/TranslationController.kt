package kone.feature.translate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kone.core.metro.AppCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.math.min

/**
 * Turning a page into its translated self: read it, translate it, take the old words out, keep the picture.
 *
 * A page is worked on once and kept as a file in the cache, so turning translation on and off again costs
 * nothing, and a page that is read twice is only translated once. The whole page is worked on, not the part of
 * it on screen: a long strip is read in bands, which keeps the memory of one page bounded however tall it is.
 */
@Inject
@SingleIn(AppScope::class)
class TranslationController(
    private val context: Context,
    private val api: TranslationApi,
    private val prefs: TranslatePrefs,
    @AppCoroutineScope private val scope: CoroutineScope,
) {

    /** Whether the reader is showing translations. */
    private val _mode = MutableStateFlow(false)
    val mode: StateFlow<Boolean> = _mode.asStateFlow()

    /** The page being worked on, while it is being worked on. */
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    /** Why the last attempt stopped, when it did. */
    private val _message = MutableStateFlow<Message?>(null)
    val message: StateFlow<Message?> = _message.asStateFlow()

    private val jobs = mutableMapOf<String, Deferred<File?>>()
    private val lock = Mutex()
    private val scripts = mutableMapOf<Long, PageScript>()

    val language: String
        get() = prefs.language.get()

    fun setLanguage(code: String) {
        if (prefs.language.get() == code) return
        prefs.language.set(code)
        jobs.clear()
        cacheDir().deleteRecursively()
    }

    fun turnOn() {
        _message.value = null
        _mode.value = true
    }

    fun turnOff() {
        _mode.value = false
        _progress.value = null
    }

    fun clearMessage() {
        _message.value = null
    }

    /**
     * The translated page, waiting for it if it is not ready yet. Null when it could not be made, which leaves
     * the page as it was.
     */
    fun streamFor(chapterId: Long, index: Int, stream: () -> InputStream?): InputStream? {
        if (!_mode.value) return null
        val file = runBlocking { fileFor(chapterId, index, stream) } ?: return null
        return runCatching { file.inputStream() }.getOrNull()
    }

    /** The translated page as a file, translating it first if this is the first time it is asked for. */
    suspend fun fileFor(chapterId: Long, index: Int, stream: () -> InputStream?): File? {
        if (!_mode.value) return null
        val key = keyOf(chapterId, index)
        cached(key)?.let { return it }
        val job = lock.withLock { jobs.getOrPut(key) { scope.async { build(chapterId, index, stream, key) } } }
        return runCatching { job.await() }.getOrNull()
    }

    private fun cached(key: String): File? = File(cacheDir(), "$key.jpg").takeIf { it.isFile && it.length() > 0L }
        ?: File(cacheDir(), "$key.png").takeIf { it.isFile && it.length() > 0L }

    private fun cacheDir(): File = File(context.cacheDir, "translate")

    private fun keyOf(chapterId: Long, index: Int): String = "$chapterId-$index-$language"

    private suspend fun build(chapterId: Long, index: Int, stream: () -> InputStream?, key: String): File? =
        withContext(Dispatchers.IO) {
            _progress.value = Progress(index + 1, 0)
            try {
                val bytes = runCatching { stream()?.use { it.readBytes() } }.getOrNull() ?: return@withContext null
                val page = decode(bytes) ?: return@withContext null
                try {
                    val script = scripts[chapterId] ?: PageOcr.script(page).also { scripts[chapterId] = it }
                    val blocks = readAll(page, script)
                    if (blocks.isEmpty()) return@withContext null
                    val lines = translate(chapterId, script, blocks)
                    if (lines.isEmpty()) return@withContext null
                    PagePainter.paint(page, blocks, lines)
                    save(page, key)
                } finally {
                    page.recycle()
                }
            } finally {
                _progress.value = null
            }
        }

    private suspend fun translate(chapterId: Long, script: PageScript, blocks: List<PageBlock>): Map<Int, String> {
        val out = HashMap<Int, String>(blocks.size)
        for (chunk in blocks.chunked(MAX_LINES)) {
            val asked = chunk.map { it.copy(text = sentenceOf(it.text, script)) }
            when (val answer = api.translate(chapterId, language, script, asked)) {
                is TranslationApi.Outcome.Done -> out.putAll(answer.lines)
                TranslationApi.Outcome.SubscribersOnly -> {
                    _message.value = Message.SubscribersOnly
                    turnOff()
                    return emptyMap()
                }
                TranslationApi.Outcome.OutOfPages -> {
                    _message.value = Message.OutOfPages
                    turnOff()
                    return emptyMap()
                }
                TranslationApi.Outcome.SignIn -> {
                    _message.value = Message.SignIn
                    turnOff()
                    return emptyMap()
                }
                TranslationApi.Outcome.Unavailable -> {
                    _message.value = Message.Unavailable
                    return emptyMap()
                }
            }
        }
        return out
    }

    /** A block read column by column has its lines run together, which is what it says anyway. */
    private fun sentenceOf(text: String, script: PageScript): String = when (script) {
        PageScript.JAPANESE, PageScript.KOREAN, PageScript.CHINESE -> text.replace("\n", "")
        PageScript.LATIN -> text.replace("\n", " ")
    }

    /** The whole page, band by band, so a strip as tall as it likes is read without holding it all at once. */
    private suspend fun readAll(page: Bitmap, script: PageScript): List<PageBlock> {
        val found = ArrayList<PageBlock>()
        var top = 0
        while (top < page.height) {
            val height = min(BAND, page.height - top)
            val band = runCatching { Bitmap.createBitmap(page, 0, top, page.width, height) }.getOrNull()
                ?: return found
            try {
                for (block in PageOcr.read(band, script)) {
                    val box = Rect(block.box).apply { offset(0, top) }
                    // The bands overlap so a line is never cut in two; the same line is only kept once.
                    if (found.none { it.box.contains(box.centerX(), box.centerY()) }) {
                        found.add(PageBlock(found.size, block.text, box))
                    }
                }
            } finally {
                band.recycle()
            }
            if (height < BAND) break
            top += BAND - OVERLAP
        }
        return found
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_WIDTH ||
            (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > MAX_PIXELS
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
    }

    private fun save(page: Bitmap, key: String): File? {
        val dir = cacheDir().apply { mkdirs() }
        val photographic = page.width.toLong() * page.height > 2_000_000L
        val file = File(dir, if (photographic) "$key.jpg" else "$key.png")
        return runCatching {
            file.outputStream().use { out ->
                val format = if (photographic) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
                page.compress(format, 92, out)
            }
            file
        }.getOrNull()
    }

    /** One page being translated, for the progress the reader shows. */
    data class Progress(val number: Int, val pages: Int)

    enum class Message { SubscribersOnly, OutOfPages, SignIn, Unavailable }

    private companion object {
        const val MAX_LINES = 60
        const val BAND = 1600
        const val OVERLAP = 120
        const val MAX_WIDTH = 1600
        const val MAX_PIXELS = 8_000_000L
    }
}
