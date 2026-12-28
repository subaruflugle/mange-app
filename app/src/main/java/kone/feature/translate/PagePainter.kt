package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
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
    ): Int {
        val canvas = Canvas(page)
        val jobs = ArrayList<Job>()
        for (block in blocks) {
            val text = lines[block.id]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val box = tight(block.box, page)
            if (box.width() < 4 || box.height() < 4) continue
            // The room the words may use: the bubble itself when the artwork shows where it ends, and never far
            // from the block, so the words stay in the bubble they were read in. A block that is not inside
            // anything is the reader's noise, and nothing is written for it.
            val found = inside(page, box) ?: if (enclosed(page, box)) box else continue
            val room = near(box, found)
            // The bubble's own colour is read before anything is painted, so a neighbour's fill is never mistaken
            // for it.
            jobs.add(Job(block.id, text, box, room, edgeColour(page, room)))
        }
        // Every old word goes first, and only then is anything written: a fill drawn after a translation would
        // wipe the edge of it, and a word left outside every fill would show beside its own translation.
        for (job in jobs) cover(canvas, job.room, job.box, job.background)
        val written = jobs.mapTo(HashSet()) { it.id }
        for (block in blocks) {
            if (block.id in written) continue
            // A piece of the same bubble the translation did not take: its words are under the new ones, so they
            // go too instead of showing beside them.
            val owner = jobs.firstOrNull { it.room.contains(block.box.centerX(), block.box.centerY()) } ?: continue
            cover(canvas, owner.room, tight(block.box, page), owner.background)
        }
        var painted = 0
        for (job in jobs) {
            if (draw(canvas, job.text, job.room, job.background, job.box.height(), rightToLeft, typeface)) painted++
        }
        return painted
    }

    /** One translation waiting to be written: where it goes, and the paper under it. */
    private class Job(val id: Int, val text: String, val box: Rect, val room: Rect, val background: Int)

    /**
     * The old words go under a flat fill of the bubble's own colour, kept inside the room: a blurred copy of the
     * block leaves the words it covered showing through as a grey smear. The reader's box holds the middle of the
     * old line, not its tails: the fill reaches a little past it, and the room keeps it off the bubble's own border.
     */
    private fun cover(canvas: Canvas, room: Rect, box: Rect, background: Int) {
        val margin = max(2, box.height() / 4)
        val covered = Rect(box).apply { inset(-margin, -margin) }
        canvas.save()
        canvas.clipRect(room)
        canvas.drawRect(covered, fill(background))
        canvas.restore()
    }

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

    // The colours just outside the box, which are what the box has to be filled with.
    // The colour of the paper the words sit on: read from the ring just inside the room's own edge, where no word
    // ever reaches, so a white bubble gives white and a dark one gives its dark.
    private fun edgeColour(page: Bitmap, room: Rect): Int {
        val points = ArrayList<Int>(512)
        val step = max(1, room.width() / 24)
        var x = room.left + 1
        while (x < room.right - 1) {
            points.add(at(page, x, room.top + 1))
            points.add(at(page, x, room.bottom - 1))
            x += step
        }
        var y = room.top + 1
        while (y < room.bottom - 1) {
            points.add(at(page, room.left + 1, y))
            points.add(at(page, room.right - 1, y))
            y += step
        }
        // The ring touches the bubble's own border, which is darker than the paper: on a light bubble the fill is
        // the brightest colour found, and on a dark one the darkest, so the fill is the paper and never its edge.
        val all = points.toIntArray()
        if (all.isEmpty()) return Color.WHITE
        val sorted = all.sortedBy { luma(it) }
        val middle = luma(sorted[sorted.size / 2])
        return if (middle > 128) sorted.last() else sorted.first()
    }

    private fun fill(colour: Int): Paint = Paint().apply {
        color = colour
        style = Paint.Style.FILL
        // The fill's edge fades instead of ending in a line, so the paper shows no rectangle behind the words.
        maskFilter = BlurMaskFilter(FEATHER, BlurMaskFilter.Blur.NORMAL)
    }

    // The room a block may write in: the block's own rect, grown outwards while the edge it grows into is empty
    // paper. It stops at the bubble's border, at a bar inside the bubble, and at the drawing, so a slanted bubble's
    // box no longer decides where the words go. Null when the growth never meets an edge, which is what a line of
    // noise on blank paper looks like.
    internal fun inside(page: Bitmap, box: Rect): Rect? {
        var left = box.left
        var right = box.right
        var top = box.top
        var bottom = box.bottom
        val guard = page.width + page.height
        var steps = 0
        while (left > 0 && steps++ < guard && columnEmpty(page, left - 1, top, bottom)) left--
        steps = 0
        while (right < page.width - 1 && steps++ < guard && columnEmpty(page, right + 1, top, bottom)) right++
        steps = 0
        while (top > 0 && steps++ < guard && rowEmpty(page, top - 1, left, right)) top--
        steps = 0
        while (bottom < page.height - 1 && steps++ < guard && rowEmpty(page, bottom + 1, left, right)) bottom++
        val found = Rect(left, top, right, bottom)
        if (found.width() < box.width() || found.height() < box.height()) return null
        if (found.width() >= page.width - 2 || found.height() >= page.height - 2) return null
        return found
    }

    private fun columnEmpty(page: Bitmap, x: Int, top: Int, bottom: Int): Boolean {
        var y = top
        while (y <= bottom) {
            if (!empty(page, x, y)) return false
            y += max(1, (bottom - top) / 40)
        }
        return true
    }

    private fun rowEmpty(page: Bitmap, y: Int, left: Int, right: Int): Boolean {
        var x = left
        while (x <= right) {
            if (!empty(page, x, y)) return false
            x += max(1, (right - left) / 40)
        }
        return true
    }

    // Something drawn near the block: a bubble's border, the lines of the art, a caption box's edge. A line the
    // reader invented on blank paper has nothing around it at all.
    private fun enclosed(page: Bitmap, box: Rect): Boolean {
        val step = max(1, min(box.width(), box.height()) / 12)
        for (depth in intArrayOf(5, 12, 22, 34, 48, 64)) {
            var x = box.left - depth
            while (x < box.right + depth) {
                if (dark(page, x, box.top - depth) || dark(page, x, box.bottom + depth)) return true
                x += step
            }
            var y = box.top - depth
            while (y < box.bottom + depth) {
                if (dark(page, box.left - depth, y) || dark(page, box.right + depth, y)) return true
                y += step
            }
        }
        return false
    }

    private fun empty(page: Bitmap, x: Int, y: Int): Boolean = luma(at(page, x, y)) > LIGHT

    private fun dark(page: Bitmap, x: Int, y: Int): Boolean = luma(at(page, x, y)) < DARK

    private fun at(page: Bitmap, x: Int, y: Int): Int =
        page.getPixel(x.coerceIn(0, page.width - 1), y.coerceIn(0, page.height - 1))

    /** The colour most of the surround is: a bubble's white, not the mix of it and the drawing behind it. */
    private fun dominantOf(colours: IntArray): Int {
        if (colours.isEmpty()) return Color.WHITE
        val counts = HashMap<Int, Int>(64)
        for (colour in colours) {
            val key = Color.rgb(Color.red(colour) / 8 * 8, Color.green(colour) / 8 * 8, Color.blue(colour) / 8 * 8)
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts.maxByOrNull { it.value }?.key ?: Color.WHITE
    }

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
    private const val MIN_SIZE = 3.5f
    private const val MAX_SIZE = 48f

    /** How far the fill's edge fades, in pixels. */
    private const val FEATHER = 3.5f

    // What counts as empty paper, and what counts as a drawn line.
    private const val LIGHT = 205
    private const val DARK = 90
}
