package kone.feature.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Taking the page's own words out of the picture and writing the translation where they were.
 *
 * A line of text is almost always drawn on one flat colour - the inside of a speech bubble, a caption box -
 * so the box is filled with the colour that surrounds it. When the surround is not flat, the fill becomes a
 * gradient between its two sides, which is enough to keep a drawn background from turning into a rectangle.
 */
internal object PagePainter {

    fun paint(page: Bitmap, blocks: List<PageBlock>, lines: Map<Int, String>) {
        val canvas = Canvas(page)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        for (block in blocks) {
            val text = lines[block.id]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val box = boxOf(block.box, page)
            if (box.width() < 8 || box.height() < 8) continue
            val surround = surround(page, box)
            if (surround.isEmpty()) continue
            fill.shader = null
            fill.color = medianOf(surround)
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
            draw(canvas, text, box, fill.color)
        }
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

    private fun medianOf(colours: IntArray): Int {
        if (colours.isEmpty()) return Color.WHITE
        val reds = colours.map { Color.red(it) }.sorted()
        val greens = colours.map { Color.green(it) }.sorted()
        val blues = colours.map { Color.blue(it) }.sorted()
        val middle = colours.size / 2
        return Color.rgb(reds[middle], greens[middle], blues[middle])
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

    /** The translation, at the largest size that still fits the space the original had. */
    private fun draw(canvas: Canvas, text: String, box: Rect, background: Int) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.color = if (luma(background) > 140) Color.BLACK else Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        val width = box.width() - PADDING * 2
        val height = box.height() - PADDING * 2
        if (width < 10 || height < 10) return

        var size = min(height.toFloat(), 42f)
        var layout: StaticLayout? = null
        while (size >= 7f) {
            paint.textSize = size
            val candidate = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .build()
            if (candidate.height <= height) {
                layout = candidate
                break
            }
            size -= 1f
        }
        val ready = layout ?: return
        canvas.save()
        canvas.translate(box.left.toFloat() + PADDING, box.top + (height - ready.height) / 2f)
        ready.draw(canvas)
        canvas.restore()
    }

    private fun nearby(a: Int, b: Int): Boolean = abs(a - b) < 24

    private const val PADDING = 4
}
