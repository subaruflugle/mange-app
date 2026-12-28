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
import kotlinx.coroutines.CompletableDeferred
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
import kotlin.math.max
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

    /** The places on each page that carry the translation, so the page is never read back into itself. */
    private val painted = HashMap<String, List<Rect>>()
    private val scripts = mutableMapOf<Long, PageScript>()
    private val guard = Any()
    private val detecting = Mutex()
    private val tick = Channel<Unit>(Channel.CONFLATED)
    private val workers = ArrayList<Job>()

    /** Pages that have been read and are waiting for their words, and the workers that carry them together. */
    private val batches = Channel<Pending>(Channel.UNLIMITED)
    private val batchWorkers = ArrayList<Job>()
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
        // The bar is on the screen before any page is read: the reader asked for this and sees that it started,
        // instead of a page that looks untouched for as long as the first reading takes.
        _progress.value = Progress(0, maxOf(total, 0))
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
        batchWorkers.forEach { it.cancel() }
        batchWorkers.clear()
        // A page still waiting for a batch is answered with nothing, so its reader draws it as it is.
        while (true) {
            val left = batches.tryReceive().getOrNull() ?: break
            left.answer.complete(emptyMap())
        }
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
            val key = keyOf(chapterId, next)
            val made = try {
                runCatching { build(next, stream, key) }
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
            if (made != null) {
                val done = synchronized(guard) {
                    built.add(next)
                    finished = built.size
                    finished
                }
                _progress.value = Progress(done, maxOf(total, done))
                _done.emit(next)
                // The page is on the screen already; what the first reading missed is filled in behind it.
                val again = runCatching { refine(next, made.script, key) }.getOrDefault(false)
                if (again) _done.emit(next)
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

    /**
     * One page: read it, have its lines translated, draw the answer on it.
     *
     * The three steps are separate because a chapter is translated together: the page is read and its picture is
     * let go, the lines wait with the lines of the pages read beside it for one request that carries them all, and
     * the page is drawn the moment its own words come back. A chapter of nineteen pages is then four requests, not
     * nineteen, and the page on screen still goes on its own first.
     */
    private class Built(val file: File, val script: PageScript)

    private suspend fun build(index: Int, stream: () -> InputStream?, key: String): Built? =
        withContext(Dispatchers.IO) {
            val bytes = runCatching { stream()?.use { it.readBytes() } }.getOrNull() ?: return@withContext null
            // The page on screen keeps its picture: it is drawn the moment its words come back, and reading it a
            // second time would be a part of the wait. The pages behind it are read again instead of held.
            val read = read(index, bytes, keep = index == visible) ?: return@withContext null
            val translateStarted = System.currentTimeMillis()
            var lines = if (index ==
                visible
            ) {
                translate(read.script, read.blocks)
            } else {
                batch(index, read.script, read.blocks)
            }
            // Whatever the batch left out is asked for on its own, so no bubble keeps its original words.
            lines = fillGaps(read.script, read.blocks, lines)
            Log.d(
                TAG,
                "page $index: read=${read.blocks.size} translated=${lines.size} " +
                    "failed=${read.blocks.size - lines.size} ocrMs=${translateStarted - read.started} " +
                    "translateMs=${System.currentTimeMillis() - translateStarted}",
            )
            if (lines.isEmpty()) return@withContext null
            // The picture is read again rather than held while the page waits: several pages wait at once, and a
            // decoded page is many times the size of the bytes it came from.
            val canvas = read.page ?: decode(bytes, shrink = !read.full) ?: return@withContext null
            try {
                // The places the translation was written in, as the painter found them: the whole bubble each time,
                // so reading the page again never takes its own writing for words of the page.
                val written = ArrayList<Rect>()
                PagePainter.paint(
                    page = canvas,
                    blocks = read.blocks,
                    lines = lines,
                    rightToLeft = language in RIGHT_TO_LEFT,
                    typeface = typeface,
                    written = written,
                )
                synchronized(guard) { painted[key] = written }
                val saved = save(canvas, key) ?: return@withContext null
                Built(saved, read.script)
            } finally {
                canvas.recycle()
            }
        }

    /**
     * Reads the page again after it has been written on, and translates what is still in the source language.
     *
     * The words just written are in the reader's own script and are skipped; everything else that reads as text is
     * taken as a block of its own, translated in one small request, and written where it stands. The page is read
     * at most [SWEEP_PASSES] times: a page whose letters no model can read is logged and left, rather than read
     * again and again.
     */
    private suspend fun sweep(index: Int, page: Bitmap, script: PageScript, written: MutableList<Rect>): Boolean {
        var wrote = false
        // What is already written on the page: the words just painted, and anything painted since. A block that
        // sits on top of them is the translation itself read back, and translating it again would write the same
        // words a second time over the first.
        repeat(SWEEP_PASSES) { pass ->
            val found = readAll(page, scriptsFor(script))
            var left = found.filter { hasWords(it.text) && !looksWritten(it.text) && !written(written, it.box) }
            if (left.isEmpty()) {
                // A sound effect drawn large in a decorated face is often too small for the reader at the size the
                // page is shown: the page is read once more, twice as wide, and what it finds is brought back to the
                // page it came from.
                left = larger(page, scriptsFor(script), script).filter { !written(written, it.box) }
                if (left.isEmpty()) {
                    if (pass == 0) Log.d(TAG, "page $index: sweep found nothing left")
                    return wrote
                }
                Log.d(TAG, "page $index: sweep $pass found ${left.size} in a larger reading")
            }
            val blocks = BubbleMerge.merge(left.mapIndexed { i, block -> block.copy(id = i) }, script)
            val lines = fillGaps(script, blocks, emptyMap())
            Log.d(
                TAG,
                "page $index: sweep $pass left=${blocks.size} written=${lines.size} " +
                    "words=${blocks.map { it.text.take(24) }}",
            )
            if (lines.isEmpty()) return wrote
            val drawn = ArrayList<Rect>()
            PagePainter.paint(
                page = page,
                blocks = blocks,
                lines = lines,
                rightToLeft = language in RIGHT_TO_LEFT,
                typeface = typeface,
                written = drawn,
            )
            wrote = true
            written.addAll(drawn)
            // Nothing was gained: the rest of the page reads the same way and would be read for nothing.
            if (lines.size < blocks.size) return wrote
        }
        return wrote
    }

    /**
     * The page as it was saved, read again for what the first reading missed. This runs after the page is already
     * on the reader's screen, so a page that is slow to read again never holds up the one that comes after it.
     */
    private suspend fun refine(index: Int, script: PageScript, key: String): Boolean =
        withContext(Dispatchers.IO) {
            val file = cached(key) ?: return@withContext false
            val page = decode(runCatching { file.readBytes() }.getOrNull() ?: return@withContext false, shrink = false)
                ?: return@withContext false
            try {
                val written = synchronized(guard) { painted[key] }?.toMutableList() ?: ArrayList()
                if (!sweep(index, page, script, written)) return@withContext false
                synchronized(guard) { painted[key] = written }
                save(page, key) != null
            } finally {
                page.recycle()
            }
        }

    /**
     * The page read again at twice its width, for words that are drawn large and decorated and that the reader
     * passes over at the size the page is shown. The blocks come back in the page's own coordinates.
     */
    private suspend fun larger(page: Bitmap, scripts: List<PageScript>, script: PageScript): List<PageBlock> {
        if (page.width >= LARGE_WIDTH) return emptyList()
        val factor = min(2f, LARGE_WIDTH.toFloat() / page.width)
        val wide = runCatching {
            Bitmap.createScaledBitmap(page, (page.width * factor).toInt(), (page.height * factor).toInt(), true)
        }.getOrNull() ?: return emptyList()
        try {
            val found = readAll(wide, scripts)
            return found.filter { hasWords(it.text) }.map { block ->
                block.copy(
                    box = Rect(
                        (block.box.left / factor).toInt(),
                        (block.box.top / factor).toInt(),
                        (block.box.right / factor).toInt(),
                        (block.box.bottom / factor).toInt(),
                    ),
                    lineHeight = (block.lineHeight / factor).toInt(),
                )
            }.mapIndexed { i, block -> block.copy(id = i) }.let { BubbleMerge.merge(it, script) }
        } finally {
            wide.recycle()
        }
    }

    /**
     * Whether a block sits where something has already been written: the middle of it is inside a written block, or
     * most of it is. Such a block is the translation read back, not words of the page.
     */
    private fun written(written: List<Rect>, box: Rect): Boolean {
        for (rect in written) {
            if (rect.contains(box.centerX(), box.centerY())) return true
            // Any overlap at all: a piece of a block that has already been written on is that block's own words.
            if (Rect.intersects(rect, box)) return true
        }
        return false
    }

    /**
     * The place a block was written in, a little wider than the words themselves: the translation is drawn in the
     * bubble around them, so a reading of the page afterwards finds letters just outside the block's own box, and
     * those letters are the translation and not words of the page.
     */
    private fun area(box: Rect): Rect = Rect(box).apply {
        val across = max(8, box.width() / 2)
        val down = max(8, box.height() * 3 / 5)
        inset(-across, -down)
    }

    /**
     * The blocks with the pieces that sit inside a larger one dropped, so one piece of a bubble is not written over
     * the whole of it. Blocks that only touch at their edges are different words and are both kept.
     */
    private fun apart(blocks: List<PageBlock>): List<PageBlock> {
        val kept = ArrayList<PageBlock>(blocks.size)
        for (block in blocks.sortedByDescending { it.box.width().toLong() * it.box.height() }) {
            val inside = kept.any { it.box.contains(block.box.centerX(), block.box.centerY()) }
            if (!inside) kept.add(block)
        }
        return kept.sortedBy { it.box.top }.mapIndexed { i, block -> block.copy(id = i) }
    }

    /** Whether a block is already in the reader's language: the translation just written is not read again. */
    private fun looksWritten(text: String): Boolean {
        val letters = text.count { it.isLetter() }
        if (letters == 0) return false
        val mine = text.count { letter -> TARGET_LETTERS.any { letter in it } }
        return mine * 10 >= letters * 4
    }

    /** A page waiting for its words, and where the answer goes when it comes. */
    private class Pending(
        val index: Int,
        val script: PageScript,
        val blocks: List<PageBlock>,
        val answer: CompletableDeferred<Map<Int, String>>,
    )

    /**
     * Hands a page's lines to the chapter's next request instead of asking for the page alone, and waits for them.
     *
     * The page keeps its place in the queue with the pages read beside it: a request carrying several pages'
     * lines costs about what one page costs, so the chapter is done in a few requests instead of one per page.
     */
    private suspend fun batch(index: Int, script: PageScript, blocks: List<PageBlock>): Map<Int, String> {
        val answer = CompletableDeferred<Map<Int, String>>()
        batches.trySend(Pending(index, script, blocks, answer))
        if (batchWorkers.none { it.isActive }) {
            batchWorkers.clear()
            repeat(BATCH_WORKERS) { batchWorkers.add(scope.launch { batchWork() }) }
        }
        tick.trySend(Unit)
        return answer.await()
    }

    private suspend fun batchWork() {
        while (_mode.value) {
            val first = batches.receive()
            val group = ArrayList<Pending>()
            group.add(first)
            var lines = first.blocks.size
            // The pages are read a few at a time and finish within a moment of each other, so a short wait fills
            // the request instead of sending it with one page in it.
            val gatherUntil = System.currentTimeMillis() + GATHER_MILLIS
            while (group.size < BATCH_PAGES && lines < BATCH_LINES) {
                val left = gatherUntil - System.currentTimeMillis()
                if (left <= 0) break
                val more = withTimeoutOrNull(left) { batches.receive() } ?: break
                group.add(more)
                lines += more.blocks.size
            }
            try {
                val answers = askTogether(group)
                group.forEach { page -> page.answer.complete(answers[page.index] ?: emptyMap()) }
            } finally {
                // A request that was stopped halfway leaves no page waiting on it forever.
                group.forEach { page -> page.answer.complete(emptyMap()) }
            }
        }
    }

    /** One request for several pages' lines, and the answer split back page by page. */
    private suspend fun askTogether(group: List<Pending>): Map<Int, Map<Int, String>> {
        val chapter = chapterId
        val target = language
        val script = synchronized(guard) { scripts[chapter] } ?: group.first().script
        // Each page's line numbers are its own, so they are moved into a slot of their own on the way out and
        // brought back on the way in: two pages in one request must never share a number.
        val wire = ArrayList<PageBlock>()
        group.forEachIndexed { slot, page ->
            page.blocks.forEach { block ->
                wire.add(block.copy(id = slot * SLOT + block.id, text = sentenceOf(block.text, page.script)))
            }
        }
        var outcome = api.translate(chapter, target, script, wire)
        if (outcome is TranslationApi.Outcome.Unavailable) {
            delay(RETRY_MILLIS)
            outcome = api.translate(chapter, target, script, wire)
        }
        when (outcome) {
            is TranslationApi.Outcome.Done -> {
                Log.d(
                    TAG,
                    "batch: pages=${group.size} lines=${wire.size} got=${outcome.lines.size} provider=${outcome.provider}",
                )
                val split = HashMap<Int, HashMap<Int, String>>()
                for ((id, text) in outcome.lines) {
                    split.getOrPut(id / SLOT) { HashMap() }[id % SLOT] = text
                }
                return group.mapIndexed { slot, page -> page.index to (split[slot] ?: emptyMap()) }.toMap()
            }
            TranslationApi.Outcome.SubscribersOnly -> {
                _message.value = Message.SubscribersOnly
                turnOff()
            }
            TranslationApi.Outcome.OutOfPages -> {
                _message.value = Message.OutOfPages
                turnOff()
            }
            TranslationApi.Outcome.SignIn -> {
                _message.value = Message.SignIn
                turnOff()
            }
            TranslationApi.Outcome.Unavailable -> _message.value = Message.Unavailable
        }
        return emptyMap()
    }

    /** A page as it was read: its words, where they sit, and whether the boxes belong to the page at full size. */
    private class Read(
        val script: PageScript,
        val blocks: List<PageBlock>,
        val full: Boolean,
        val started: Long,
        val page: Bitmap?,
    )

    private suspend fun read(index: Int, bytes: ByteArray, keep: Boolean): Read? {
        var page = decode(bytes, shrink = true) ?: return null
        var full = false
        var handed = false
        val started = System.currentTimeMillis()
        try {
            val script = scriptOf(chapterId, page)
            var blocks = readAll(page, scriptsFor(script))
            Log.d(TAG, "page $index: script=$script blocks=${blocks.size} size=${page.width}x${page.height}")
            if (isThin(blocks, page)) {
                // A page that gives back few bubbles, or little text for its size, has not really been read:
                // small words are lost when a big page is read at a smaller size, and the chapter's script can
                // be the wrong one for this page. It is read again at its own size with every model, and what
                // the two readings found is kept together, each piece once.
                val whole = decode(bytes, shrink = false)
                val wider = whole ?: page
                val again = readAll(wider, PageScript.entries.toList())
                val before = if (whole != null) blocks.map { scaledTo(it, page, whole) } else blocks
                val merged = PageOcr.merge(listOf(again, before))
                Log.d(
                    TAG,
                    "page $index: read again at ${wider.width}x${wider.height}, blocks=${merged.size} " +
                        "(was ${blocks.size})",
                )
                // The boxes and the picture they came from have to stay together: a box read on the small
                // page means nothing on the full one, and the words would land in another bubble.
                if (whole != null) {
                    page.recycle()
                    page = whole
                    full = true
                }
                blocks = merged
            }
            // What the reader invents on blank paper is a mark or a stray letter, not words, and is left alone.
            blocks = blocks.filter { hasWords(it.text) }
            if (blocks.isEmpty()) {
                Log.w(TAG, "page $index: no text was found on the page")
                return null
            }
            // The reader splits one bubble into several pieces: they are translated and written as one.
            var merged = BubbleMerge.merge(blocks, script)
            // Words already in the reader's language are left alone: a page that has been translated before, by an
            // older version or by a chapter that came translated, is not written on a second time.
            merged = merged.filterNot { looksWritten(it.text) }
            // Two pieces of the same bubble that overlap are one block: painted apart, they would be written over
            // each other and neither could be read.
            merged = apart(merged)
            Log.d(TAG, "page $index: read=${merged.size} ocrMs=${System.currentTimeMillis() - started}")
            if (keep) handed = true
            return Read(script, merged, full, started, if (keep) page else null)
        } finally {
            if (!handed) page.recycle()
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
        return fillGaps(script, blocks, out)
    }

    /** A line the model left out is asked for on its own, so no bubble keeps its original words. */
    private suspend fun fillGaps(
        script: PageScript,
        blocks: List<PageBlock>,
        had: Map<Int, String>,
    ): Map<Int, String> {
        val out = HashMap<Int, String>(had)
        val missing = blocks.filter { it.id !in out }
        if (missing.isEmpty()) return out
        val chapter = chapterId
        val target = language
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
        const val MAX_WAITING = 80

        /** A chapter request carries this many lines, from up to this many pages, and this many go at once. */
        const val BATCH_LINES = 36
        const val BATCH_PAGES = 4
        const val BATCH_WORKERS = 2

        /** Past this width a page is not read any larger: the reader already sees all a phone can hold. */
        const val LARGE_WIDTH = 1600

        /** How many times a page is read again for the words the first reading missed. */
        const val SWEEP_PASSES = 2

        /** The letters the translation is written in: a block of these has already been translated. */
        val TARGET_LETTERS = listOf(
            '\u0600'..'\u06FF',
            '\u0750'..'\u077F',
            '\uFB50'..'\uFDFF',
            '\uFE70'..'\uFEFF',
            '\u0590'..'\u05FF',
        )

        /** How long a page waits for the pages read beside it before its lines go on their own. */
        const val GATHER_MILLIS = 700L

        /** The room one page's line numbers get in a request that carries several pages. */
        const val SLOT = 1000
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
