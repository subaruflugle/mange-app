package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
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
 * A line of text is almost always drawn on one flat colour - the inside of a speech bubble, a caption box -
 * so the box is filled with the colour that most of its surround is. When the surround is not flat, the fill
 * becomes a gradient between its two sides, which is enough to keep a drawn background from turning into a
 * rectangle. The translation is written at the largest size that fits inside the box, and never outside it.
 */
internal object PagePainter {

    /**
     * Paints [page] with [lines], each where its own block was. [rightToLeft] lays the words out the way Arabic,
     * Persian and Urdu are read, and [typeface] is the face they are written in. Every block that has a line is
     * painted, and the number that was painted is returned.
     */
    fun paint(
        page: Bitmap,
        blocks: List<PageBlock>,
        lines: Map<Int, String>,
        rightToLeft: Boolean = false,
        typeface: Typeface? = null,
    ): Int {
        val canvas = Canvas(page)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        var painted = 0
        for (block in blocks) {
            val text = lines[block.id]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val box = boxOf(block.box, page)
            if (box.width() < 8 || box.height() < 8) continue
            val surround = surround(page, box)
            if (surround.isEmpty()) continue
            fill.shader = null
            fill.color = dominantOf(surround)
            canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), fill)
            if (spread(surround) > 48) {
                fill.shader = LinearGradient(
                    box.left.toFloat(),
                    0f,
                    box.right.toFloat(),
                    0f,
                    averageOf(surround, box.left),
                    averageOf(surround, box.right),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), fill)
            }
            if (draw(canvas, text, box, fill.color, rightToLeft, typeface)) painted++
        }
        return painted
    }

    private fun boxOf(box: Rect, page: Bitmap): Rect {
        val grow = max(3, (box.height() * 0.06f).toInt())
        return Rect(box).apply {
            inset(-grow, -grow)
            left = max(0, left)
            top = max(0, top)
            right = min(page.width, right)
            bottom = min(page.height, bottom)
        }
    }

    /** The colours just outside the box, which are what the box has to be filled with. */
    private fun surround(page: Bitmap, box: Rect): IntArray {
        val step = max(1, box.width() / 40)
        val points = ArrayList<Int>(256)
        val above = (box.top - 2).coerceAtLeast(0)
        val below = (box.bottom + 1).coerceAtMost(page.height - 1)
        val leftOf = (box.left - 2).coerceAtLeast(0)
        val rightOf = (box.right + 1).coerceAtMost(page.width - 1)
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
        return points.filter { luma(it) > 60 }.toIntArray()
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

    /** How far apart the colours around the box are: a flat surround needs one colour, a drawing needs more. */
    private fun spread(colours: IntArray): Int {
        if (colours.size < 8) return 0
        var low = 255
        var high = 0
        for (colour in colours) {
            val value = luma(colour)
            low = min(low, value)
            high = max(high, value)
        }
        return high - low
    }

    private fun averageOf(colours: IntArray, x: Int): Int {
        if (colours.isEmpty()) return Color.WHITE
        val half = colours.size / 2
        val slice = if (x < 0) colours.take(max(1, half / 4)) else colours.takeLast(max(1, half / 4))
        val red = slice.sumOf { Color.red(it) } / slice.size
        val green = slice.sumOf { Color.green(it) } / slice.size
        val blue = slice.sumOf { Color.blue(it) } / slice.size
        return Color.rgb(red, green, blue)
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
        rightToLeft: Boolean,
        typeface: Typeface?,
    ): Boolean {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.color = if (luma(background) > 140) Color.BLACK else Color.WHITE
        if (typeface != null) paint.typeface = typeface
        val width = box.width() - PADDING * 2
        val height = box.height() - PADDING * 2
        if (width < 10 || height < 10) return false
        val direction = if (rightToLeft) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR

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
            paint.textSize = MIN_SIZE
            layoutOf(text, paint, width, direction, maxLines(height, paint), ellipsize = true)
        }
        canvas.save()
        canvas.translate(box.left.toFloat() + PADDING, box.top + PADDING + (height - layout.height) / 2f)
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
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setMaxLines(maxLines)
            .setEllipsize(if (ellipsize) TextUtils.TruncateAt.END else null)
            .build()

    private const val PADDING = 5
    private const val MIN_SIZE = 6f
    private const val MAX_SIZE = 48f
}
