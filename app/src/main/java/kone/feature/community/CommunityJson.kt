package kone.feature.community

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/**
 * How the community models are read off the server's answers.
 *
 * The server can be a deploy ahead of the app, so an answer has to survive being read by a model that is older than
 * it: keys the app does not know are ignored, a null where the app has a default falls back to that default, and a
 * list is read entry by entry, so one record the app cannot make sense of costs that record rather than the screen.
 */
internal object CommunityJson {

    /** What the screens say when the server answers with something this build cannot read. */
    const val UNREADABLE = "Could not read the server's answer"

    val parser = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    /** Reads one answer, turning a shape the model cannot take into a failure the screens already show. */
    inline fun <reified T> decode(json: JsonObject): T =
        try {
            parser.decodeFromJsonElement<T>(json)
        } catch (e: SerializationException) {
            throw CommunityException(UNREADABLE)
        } catch (e: IllegalArgumentException) {
            throw CommunityException(UNREADABLE)
        }

    /** Reads a list one entry at a time, dropping only the entries this build cannot read. */
    inline fun <reified T> decodeEach(array: JsonArray?): List<T> =
        array.orEmpty().mapNotNull { element ->
            try {
                parser.decodeFromJsonElement<T>(element)
            } catch (e: SerializationException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }

    /** The array under [key], or null when the server sent nothing there. */
    fun array(json: JsonObject, key: String): JsonArray? = json[key] as? JsonArray

    /** The string under [key], or null when it is missing or null. */
    fun text(json: JsonObject, key: String): String? = (json[key] as? JsonPrimitive)?.contentOrNull

    /** The number under [key] as an Int, or null when it is missing or not a number this build can hold. */
    fun int(json: JsonObject, key: String): Int? = (json[key] as? JsonPrimitive)?.intOrNull
}
