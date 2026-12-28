package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.max
import kotlin.math.min

/**
 * Taking the page's own words out of the picture and writing the translation where they were.
 *
 * A block of text is covered with the page's own colours, taken from the pixels just outside the block row by
 * row, so a bubble stays its own white and a block over a drawing keeps the drawing's shading instead of turning
 * into a rectangle. The translation is written at the largest size that fits inside the block, and never outside
 * it.
 */
internal object PagePainter {

    /**
     * Paints [page] with [lines], each where its own block was. [rightToLeft] lays the words out the way Arabic,
     * Persian and Urdu are read, and [typeface] is the face they are written in. The number of blocks painted is
     * returned.
     */
    fun paint(
        page: Bitmap,
        blocks: List<PageBlock>,
        lines: Map<Int, String>,
        rightToLeft: Boolean = false,
        typeface: Typeface? = null,
        written: MutableList<Rect>? = null,
    ): Int {
        val canvas = Canvas(page)
        val jobs = ArrayList<Job>()
        for (block in blocks) {
            val text = lines[block.id]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val box = tight(block.box, page)
            if (box.width() < 4 || box.height() < 4) continue
            // The paper the block sits on is read first, from the ring just outside the words, where the bubble's
            // own border and its shadow never reach: a white bubble gives white, a dark green one its dark green.
            val paper = paper(page, box)
            // The room the words may use: the inside of the bubble the block sits in, found by walking out from the
            // block while the page still shows that same paper. A bubble's words then have the whole bubble to be
            // written in, at the size the original had, instead of the few pixels the block itself covers. Text
            // that sits in no bubble, a caption or a line of narration over the art, stops at the drawing.
            // The bubble is walked row by row from the block's own middle: a row of an oval is only as wide as the
            // oval is at that height, so growing whole rows at a time stopped at the widest row and left the words a
            // thin strip. Row by row gives the bubble's own shape, and the shape is what the words are cut at.
            val shape = shape(page, box, paper)
            val room = shape?.bounds ?: inside(page, box, paper)?.let { near(box, it) }
                ?: near(box, inside(page, box, LIGHT) ?: box)
            // A bubble is often shaded, darker at one end than the other: the fill runs from the paper above the
            // words to the paper below them, so the patch it makes has the bubble's own shading in it.
            val top = band(page, box.left, box.right, box.top - max(3, box.height() / 3))
            val bottom = band(page, box.left, box.right, box.bottom + max(3, box.height() / 3))
            // A bubble is drawn as a shape, not as a box: a round one is an ellipse, and words that reach past it
            // are cut at the shape instead of being written on the drawing behind the bubble.
            jobs.add(Job(block.id, text, box, room, top, bottom, shape?.path))
        }
        // Every old word goes first, and only then is anything written: a fill drawn after a translation would
        // wipe the edge of it, and a word left outside every fill would show beside its own translation.
        // The room each translation was written in is handed back: the whole bubble it was written in, not the box
        // its old words were read from, so a reading of the page afterwards knows exactly what is its own writing.
        written?.let { into -> jobs.forEach { into.add(Rect(it.room)) } }
        for (job in jobs) cover(canvas, page, job.room, job.box, job.top, job.bottom, job.shape)
        val written = jobs.mapTo(HashSet()) { it.id }
        for (block in blocks) {
            if (block.id in written) continue
            // A piece of the same bubble the translation did not take: its words are under the new ones, so they
            // go too instead of showing beside them.
            val owner = jobs.firstOrNull { it.room.contains(block.box.centerX(), block.box.centerY()) } ?: continue
            cover(canvas, page, owner.room, tight(block.box, page), owner.top, owner.bottom, owner.shape)
        }
        var painted = 0
        for (job in jobs) {
            val paper = if (luma(job.top) > luma(job.bottom)) job.top else job.bottom
            val done = draw(canvas, job.text, job.room, paper, job.box.height(), rightToLeft, typeface, job.shape)
            if (done) painted++
        }
        return painted
    }

    /** One translation waiting to be written: where it goes, and the paper under it. */
    private class Job(
        val id: Int,
        val text: String,
        val box: Rect,
        val room: Rect,
        val top: Int,
        val bottom: Int,
        val shape: Path?,
    )

    /**
     * The old words go under a flat fill of the bubble's own colour, kept inside the room: a blurred copy of the
     * block leaves the words it covered showing through as a grey smear. The reader's box holds the middle of the
     * old line, not its tails: the fill reaches a little past it, and the room keeps it off the bubble's own border.
     */
    private fun cover(
        canvas: Canvas,
        page: Bitmap,
        room: Rect,
        box: Rect,
        top: Int,
        bottom: Int,
        shape: Path?,
    ) {
        val margin = max(2, box.height() / 4)
        val covered = Rect(box).apply { inset(-margin, -margin) }
        canvas.save()
        if (shape != null) canvas.clipPath(shape) else canvas.clipRect(room)
        // A bubble is shaded: one colour for the whole patch is a rectangle by definition. Every row of the patch
        // is painted with the paper found on that row, just outside the words, so the patch follows the bubble's own
        // shading and has no edge to see.
        val paint = Paint().apply {
            style = Paint.Style.FILL
            maskFilter = BlurMaskFilter(FEATHER, BlurMaskFilter.Blur.NORMAL)
        }
        for (y in covered.top until covered.bottom) {
            val left = at(page, covered.left - 2, y)
            val right = at(page, covered.right + 2, y)
            paint.shader = if (left == right) {
                null
            } else {
                LinearGradient(
                    0f,
                    0f,
                    covered.width().toFloat(),
                    0f,
                    left,
                    right,
                    Shader.TileMode.CLAMP,
                )
            }
            paint.color = left
            canvas.drawRect(covered.left.toFloat(), y.toFloat(), covered.right.toFloat(), (y + 1).toFloat(), paint)
        }
        canvas.restore()
    }

    /**
     * The inside of the bubble a block sits in, found by flooding out from the words.
     *
     * A pixel belongs to the bubble when its brightness is close to the bubble's paper and it is not a line: a
     * border, an outline, the edge of a drawing. The fill starts on the paper just outside the words and spreads
     * until it meets a line, so what comes out is the bubble's own shape, round or square or anything else, and the
     * same shape is what the words are written in, what is filled, and what they are cut at.
     */
    private fun shape(page: Bitmap, box: Rect, paper: Int): Shape? {
        val window = Rect(
            max(0, box.left - max(60, box.width() * 2)),
            max(0, box.top - max(60, box.height() * 3)),
            min(page.width, box.right + max(60, box.width() * 2)),
            min(page.height, box.bottom + max(60, box.height() * 3)),
        )
        val width = window.width()
        val height = window.height()
        if (width < 8 || height < 8) return null
        val shade = luma(paper)
        fun inside(x: Int, y: Int): Boolean {
            val here = at(page, window.left + x, window.top + y)
            if (kotlin.math.abs(luma(here) - shade) > TOLERANCE) return false
            // A line: a border, an outline, the edge of a drawing. The fill stops at it even when its colour is the
            // paper's, which is what keeps a white bubble on a white page from spreading over the whole page.
            val across = kotlin.math.abs(
                luma(at(page, window.left + x + 1, window.top + y)) -
                    luma(at(page, window.left + x - 1, window.top + y)),
            )
            val down = kotlin.math.abs(
                luma(at(page, window.left + x, window.top + y + 1)) -
                    luma(at(page, window.left + x, window.top + y - 1)),
            )
            return across + down < EDGE
        }
        val filled = java.util.BitSet(width * height)
        val queue = IntArray(min(width * height, FILL_LIMIT))
        var head = 0
        var tail = 0
        fun seed(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= width || y >= height) return
            val i = y * width + x
            if (filled.get(i) || !inside(x, y)) return
            filled.set(i)
            if (tail < queue.size) queue[tail++] = i
        }
        for (x in 0 until width) {
            seed(x, box.top - window.top - 1)
            seed(x, box.bottom - window.top + 1)
        }
        for (y in 0 until height) {
            seed(box.left - window.left - 1, y)
            seed(box.right - window.left + 1, y)
        }
        while (head < tail) {
            val i = queue[head++]
            val x = i % width
            val y = i / width
            seed(x - 1, y)
            seed(x + 1, y)
            seed(x, y - 1)
            seed(x, y + 1)
        }
        if (tail == 0) return null
        val lefts = IntArray(height) { width }
        val rights = IntArray(height) { -1 }
        var top = height
        var bottom = -1
        var left = width
        var right = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (!filled.get(y * width + x)) continue
                if (x < lefts[y]) lefts[y] = x
                if (x > rights[y]) rights[y] = x
            }
            if (rights[y] < 0) continue
            if (y < top) top = y
            bottom = y
            left = min(left, lefts[y])
            right = max(right, rights[y])
        }
        if (bottom <= top) return null
        val bounds = Rect(left + window.left, top + window.top, right + window.left, bottom + window.top)
        if (bounds.width() < box.width() || bounds.height() < box.height()) return null
        val cover = filled.cardinality().toFloat() / (width * height)
        if (cover > LEAK) return null
        val path = Path()
        path.moveTo((lefts[top] + window.left).toFloat(), (top + window.top).toFloat())
        for (y in top..bottom) {
            if (rights[y] < 0) continue
            path.lineTo((lefts[y] + window.left).toFloat(), (y + window.top).toFloat())
        }
        for (y in bottom downTo top) {
            if (rights[y] < 0) continue
            path.lineTo((rights[y] + window.left).toFloat(), (y + window.top).toFloat())
        }
        path.close()
        return Shape(bounds, path, cover)
    }

    /** What a block's bubble came out as, for the check on a device to report. */
    internal fun describe(page: Bitmap, box: Rect): String {
        val tight = tight(box, page)
        val found = shape(page, tight, paper(page, tight))
        if (found == null) return "shape=none box=${tight.width()}x${tight.height()}"
        val b = found.bounds
        return "shape=${b.width()}x${b.height()} cover=${"%.2f".format(found.cover)} " +
            "grew=${b.width() - tight.width()}x${b.height() - tight.height()}"
    }

    private class Shape(val bounds: Rect, val path: Path, val cover: Float)

    /**
     * The part of the bubble the words may use: the same on every side of the block, as far as the bubble goes and
     * no further than half the block again. Borderless balloons have no edge to stop at, and a room that spread
     * across the whole of the white around them put the words in another bubble.
     */
    private fun near(box: Rect, found: Rect): Rect {
        val across = minOf(box.left - found.left, found.right - box.right, max(GROW_MIN, box.width() / 2))
        val down = minOf(box.top - found.top, found.bottom - box.bottom, max(GROW_MIN, box.height() * 3 / 5))
        return Rect(box.left - across, box.top - down, box.right + across, box.bottom + down)
    }

    /**
     * The block itself, a little wider for the letters that hang over their box, and never thinner than a line of
     * writing needs: a sliver of a block is grown around its middle, so it is still covered and still translated.
     * Kept inside the page.
     */
    private fun tight(box: Rect, page: Bitmap): Rect = Rect(box).apply {
        inset(-2, -2)
        val thin = MIN_BOX - height()
        if (thin > 0) inset(0, -((thin + 1) / 2))
        val narrow = MIN_BOX - width()
        if (narrow > 0) inset(-((narrow + 1) / 2), 0)
        left = max(0, left)
        top = max(0, top)
        right = min(page.width, right)
        bottom = min(page.height, bottom)
    }

    /**
     * The colour of the paper the words sit on, read from the ring just outside the block, where no letter reaches
     * and the bubble's own border and shadow are still far away: a white bubble gives its white and a dark one its
     * dark, whatever is drawn behind the bubble.
     */
    private fun paper(page: Bitmap, box: Rect): Int {
        val ring = ArrayList<Int>(128)
        val out = max(3, box.height() / 3)
        val step = max(1, box.width() / 16)
        var x = box.left
        while (x <= box.right) {
            ring.add(at(page, x, box.top - out))
            ring.add(at(page, x, box.bottom + out))
            x += step
        }
        var y = box.top
        while (y <= box.bottom) {
            ring.add(at(page, box.left - out, y))
            ring.add(at(page, box.right + out, y))
            y += step
        }
        // The middle of the ring, so one letter's glow or one fleck of the drawing is not taken for the paper.
        val sorted = ring.sortedBy { luma(it) }
        return if (sorted.isEmpty()) Color.WHITE else sorted[sorted.size / 2]
    }

    /** The colour of one row of paper between two points: the middle of it, so a letter or a glow is not taken. */
    private fun band(page: Bitmap, left: Int, right: Int, y: Int): Int {
        val row = ArrayList<Int>(max(1, right - left))
        var x = max(0, left)
        val end = min(page.width - 1, right)
        while (x <= end) {
            row.add(at(page, x, y))
            x += max(1, (end - left) / 24)
        }
        if (row.isEmpty()) return Color.WHITE
        val sorted = row.sortedBy { luma(it) }
        return sorted[sorted.size / 2]
    }

    // The room a block may write in: the block's own rect, grown outwards while the edge it grows into is empty
    // paper. It stops at the bubble's border, at a bar inside the bubble, and at the drawing, so a slanted bubble's
    // box no longer decides where the words go. Null when the growth never meets an edge, which is what a line of
    // noise on blank paper looks like.
    internal fun inside(page: Bitmap, box: Rect, paper: Int = LIGHT): Rect? {
        var left = box.left
        var right = box.right
        var top = box.top
        var bottom = box.bottom
        val guard = page.width + page.height
        var steps = 0
        while (left > 0 && steps++ < guard && columnPaper(page, left - 1, top, bottom, paper)) left--
        steps = 0
        while (right < page.width - 1 && steps++ < guard && columnPaper(page, right + 1, top, bottom, paper)) right++
        steps = 0
        while (top > 0 && steps++ < guard && rowPaper(page, top - 1, left, right, paper)) top--
        steps = 0
        while (bottom < page.height - 1 && steps++ < guard && rowPaper(page, bottom + 1, left, right, paper)) bottom++
        val found = Rect(left, top, right, bottom)
        if (found.width() < box.width() || found.height() < box.height()) return null
        if (found.width() >= page.width - 2 || found.height() >= page.height - 2) return null
        return found
    }

    private fun columnPaper(page: Bitmap, x: Int, top: Int, bottom: Int, paper: Int): Boolean {
        var y = top
        while (y <= bottom) {
            if (!like(at(page, x, y), paper)) return false
            y += max(1, (bottom - top) / 40)
        }
        return true
    }

    private fun rowPaper(page: Bitmap, y: Int, left: Int, right: Int, paper: Int): Boolean {
        var x = left
        while (x <= right) {
            if (!like(at(page, x, y), paper)) return false
            x += max(1, (right - left) / 40)
        }
        return true
    }

    /** Whether a pixel is the same paper as the block sits on, near enough for a bubble's own shading. */
    private fun like(colour: Int, paper: Int): Boolean {
        if (paper == LIGHT) return luma(colour) > LIGHT
        val dr = Color.red(colour) - Color.red(paper)
        val dg = Color.green(colour) - Color.green(paper)
        val db = Color.blue(colour) - Color.blue(paper)
        return dr * dr + dg * dg + db * db <= PAPER_TOLERANCE
    }

    private fun at(page: Bitmap, x: Int, y: Int): Int =
        page.getPixel(x.coerceIn(0, page.width - 1), y.coerceIn(0, page.height - 1))

    private fun luma(colour: Int): Int =
        (Color.red(colour) * 299 + Color.green(colour) * 587 + Color.blue(colour) * 114) / 1000

    /**
     * The translation, at the largest size that still fits the space the original had, centred both ways. A line
     * too long for the box is written smaller and over more lines; a line that still does not fit is cut with an
     * ellipsis rather than written outside the box it belongs to.
     */
    private fun draw(
        canvas: Canvas,
        text: String,
        box: Rect,
        background: Int,
        lineHeight: Int,
        rightToLeft: Boolean,
        typeface: Typeface?,
        shape: Path?,
    ): Boolean {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.color = if (luma(background) > 140) Color.BLACK else Color.WHITE
        if (typeface != null) paint.typeface = typeface
        // A small box keeps a small margin, so there is still room left to write in.
        val padding = (min(box.width(), box.height()) / 6).coerceIn(1, PADDING)
        val width = box.width() - padding * 2
        val height = box.height() - padding * 2
        if (width < 4 || height < 4) return false
        val direction = if (rightToLeft) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR

        // The largest size the box can hold, so the translation fills the room the original words had; it only
        // comes down when the words do not fit at that size.
        var size = min(height.toFloat(), MAX_SIZE)
        var ready: StaticLayout? = null
        while (size >= MIN_SIZE) {
            paint.textSize = size
            val candidate = layoutOf(text, paint, width, direction, maxLines(height, paint))
            if (fits(candidate, width, height)) {
                ready = candidate
                break
            }
            size -= 1f
        }
        val layout = ready ?: run {
            // Nothing fits at a readable size: take the smallest one and cut, rather than write outside the box.
            paint.textSize = MIN_SIZE
            layoutOf(text, paint, width, direction, maxLines(height, paint), ellipsize = true)
        }
        canvas.save()
        // The words are cut at the bubble's own shape: nothing of the translation is written on the drawing behind
        // the bubble, however long the line is.
        if (shape != null) canvas.clipPath(shape) else canvas.clipRect(box)
        canvas.translate(box.left.toFloat() + padding, box.top + padding + (height - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restore()
        return true
    }

    /** A layout fits when it is no taller than the box and no line of it is wider. */
    private fun fits(layout: StaticLayout, width: Int, height: Int): Boolean {
        if (layout.height > height) return false
        for (line in 0 until layout.lineCount) {
            if (layout.getLineWidth(line) > width) return false
        }
        return layout.lineCount > 0
    }

    private fun maxLines(height: Int, paint: TextPaint): Int {
        val metrics = paint.fontMetrics
        val line = metrics.bottom - metrics.top
        return max(1, (height / line).toInt())
    }

    private fun layoutOf(
        text: String,
        paint: TextPaint,
        width: Int,
        direction: TextDirectionHeuristic,
        maxLines: Int,
        ellipsize: Boolean = false,
    ): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setTextDirection(direction)
            .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
            .setMaxLines(maxLines)
            .setEllipsize(if (ellipsize) TextUtils.TruncateAt.END else null)
            .build()

    private const val PADDING = 5
    private const val MIN_BOX = 14
    private const val GROW_MIN = 8

    /** How many rows a bubble's shape is walked before it is taken to be the whole page. */
    private const val WALK = 4_000
    private const val MIN_SIZE = 3.5f
    private const val MAX_SIZE = 72f

    /** How far a pixel may sit from the block's paper and still be that paper. */
    private const val PAPER_TOLERANCE = 2_000

    /** How far a pixel's brightness may sit from the bubble's paper and still be that paper. */
    private const val TOLERANCE = 40

    /** Above this much change across a pixel it is a line, and the fill stops there. */
    private const val EDGE = 60

    /** A fill that spreads over more than this share of the window is the page, not a bubble. */
    private const val LEAK = 0.62f

    /** How many pixels a fill may take before it is taken to have run away. */
    private const val FILL_LIMIT = 400_000

    /** How far the fill's edge fades, in pixels. */
    private const val FEATHER = 12f

    // What counts as empty paper.
    private const val LIGHT = 205
}
