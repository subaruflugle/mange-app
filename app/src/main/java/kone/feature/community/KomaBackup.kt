package kone.feature.community

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import java.util.zip.ZipInputStream

/** A chapter as Koma's own chapter row names it, by the id its history entries point at. */
data class KomaChapter(
    val name: String? = null,
    val number: String? = null,
    val url: String? = null,
)

/**
 * Koma's backup zip, read into the sections this app cares about.
 *
 * Koma saves its data as a zip of JSON sections: `categories` (the shelves), `favourites` (the library) and
 * `history` (what was read, and how far). A history entry names the chapter it was left in only by the id of
 * Koma's own chapter row, so the `chapters` section - when the backup carries one - is what turns that id into
 * a chapter name, number and URL that can be matched against a real chapter here.
 */
class KomaBackup private constructor(
    val categories: List<JsonObject>,
    val favourites: List<JsonObject>,
    val history: List<JsonObject>,
    /** Koma's chapter rows, by the id a history entry points at. Empty when the backup carries none. */
    val chapters: Map<Long, KomaChapter>,
) {

    val isEmpty: Boolean
        get() = categories.isEmpty() && favourites.isEmpty() && history.isEmpty()

    companion object {
        private val json = Json {
            isLenient = true
            ignoreUnknownKeys = true
            allowSpecialFloatingPointValues = true
        }

        private val WANTED = setOf("categories", "favourites", "history", "chapters")

        /** The sections of [backup], or null when it is not a zip that can be read. */
        fun read(backup: ByteArray): KomaBackup? {
            val entries = runCatching {
                ZipInputStream(backup.inputStream()).use { zip ->
                    val found = HashMap<String, String>()
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name.replace('\\', '/').substringAfterLast('/').removeSuffix(".json")
                        if (name in WANTED) found[name] = zip.readBytes().toString(Charsets.UTF_8)
                        entry = zip.nextEntry
                    }
                    found
                }
            }.getOrNull() ?: return null

            return KomaBackup(
                categories = entries["categories"].orEmpty().objects(),
                favourites = entries["favourites"].orEmpty().objects(),
                history = entries["history"].orEmpty().objects(),
                chapters = entries["chapters"].orEmpty().objects().mapNotNull(::chapterOf).toMap(),
            )
        }

        /** One of Koma's chapter rows, by the id the history entries use. */
        private fun chapterOf(entry: JsonObject): Pair<Long, KomaChapter>? {
            val id = entry.long("chapter_id") ?: entry.long("id") ?: return null
            if (id <= 0) return null
            val chapter = KomaChapter(
                name = (entry.string("name") ?: entry.string("title"))?.takeIf { it.isNotBlank() },
                number = entry.string("number")?.takeIf { it.isNotBlank() },
                url = entry.string("url")?.takeIf { it.isNotBlank() },
            )
            // A row that names nothing is no better than no row at all
            if (chapter.name == null && chapter.number == null && chapter.url == null) return null
            return id to chapter
        }

        /** One section's entries, or nothing when it is not there. */
        private fun String.objects(): List<JsonObject> = runCatching {
            json.parseToJsonElement(this).jsonArray.mapNotNull { it as? JsonObject }
        }.getOrNull().orEmpty()

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
    }
}
