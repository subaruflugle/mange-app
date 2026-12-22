package kone.feature.community

import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CommunityJsonTest {

    private fun json(text: String): JsonObject = CommunityJson.parser.parseToJsonElement(text) as JsonObject

    @Test
    fun `a picture version arrives as epoch milliseconds and is read as such`() {
        val text = """
            {"comments":[{"id":"w1.abc","author":"someone","avatar_v":1796525642443,
            "created_at":"2026-12-22T11:00:00.000Z","up":4,"down":1,"score":3,"depth":0}],"total":1}
        """.trimIndent()

        val comments = CommunityJson.decodeEach<Comment>(CommunityJson.array(json(text), "comments"))

        assertEquals(1, comments.size)
        assertEquals(1796525642443L, comments.single().avatarVersion)
        assertEquals("w1.abc", comments.single().id)
    }

    @Test
    fun `a comment from a server that sends no picture version still reads`() {
        val comment = CommunityJson.decode<Comment>(json("""{"id":"w1.abc","author":"someone"}"""))

        assertEquals(0L, comment.avatarVersion)
        assertEquals("", comment.body)
    }

    @Test
    fun `a comment this build cannot read is a failure the screen can show`() {
        assertThrows<CommunityException> {
            CommunityJson.decode<Comment>(json("""{"author":"no id at all"}"""))
        }
    }

    @Test
    fun `one unreadable entry does not cost the rest of the list`() {
        val text = """{"comments":[{"id":"a"},{"author":"missing its id"},{"id":"b"}],"total":3}"""

        val comments = CommunityJson.decodeEach<Comment>(CommunityJson.array(json(text), "comments"))

        assertEquals(listOf("a", "b"), comments.map { it.id })
    }

    @Test
    fun `a history record the server never learned a title for reads as an empty title`() {
        val text = """
            {"work_id":"w705b55f5501e7bd5","title":null,"source":"kone","percent":0,"page":3,
            "pages":40,"updated_at":1796525642443,"created_at":1796000000000,"server_updated_at":1796525642000}
        """.trimIndent()

        val record = CommunityJson.decode<HistoryRecord>(json(text))

        assertEquals("", record.title)
        assertEquals(0.0, record.percent!!)
        assertEquals(3, record.page)
        assertEquals(1796525642443L, record.updatedAt)
    }

    @Test
    fun `a history page without tombstones still reads`() {
        val page = json("""{"records":[],"next":null}""")

        val records = CommunityJson.decodeEach<HistoryRecord>(CommunityJson.array(page, "records"))
        val deleted = CommunityJson.decodeEach<DeletedHistory>(CommunityJson.array(page, "deleted"))

        assertNull(CommunityJson.text(page, "next"))
        assertEquals(emptyList<HistoryRecord>(), records)
        assertEquals(emptyList<DeletedHistory>(), deleted)
    }
}
