package kone.feature.translate

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Putting the pieces of one speech bubble back together.
 *
 * The text reader often cuts a bubble into several blocks, one per few lines. Translated apart, each piece loses the
 * rest of its sentence, and a piece the model cannot make sense of keeps its original words on the page. Pieces
 * that sit right next to each other, in letters of about the same size, are one bubble.
 */
internal object BubbleMerge {

    /** [blocks] with the pieces of each bubble joined, in reading order and numbered again from zero. */
    fun merge(blocks: List<PageBlock>, script: PageScript): List<PageBlock> {
        if (blocks.size < 2) return blocks
        val parent = IntArray(blocks.size) { it }

        fun root(start: Int): Int {
            var at = start
            while (parent[at] != at) {
                parent[at] = parent[parent[at]]
                at = parent[at]
            }
            return at
        }

        val vertical = script != PageScript.LATIN
        for (first in blocks.indices) {
            for (second in first + 1 until blocks.size) {
                if (sameBubble(blocks[first], blocks[second], vertical)) {
                    parent[root(second)] = root(first)
                }
            }
        }

        val groups = blocks.indices.groupBy { root(it) }.values
        return groups
            .map { members -> join(members.map { blocks[it] }, vertical) }
            .sortedWith(compareBy({ it.box.top }, { it.box.left }))
            .mapIndexed { id, block -> block.copy(id = id) }
    }

    private fun sameBubble(a: PageBlock, b: PageBlock, vertical: Boolean): Boolean {
        val letter = letterOf(a, b)
        if (letter <= 0) return false
        if (a.lineHeight > 0 && b.lineHeight > 0) {
            val ratio = a.lineHeight.toFloat() / b.lineHeight
            if (ratio < MIN_RATIO || ratio > MAX_RATIO) return false
        }
        val reach = (letter * REACH).toInt()
        // A column of separate bubbles can line up as neatly as the pieces of one: the pair only joins while the
        // whole thing is still about as tall as one bubble.
        if (max(a.box.bottom, b.box.bottom) - min(a.box.top, b.box.top) > letter * MAX_STACK) return false
        val widthShared = shared(a.box.left, a.box.right, b.box.left, b.box.right)
        val stacked = verticalGap(a.box, b.box) <= reach && widthShared >= OVERLAP
        if (stacked) return true
        // Vertical text runs in columns, so its pieces sit side by side instead of one under the other.
        val heightShared = shared(a.box.top, a.box.bottom, b.box.top, b.box.bottom)
        return vertical && horizontalGap(a.box, b.box) <= reach && heightShared >= OVERLAP
    }

    /** How tall the letters are: what the reader measured, or the thinner side of the smaller box when it did not. */
    private fun letterOf(a: PageBlock, b: PageBlock): Int {
        val measured = max(a.lineHeight, b.lineHeight)
        if (measured > 0) return measured
        return min(min(a.box.width(), a.box.height()), min(b.box.width(), b.box.height()))
    }

    private fun verticalGap(a: Rect, b: Rect): Int = max(0, max(a.top, b.top) - min(a.bottom, b.bottom))

    private fun horizontalGap(a: Rect, b: Rect): Int = max(0, max(a.left, b.left) - min(a.right, b.right))

    /** The share of the shorter span that the two spans have in common, from 0 to 1. */
    private fun shared(startA: Int, endA: Int, startB: Int, endB: Int): Float {
        val common = min(endA, endB) - max(startA, startB)
        val shorter = min(endA - startA, endB - startB)
        if (common <= 0 || shorter <= 0) return 0f
        return common.toFloat() / shorter
    }

    private fun join(members: List<PageBlock>, vertical: Boolean): PageBlock {
        if (members.size == 1) return members.single()
        val box = Rect(members.first().box).apply { members.forEach { union(it.box) } }
        val columns = vertical && box.height() > box.width()
        val ordered = if (columns) {
            members.sortedWith(compareByDescending<PageBlock> { it.box.right }.thenBy { it.box.top })
        } else {
            members.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        }
        val letters = members.map { it.lineHeight }.filter { it > 0 }.sorted()
        val letter = if (letters.isEmpty()) 0 else letters[letters.size / 2]
        return PageBlock(ordered.first().id, ordered.joinToString("\n") { it.text }, box, letter)
    }

    /** Pieces closer than this many letter heights are one bubble. */
    private const val REACH = 2.0f

    /** How much of the narrower piece has to lie under the other for them to be stacked. */
    private const val OVERLAP = 0.5f

    /** Pieces of one bubble can sit a couple of line heights apart on ragged art, but a column of bubbles runs on. */
    private const val MAX_STACK = 12f

    /** Letters of very different sizes are different things: a sound effect is not part of the dialogue. */
    private const val MIN_RATIO = 0.6f
    private const val MAX_RATIO = 1.7f
}
