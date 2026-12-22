package kone.feature.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.text.Bidi

class KomaHistoryRowTest {

    private val numberTemplate = "Chapter %1\$s"
    private val missing = "Chapter not recorded"

    @Test
    fun `a chapter with a number is named by the number`() {
        val chapter = HistoryChapter(id = "8712", name = "The Fall", number = "45")

        assertEquals("Chapter 45", chapterText(chapter, numberTemplate, missing))
    }

    @Test
    fun `a chapter with only a title is named by the title`() {
        assertEquals("The Fall", chapterText(HistoryChapter(name = "The Fall"), numberTemplate, missing))
    }

    @Test
    fun `a record whose backup carried no chapter rows says the chapter is not recorded`() {
        // What Koma's backup leaves behind: the id of its own chapter row, and no name or number with it
        assertEquals(missing, chapterText(HistoryChapter(id = "8712"), numberTemplate, missing))
        assertEquals(missing, chapterText(null, numberTemplate, missing))
    }

    @Test
    fun `the row reads the chapter, the percentage and the date on one line`() {
        assertEquals(
            "Chapter 45 · \u206693% read\u2069 · \u2066\u0662\u0662/\u0661\u0662/\u0662\u0660\u0662\u0666\u2069",
            historyMetaLine("Chapter 45", "93% read", "\u0662\u0662\u200f/\u0661\u0662\u200f/\u0662\u0660\u0662\u0666"),
        )
    }

    @Test
    fun `a record with no date says the chapter and the percentage only`() {
        assertEquals("Chapter 45 · \u206693% read\u2069", historyMetaLine("Chapter 45", "93% read", null))
    }

    @Test
    fun `a percentage keeps its digits before the word in a right to left row`() {
        // What the row showed before: a right-to-left line put the word first and mirrored the percentage
        assertEquals("read 93%", visual("93% read"))

        assertEquals("93% read", visual("93% read".asLeftToRightRun()).withoutIsolates())
    }

    @Test
    fun `a date format that marks its digits is put back in order`() {
        val marked = "\u0662\u0662\u200f/\u0661\u0662\u200f/\u0662\u0660\u0662\u0666"

        // The marks a right-to-left date format leaves between the digits reverse the date on their own,
        // even inside a left-to-right run
        assertEquals(
            "\u0662\u0660\u0662\u0666/\u0661\u0662/\u0662\u0662",
            visual(marked.asLeftToRightRun()).withoutIsolates(),
        )
        assertEquals(
            "\u0662\u0662/\u0661\u0662/\u0662\u0660\u0662\u0666",
            visual(marked.withoutBidiMarks().asLeftToRightRun()).withoutIsolates(),
        )
    }

    /** How a right-to-left line draws [text]: the runs the bidi algorithm reorders, in drawing order. */
    private fun visual(text: String): String {
        val bidi = Bidi(text, Bidi.DIRECTION_RIGHT_TO_LEFT)
        val levels = IntArray(text.length) { bidi.getLevelAt(it) }
        val chars = text.toCharArray()
        val highest = levels.max()
        val lowestOdd = levels.filter { it % 2 == 1 }.minOrNull() ?: return text
        for (level in highest downTo lowestOdd) {
            var start = 0
            while (start < chars.size) {
                if (levels[start] < level) {
                    start++
                    continue
                }
                var end = start
                while (end < chars.size && levels[end] >= level) end++
                chars.reverse(start, end)
                start = end
            }
        }
        return String(chars)
    }

    private fun String.withoutIsolates(): String = filterNot { it == '\u2066' || it == '\u2069' }
}
