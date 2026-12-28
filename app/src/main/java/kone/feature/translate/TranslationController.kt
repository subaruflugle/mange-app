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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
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

    /** Pages a worker has taken, and pages that finished: a page asked for again meanwhile is not built twice. */
    private val inFlight = HashSet<Int>()
    private val built = HashSet<Int>()
    private val scripts = mutableMapOf<Long, PageScript>()
    private val guard = Any()
    private val detecting = Mutex()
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
        synchronized(guard) {
            inFlight.clear()
            built.clear()
            finished = 0
        }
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
                inFlight.clear()
                built.clear()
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
            if (index !in inFlight && waiting.size < MAX_WAITING) waiting.putIfAbsent(index, stream)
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
            val stream = synchronized(guard) {
                waiting.remove(next)?.also { inFlight.add(next) }
            } ?: continue
            val file = try {
                runCatching { build(next, stream, keyOf(chapterId, next)) }
                    .onFailure {
                        if (it is CancellationException) throw it
                        Log.e(TAG, "page $next could not be translated", it)
                        _message.value = Message.Failed
                    }
                    .getOrNull()
            } finally {
                synchronized(guard) { inFlight.remove(next) }
                tick.trySend(Unit)
            }
            if (file != null) {
                val done = synchronized(guard) {
                    built.add(next)
                    finished = built.size
                    finished
                }
                _progress.value = Progress(done, maxOf(total, done))
                _done.emit(next)
            }
        }
    }

    private fun pick(): Int? = synchronized(guard) {
        if (waiting.isEmpty()) {
            null
        } else if (waiting.containsKey(visible)) {
            visible
        } else if (inFlight.count { it != visible } >= WORKERS - 1) {
            // The pages ahead never take every worker: the one on screen may be the next thing the reader asks for.
            null
        } else {
            waiting.keys.minByOrNull { abs(it - visible) }
        }
    }

    private suspend fun build(index: Int, stream: () -> InputStream?, key: String): File? =
        withContext(Dispatchers.IO) {
            val bytes = runCatching { stream()?.use { it.readBytes() } }.getOrNull() ?: return@withContext null
            var page = decode(bytes, shrink = true) ?: return@withContext null
            try {
                val script = scriptOf(chapterId, page)
                val readStarted = System.currentTimeMillis()
                var blocks = readAll(page, scriptsFor(script))
                Log.d(
                    TAG,
                    "page $index: script=$script blocks=${blocks.size} size=${page.width}x${page.height}",
                )
                if (isThin(blocks, page)) {
                    // A page that gives back few bubbles, or little text for its size, has not really been read:
                    // small words are lost when a big page is read at a smaller size, and the chapter's script can
                    // be the wrong one for this page. It is read again at its own size with every model, and what
                    // the two readings found is kept together, each piece once.
                    val full = decode(bytes, shrink = false)
                    val wider = full ?: page
                    val again = readAll(wider, PageScript.entries.toList())
                    val before = if (full != null) blocks.map { scaledTo(it, page, full) } else blocks
                    val merged = PageOcr.merge(listOf(again, before))
                    Log.d(
                        TAG,
                        "page $index: read again at ${wider.width}x${wider.height}, blocks=${merged.size} " +
                            "(was ${blocks.size})",
                    )
                    // The boxes and the picture they came from have to stay together: a box read on the small
                    // page means nothing on the full one, and the words would land in another bubble.
                    if (full != null) {
                        page.recycle()
                        page = full
                    }
                    blocks = merged
                }
                // What the reader invents on blank paper is a mark or a stray letter, not words, and is left alone.
                blocks = blocks.filter { hasWords(it.text) }
                if (blocks.isEmpty()) {
                    Log.w(TAG, "page $index: no text was found on the page")
                    return@withContext null
                }
                // The reader splits one bubble into several pieces: they are translated and written as one.
                blocks = BubbleMerge.merge(blocks, script)
                val translateStarted = System.currentTimeMillis()
                val lines = translate(script, blocks)
                val translateMs = System.currentTimeMillis() - translateStarted
                Log.d(
                    TAG,
                    "page $index: read=${blocks.size} translated=${lines.size} failed=${blocks.size - lines.size} " +
                        "ocrMs=${translateStarted - readStarted} translateMs=$translateMs",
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
        val chapter = chapterId
        val target = language
        // The chunks of a page are independent, so they are asked together and the page waits for the slowest.
        val answers = coroutineScope {
            blocks.chunked(MAX_LINES).map { chunk ->
                val asked = chunk.map { it.copy(text = sentenceOf(it.text, script)) }
                async {
                    val first = api.translate(chapter, target, script, asked)
                    // A chunk that met no provider at all is asked once more before its lines are given up on.
                    if (first is TranslationApi.Outcome.Unavailable) {
                        delay(RETRY_MILLIS)
                        api.translate(chapter, target, script, asked)
                    } else {
                        first
                    }
                }
            }.awaitAll()
        }
        for (answer in answers) {
            when (answer) {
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
        val retries = coroutineScope {
            missing.chunked(GAP_LINES).map { gap ->
                val alone = gap.map { it.copy(text = sentenceOf(it.text, script)) }
                async { alone.size to api.translate(chapter, target, script, alone) }
            }.awaitAll()
        }
        for ((asked, again) in retries) {
            if (again is TranslationApi.Outcome.Done) out.putAll(again.lines)
            Log.d(TAG, "asked again for $asked lines, got ${(again as? TranslationApi.Outcome.Done)?.lines?.size ?: 0}")
        }
        return out
    }

    /** The chapter's script, found once: pages that start together wait for the first answer instead of each asking. */
    private suspend fun scriptOf(chapter: Long, page: Bitmap): PageScript {
        synchronized(guard) { scripts[chapter] }?.let { return it }
        return detecting.withLock {
            synchronized(guard) { scripts[chapter] } ?: PageOcr.script(page).also {
                synchronized(guard) { scripts[chapter] = it }
            }
        }
    }

    /** Two letters make a word; a single letter of another script, such as a kana or a hanzi, is one already. */
    private fun hasWords(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        return letters.length >= 2 || letters.any { it.code > LATIN_END }
    }

    /** Few bubbles, or text that covers very little of a page that has few bubbles: the page is read again. */
    private fun isThin(blocks: List<PageBlock>, page: Bitmap): Boolean {
        if (blocks.size < THIN_PAGE) return true
        if (blocks.size >= PLENTY_OF_BLOCKS) return false
        val text = blocks.sumOf { it.box.width().toLong() * it.box.height() }
        return text * 100 < page.width.toLong() * page.height * MIN_TEXT_PERCENT
    }

    /** [block] moved from the picture [from] onto the picture [to], which is the same page at another size. */
    private fun scaledTo(block: PageBlock, from: Bitmap, to: Bitmap): PageBlock {
        val across = to.width.toFloat() / from.width
        val down = to.height.toFloat() / from.height
        val box = Rect(
            (block.box.left * across).toInt(),
            (block.box.top * down).toInt(),
            (block.box.right * across).toInt(),
            (block.box.bottom * down).toInt(),
        )
        return block.copy(box = box, lineHeight = (block.lineHeight * down).toInt())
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
        while (tooBig(bounds, sample, shrink)) sample *= 2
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

    /** The small copy is bounded in width and size; the full one only in size, so a very long strip still fits. */
    private fun tooBig(bounds: BitmapFactory.Options, sample: Int, shrink: Boolean): Boolean {
        val pixels = (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample)
        if (!shrink) return pixels > MAX_FULL_PIXELS
        return bounds.outWidth / sample > MAX_WIDTH || pixels > MAX_PIXELS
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

        /** Fewer bubbles than this means the page was not really read, and it is read again. */
        const val THIN_PAGE = 4

        const val LATIN_END = 0x24F

        /** A page with this many bubbles was read, however little of it the writing covers. */
        const val PLENTY_OF_BLOCKS = 10

        /** Under this share of the page covered by writing, a page with few bubbles is read again. */
        const val MIN_TEXT_PERCENT = 2

        /** How long to wait before asking a second time for a page that met no provider. */
        const val RETRY_MILLIS = 800L
        const val OVERLAP = 120
        const val MAX_WIDTH = 2400
        const val MAX_PIXELS = 12_000_000L
        const val MAX_FULL_PIXELS = 25_000_000L
    }
}
