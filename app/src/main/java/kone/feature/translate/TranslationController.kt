package kone.feature.translate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Typeface
import android.util.Log
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kone.core.metro.AppCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.min

/**
 * Turning a page into its translated self: read it, translate it, take the old words out, keep the picture.
 *
 * The page on screen is translated first and everything else follows behind it, so a chapter of any length shows
 * its first translated page in seconds. A page is kept as a file in the cache once it is done, so turning
 * translation on and off again costs nothing, and a page that is read twice is only translated once.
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

    /** The page whose translation just landed, so the reader can draw it again if it is the one on screen. */
    private val _done = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    val done: SharedFlow<Int> = _done.asSharedFlow()

    private val waiting = LinkedHashMap<Int, () -> InputStream?>()
    private val scripts = mutableMapOf<Long, PageScript>()
    private val guard = Any()
    private val tick = Channel<Unit>(Channel.CONFLATED)
    private val workers = ArrayList<Job>()
    private var chapterId = 0L
    private var visible = 0
    private var finished = 0
    private var total = 0

    /** The face the translation is written in: a Naskh that shapes Arabic, Persian and Urdu properly. */
    private val typeface: Typeface? by lazy {
        runCatching { Typeface.createFromAsset(context.assets, FACE) }.getOrNull()
    }

    val language: String
        get() = prefs.language.get()

    fun setLanguage(code: String) {
        if (prefs.language.get() == code) return
        prefs.language.set(code)
        stop()
        cacheDir().deleteRecursively()
    }

    fun turnOn() {
        _message.value = null
        _mode.value = true
    }

    /** Stops the work in hand. The pages already translated stay, so turning it back on costs nothing. */
    fun turnOff() {
        _mode.value = false
        _progress.value = null
        stop()
    }

    fun clearMessage() {
        _message.value = null
    }

    /** The page on screen: it goes first, and the pages around it follow in the order they are read. */
    fun showing(chapter: Long, index: Int, pages: Int = 0) {
        if (chapter != chapterId) {
            chapterId = chapter
            stop()
            synchronized(guard) {
                waiting.clear()
                finished = 0
            }
        }
        if (pages > 0) total = pages
        visible = index
        tick.trySend(Unit)
    }

    /** Asks for a page, without waiting for it: the page it returns is the translated one, or none yet. */
    fun request(chapter: Long, index: Int, stream: () -> InputStream?) {
        if (!_mode.value) return
        if (chapter != chapterId) showing(chapter, index)
        if (cached(keyOf(chapter, index)) != null) return
        synchronized(guard) {
            if (waiting.size < MAX_WAITING) waiting.putIfAbsent(index, stream)
        }
        start()
        tick.trySend(Unit)
    }

    /**
     * The translated page if it is ready, and nothing if it is not: the reader draws the page as it is and draws it
     * again once [done] says the translation landed.
     */
    fun streamFor(chapter: Long, index: Int, stream: () -> InputStream?): InputStream? {
        if (!_mode.value) return null
        cached(keyOf(chapter, index))?.let { return runCatching { it.inputStream() }.getOrNull() }
        request(chapter, index, stream)
        return null
    }

    private fun cached(key: String): File? = File(cacheDir(), "$key.jpg").takeIf { it.isFile && it.length() > 0L }
        ?: File(cacheDir(), "$key.png").takeIf { it.isFile && it.length() > 0L }

    private fun cacheDir(): File = File(context.cacheDir, "translate")

    private fun keyOf(chapterId: Long, index: Int): String = "$chapterId-$index-$language"

    private fun start() {
        if (workers.any { it.isActive }) return
        workers.clear()
        repeat(WORKERS) { workers.add(scope.launch { work() }) }
    }

    private fun stop() {
        workers.forEach { it.cancel() }
        workers.clear()
    }

    /**
     * The pages, a few at a time, the one on screen first and then the nearest one to it. The count the reader
     * shows is the pages that are finished, so it only goes up.
     */
    private suspend fun work() {
        while (_mode.value) {
            val next = pick()
            if (next == null) {
                val woken = withTimeoutOrNull(IDLE_MILLIS) { tick.receive() }
                if (woken == null) {
                    if (synchronized(guard) { waiting.isEmpty() }) _progress.value = null
                    return
                }
                continue
            }
            val stream = synchronized(guard) { waiting.remove(next) } ?: continue
            val file = runCatching { build(next, stream, keyOf(chapterId, next)) }
                .onFailure {
                    Log.e(TAG, "page $next could not be translated", it)
                    _message.value = Message.Failed
                }
                .getOrNull()
            if (file != null) {
                val done = synchronized(guard) { ++finished }
                _progress.value = Progress(done, total)
                _done.emit(next)
            }
        }
    }

    private fun pick(): Int? = synchronized(guard) {
        if (waiting.isEmpty()) {
            null
        } else if (waiting.containsKey(visible)) {
            visible
        } else {
            waiting.keys.minByOrNull { abs(it - visible) }
        }
    }

    private suspend fun build(index: Int, stream: () -> InputStream?, key: String): File? =
        withContext(Dispatchers.IO) {
            val bytes = runCatching { stream()?.use { it.readBytes() } }.getOrNull() ?: return@withContext null
            var page = decode(bytes, shrink = true) ?: return@withContext null
            try {
                val script = scripts[chapterId] ?: PageOcr.script(page).also { scripts[chapterId] = it }
                var blocks = readAll(page, scriptsFor(script))
                Log.d(
                    TAG,
                    "page $index: script=$script blocks=${blocks.size} size=${page.width}x${page.height}",
                )
                if (blocks.isEmpty()) {
                    // Small words are lost when a big page is read at a smaller size: read it at its own size.
                    val full = decode(bytes, shrink = false)
                    if (full != null) {
                        page.recycle()
                        page = full
                        blocks = readAll(page, scriptsFor(script))
                        Log.d(TAG, "page $index: read again at ${page.width}x${page.height}, blocks=${blocks.size}")
                    }
                }
                if (blocks.isEmpty()) {
                    // Nothing found with the chapter's script or with latin: read it with every model there is.
                    blocks = readAll(page, PageScript.entries.toList())
                    Log.d(TAG, "page $index: read with every script, blocks=${blocks.size}")
                }
                if (blocks.isEmpty()) {
                    Log.w(TAG, "page $index: no text was found on the page")
                    return@withContext null
                }
                val lines = translate(script, blocks)
                Log.d(
                    TAG,
                    "page $index: read=${blocks.size} translated=${lines.size} failed=${blocks.size - lines.size}",
                )
                if (lines.isEmpty()) return@withContext null
                PagePainter.paint(
                    page = page,
                    blocks = blocks,
                    lines = lines,
                    rightToLeft = language in RIGHT_TO_LEFT,
                    typeface = typeface,
                )
                save(page, key)
            } finally {
                page.recycle()
            }
        }

    private suspend fun translate(script: PageScript, blocks: List<PageBlock>): Map<Int, String> {
        val out = HashMap<Int, String>(blocks.size)
        for (chunk in blocks.chunked(MAX_LINES)) {
            val asked = chunk.map { it.copy(text = sentenceOf(it.text, script)) }
            when (val answer = api.translate(chapterId, language, script, asked)) {
                is TranslationApi.Outcome.Done -> {
                    Log.d(TAG, "provider=${answer.provider} lines=${answer.lines.size}")
                    out.putAll(answer.lines)
                }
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
        // A line the model left out is asked for on its own, so no bubble keeps its original words.
        val missing = blocks.filter { it.id !in out }
        for (gap in missing.chunked(GAP_LINES)) {
            val alone = gap.map { it.copy(text = sentenceOf(it.text, script)) }
            val again = api.translate(chapterId, language, script, alone)
            if (again is TranslationApi.Outcome.Done) out.putAll(again.lines)
            Log.d(
                TAG,
                "asked again for ${alone.size} lines, got ${(again as? TranslationApi.Outcome.Done)?.lines?.size ?: 0}",
            )
        }
        return out
    }

    /** A block read column by column has its lines run together, which is what it says anyway. */
    private fun sentenceOf(text: String, script: PageScript): String = when (script) {
        PageScript.JAPANESE, PageScript.KOREAN, PageScript.CHINESE -> text.replace("\n", "")
        PageScript.LATIN -> text.replace("\n", " ")
    }

    /** The chapter's own script, and latin as well: a page can carry both, and a box found twice is merged. */
    private fun scriptsFor(script: PageScript): List<PageScript> =
        if (script == PageScript.LATIN) listOf(script) else listOf(script, PageScript.LATIN)

    /** The whole page, band by band, so a strip as tall as it likes is read without holding it all at once. */
    private suspend fun readAll(page: Bitmap, scripts: List<PageScript>): List<PageBlock> {
        val found = ArrayList<PageBlock>()
        var top = 0
        while (top < page.height) {
            val height = min(BAND, page.height - top)
            val band = runCatching { Bitmap.createBitmap(page, 0, top, page.width, height) }.getOrNull()
                ?: return found
            try {
                for (block in PageOcr.readAll(band, scripts)) {
                    val box = Rect(block.box).apply { offset(0, top) }
                    // The bands overlap so a line is never cut in two; the same line is only kept once.
                    if (found.none { it.box.contains(box.centerX(), box.centerY()) }) {
                        found.add(PageBlock(found.size, block.text, box, block.lineHeight))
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

    private fun decode(bytes: ByteArray, shrink: Boolean): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (shrink &&
            (
                bounds.outWidth / sample > MAX_WIDTH ||
                    (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > MAX_PIXELS
                )
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            // The page is painted on, and a bitmap read from a file is read-only unless it is asked not to be.
            inMutable = true
        }
        val page = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
        return if (page != null && !page.isMutable) {
            page.copy(Bitmap.Config.ARGB_8888, true).also { page.recycle() }
        } else {
            page
        }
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

    enum class Message { SubscribersOnly, OutOfPages, SignIn, Unavailable, NoText, Failed }

    private companion object {
        const val TAG = "KoneTranslate"
        const val FACE = "fonts/noto_naskh_arabic.ttf"
        val RIGHT_TO_LEFT = setOf("ar", "fa", "ur", "he", "ckb")
        const val MAX_LINES = 20
        const val MAX_WAITING = 12
        const val GAP_LINES = 4
        const val WORKERS = 3
        const val IDLE_MILLIS = 15_000L
        const val BAND = 1600
        const val OVERLAP = 120
        const val MAX_WIDTH = 2400
        const val MAX_PIXELS = 12_000_000L
    }
}
