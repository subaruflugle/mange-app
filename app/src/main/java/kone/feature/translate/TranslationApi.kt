package kone.feature.translate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * The page's lines, sent to kone's own server, which holds the translation key and decides who may translate.
 *
 * Nothing here talks to a translation service directly: the account's token is the only credential the app has,
 * and the server answers for the plan.
 */
@Inject
@SingleIn(AppScope::class)
class TranslationApi(
    private val networkHelper: NetworkHelper,
    preferenceStore: PreferenceStore,
) {

    private val tokenPref = preferenceStore.getString(Preference.privateKey("community_token"), "")
    private val parser = Json { ignoreUnknownKeys = true }

    suspend fun translate(chapterId: Long, language: String, script: PageScript, blocks: List<PageBlock>): Outcome {
        if (blocks.isEmpty()) return Outcome.Done(emptyMap())
        return withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("lang", language)
                put("source", script.language)
                put("chapter", chapterId.toString())
                putJsonArray("blocks") {
                    blocks.forEach { block ->
                        addJsonObject {
                            // The numbers on the wire start at one: a server that reads a zero as "no number" gave
                            // the first block the second one's number, and its words landed in the wrong bubble.
                            put("id", block.id + WIRE_OFFSET)
                            put("text", block.text)
                        }
                    }
                }
            }
            val request = Request.Builder()
                .url(SERVER_URL + "/api/translate")
                .header("X-Koma", "1")
                .header("X-App", "kone")
                .header("Authorization", "Bearer " + tokenPref.get())
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            networkHelper.client.newCall(request).await().use { response ->
                val text = response.body.string()
                when (response.code) {
                    401 -> Outcome.SignIn
                    403 -> Outcome.SubscribersOnly
                    429 -> Outcome.OutOfPages
                    else -> {
                        if (!response.isSuccessful) return@use Outcome.Unavailable
                        val root = runCatching { parser.parseToJsonElement(text).jsonObject }.getOrNull()
                        val provider = root?.get("provider")?.jsonPrimitive?.contentOrNull.orEmpty()
                        Outcome.Done(readLines(text), provider)
                    }
                }
            }
        }
    }

    private fun readLines(text: String): Map<Int, String> {
        val root = runCatching { parser.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyMap()
        val list = root["translations"] as? JsonArray ?: return emptyMap()
        return list.mapNotNull { element ->
            val item = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            val id = item["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val line = item["t"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (line.isEmpty()) null else (id - WIRE_OFFSET) to line
        }.toMap()
    }

    sealed interface Outcome {
        data class Done(val lines: Map<Int, String>, val provider: String = "") : Outcome
        data object SubscribersOnly : Outcome
        data object OutOfPages : Outcome
        data object SignIn : Outcome
        data object Unavailable : Outcome
    }

    private companion object {
        /** kone's own server, the same one that keeps the reading positions. */
        const val SERVER_URL = "https://kone-progress.adhm60160.workers.dev"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val WIRE_OFFSET = 1
    }
}
