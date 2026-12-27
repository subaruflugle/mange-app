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
        val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            maskFilter = BlurMaskFilter(FEATHER, BlurMaskFilter.Blur.NORMAL)
        }
        var painted = 0
        for (block in blocks) {
            val text = lines[block.id]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val box = tight(block.box, page)
            if (box.width() < 4 || box.height() < 4) continue
            // The room the words may use: the bubble itself when the artwork shows where it ends. A block that is
            // not inside anything is the reader's noise, and nothing is written for it.
            val room = inside(page, box) ?: if (enclosed(page, box)) box else continue
            val background = dominantOf(surround(page, box))
            val patch = patchOf(page, box)
            // The old words go, and nothing of the bubble's own border goes with them: the fill is kept inside the
            // room, so no grey edge is left lying across the art.
            canvas.save()
            canvas.clipRect(room)
            canvas.drawBitmap(patch, box.left.toFloat(), box.top.toFloat(), soft)
            canvas.restore()
            patch.recycle()
            if (draw(canvas, text, room, background, box.height(), rightToLeft, typeface)) painted++
        }
        return painted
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
     * The block's own colours, row by row: each line of the patch runs from the colour just left of the block to
     * the colour just right of it. A flat bubble comes out flat, a shaded drawing keeps its shading.
     */
    private fun patchOf(page: Bitmap, box: Rect): Bitmap {
        val width = box.width()
        val height = box.height()
        val pixels = IntArray(width * height)
        val leftX = (box.left - 2).coerceIn(0, page.width - 1)
        val rightX = (box.right + 1).coerceIn(0, page.width - 1)
        val span = (width - 1).coerceAtLeast(1)
        for (row in 0 until height) {
            val y = (box.top + row).coerceIn(0, page.height - 1)
            val left = page.getPixel(leftX, y)
            val right = page.getPixel(rightX, y)
            for (column in 0 until width) {
                val share = column.toFloat() / span
                val red = (Color.red(left) + (Color.red(right) - Color.red(left)) * share).toInt()
                val green = (Color.green(left) + (Color.green(right) - Color.green(left)) * share).toInt()
                val blue = (Color.blue(left) + (Color.blue(right) - Color.blue(left)) * share).toInt()
                pixels[row * width + column] = Color.rgb(red, green, blue)
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    /** The colours just outside the box, which are what the box has to be filled with. */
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

    private fun surround(page: Bitmap, box: Rect): IntArray {
        val step = max(1, box.width() / 40)
        val points = ArrayList<Int>(256)
        val above = (box.top - 3).coerceAtLeast(0)
        val below = (box.bottom + 2).coerceAtMost(page.height - 1)
        val leftOf = (box.left - 3).coerceAtLeast(0)
        val rightOf = (box.right + 2).coerceAtMost(page.width - 1)
        var x = box.left
        while (x < box.right) {
            points.add(page.getPixel(x, above))
            points.add(page.getPixel(x, below))
            x += step
        }
        var y = box.top
        while (y < box.bottom) {
            points.add(page.getPixel(leftOf, y))
            points.add(page.getPixel(rightOf, y))
            y += step
        }
        val light = points.filter { luma(it) > 60 }
        // A dark caption box has nothing light around it: its own dark colour is then what the box is filled with.
        return (if (light.size * 4 >= points.size) light else points).toIntArray()
    }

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
    private const val MIN_SIZE = 3.5f
    private const val MAX_SIZE = 48f
    private const val FEATHER = 1.6f

    // What counts as empty paper, and what counts as a drawn line.
    private const val LIGHT = 205
    private const val DARK = 90
}
