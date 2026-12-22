package kone.feature.community

import android.util.Base64
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * The user's account on the accounts server, and the ratings and comments that live under it.
 *
 * A work is known by an id made from its title, so the same manga shares its ratings and comments whichever
 * source it was opened from.
 */
@Inject
@SingleIn(AppScope::class)
class CommunityApi(
    private val networkHelper: NetworkHelper,
    preferenceStore: PreferenceStore,
) {

    private val parser = Json { ignoreUnknownKeys = true }

    private val tokenPref = preferenceStore.getString(Preference.privateKey("community_token"), "")
    private val usernamePref = preferenceStore.getString(Preference.privateKey("community_username"), "")

    val isSignedIn: Boolean
        get() = tokenPref.get().isNotEmpty()

    /** The signed-in username, or an empty string when signed out. */
    val username: Flow<String> = usernamePref.changes()

    suspend fun signIn(username: String, password: String) = authenticate("login", username, password)

    suspend fun register(username: String, password: String) = authenticate("register", username, password)

    fun signOut() {
        tokenPref.delete()
        usernamePref.delete()
    }

    private suspend fun authenticate(path: String, username: String, password: String) {
        val response = call(
            method = "POST",
            path = "/api/$path",
            body = buildJsonObject {
                put("username", username.trim())
                put("password", password)
            },
            authenticated = false,
        )
        tokenPref.set(response.getValue("token").jsonPrimitive.content)
        usernamePref.set(response.getValue("user").jsonObject.getValue("username").jsonPrimitive.content)
    }

    fun workIdOf(title: String): String {
        val normalized = title.lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
            .ifEmpty { title.trim() }
        val digest = MessageDigest.getInstance("SHA-1").digest(normalized.toByteArray())
        return "w" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    /** Tells the server what the work is called so it can be listed. */
    suspend fun announce(workId: String, title: String, cover: String?, key: String) {
        call(
            method = "POST",
            path = "/api/works/resolve",
            body = buildJsonObject {
                put("id", workId)
                put("title", title)
                put("cover", cover)
                put("source", SOURCE_NAME)
                put("key", key.take(MAX_KEY_LENGTH))
            },
        )
    }

    suspend fun rating(workId: String): Rating = decode(call("GET", "/api/works/$workId/rating"))

    /** The server counts half stars, from 1 to 10. */
    suspend fun setRating(workId: String, stars: Int): Rating =
        decode(call("PUT", "/api/works/$workId/rating", buildJsonObject { put("value", stars * 2) }))

    suspend fun clearRating(workId: String): Rating = decode(call("DELETE", "/api/works/$workId/rating"))

    suspend fun comments(workId: String, limit: Int, offset: Int): CommentPage =
        decode(call("GET", "/api/works/$workId/comments?sort=new&limit=$limit&offset=$offset"))

    suspend fun postComment(workId: String, body: String): Comment =
        decode(
            call(
                "POST",
                "/api/works/$workId/comments",
                buildJsonObject {
                    put("body", body)
                    put("is_spoiler", false)
                    put("lang", Locale.getDefault().language)
                },
            ),
        )

    suspend fun voteComment(commentId: String, value: Int): Comment =
        decode(call("PUT", "/api/comments/$commentId/vote", buildJsonObject { put("value", value) }))

    suspend fun deleteComment(commentId: String) {
        call("DELETE", "/api/comments/$commentId")
    }

    /**
     * What the Koma app saved to this account, newest first. Only read from: Koma keeps its own copy and a
     * different backup format, so nothing is written back.
     */
    suspend fun komaHistory(): List<KomaHistoryItem> {
        val saved = call("GET", "/api/progress", forKoma = true)["data"]?.jsonPrimitive?.contentOrNull
        if (saved.isNullOrEmpty()) return emptyList()

        return withContext(Dispatchers.IO) {
            ZipInputStream(ByteArrayInputStream(Base64.decode(saved, Base64.NO_WRAP))).use { zip ->
                generateSequence { zip.nextEntry }
                    .firstOrNull { it.name == KOMA_HISTORY_ENTRY }
                    ?.let { parser.decodeFromString<List<KomaHistoryItem>>(zip.readBytes().decodeToString()) }
                    .orEmpty()
                    .sortedByDescending { it.updatedAt }
            }
        }
    }

    /** Subscription state of the signed-in account in kone. */
    suspend fun account(): Account = decode(call("GET", "/api/me").getValue("user").jsonObject)

    /** Admin only: users of one of the two apps whose name starts with [query]. */
    suspend fun adminUsers(query: String, app: AdminApp): List<Account> {
        val path = "/api/admin/users?q=${java.net.URLEncoder.encode(query, "UTF-8")}&app=${app.id}"
        return decode<AdminUsers>(call("GET", path)).users
    }

    /** Admin only: gives [username] a [plan] in [app]. */
    suspend fun grant(username: String, plan: Plan, app: AdminApp): Account {
        val body = buildJsonObject {
            put("username", username)
            put("plan", plan.id)
            put("app", app.id)
        }
        return decode<GrantResult>(call("POST", "/api/admin/pro", body)).user
    }

    /** The backup kone last saved to this account, or null when there is none. */
    suspend fun savedBackup(): ByteArray? {
        val saved = call("GET", "/api/progress")["data"]?.jsonPrimitive?.contentOrNull
        if (saved.isNullOrEmpty()) return null
        return withContext(Dispatchers.Default) { Base64.decode(saved, Base64.NO_WRAP) }
    }

    suspend fun saveBackup(backup: ByteArray) {
        val encoded = withContext(Dispatchers.Default) { Base64.encodeToString(backup, Base64.NO_WRAP) }
        call("PUT", "/api/progress", buildJsonObject { put("data", encoded) })
    }

    private inline fun <reified T> decode(json: JsonObject): T = parser.decodeFromJsonElement(json)

    private suspend fun call(
        method: String,
        path: String,
        body: JsonObject? = null,
        authenticated: Boolean = true,
        forKoma: Boolean = false,
    ): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(SERVER_URL + path)
            .header("X-Koma", "1")
            .apply { if (!forKoma) header("X-App", "kone") }
            .apply {
                if (authenticated) header("Authorization", "Bearer ${tokenPref.get()}")
                val requestBody = (body?.toString() ?: "{}").toRequestBody(JSON_MEDIA_TYPE)
                method(method, requestBody.takeUnless { method == "GET" })
            }
            .build()

        networkHelper.client.newCall(request).await().use { response ->
            val text = response.body.string()
            val json = runCatching { parser.parseToJsonElement(text).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
            if (response.code == 401 && authenticated) {
                signOut()
                throw CommunityException(json["error"]?.jsonPrimitive?.contentOrNull, isUnauthorized = true)
            }
            if (!response.isSuccessful) {
                throw CommunityException(json["error"]?.jsonPrimitive?.contentOrNull ?: "HTTP ${response.code}")
            }
            json
        }
    }

    private companion object {
        const val SERVER_URL = "https://mango-accounts.adhm60160.workers.dev"
        const val SOURCE_NAME = "kone"
        const val KOMA_HISTORY_ENTRY = "history"
        const val MAX_KEY_LENGTH = 512
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

class CommunityException(message: String?, val isUnauthorized: Boolean = false) : IOException(message)

@Serializable
data class Rating(
    val count: Int = 0,
    val average: Double = 0.0,
    /** This user's own rating in stars, or null. */
    val mine: Double? = null,
)

@Serializable
data class CommentPage(
    val comments: List<Comment> = emptyList(),
    val total: Int = 0,
)

@Serializable
data class Comment(
    val id: String,
    val author: String = "",
    val body: String = "",
    @SerialName("created_at") val createdAt: String = "",
    val score: Double = 0.0,
    @SerialName("my_vote") val myVote: Int = 0,
    @SerialName("is_mine") val isMine: Boolean = false,
    val deleted: Boolean = false,
    /** "monthly", "yearly" or "admin" for subscribers, otherwise null. */
    val badge: String? = null,
)

@Serializable
data class Account(
    val username: String = "",
    val isAdmin: Boolean = false,
    val pro: Boolean = false,
    val proPlan: String? = null,
    val proUntil: Long? = null,
)

@Serializable
private data class AdminUsers(val users: List<Account> = emptyList())

@Serializable
private data class GrantResult(val user: Account)

enum class AdminApp(val id: String) {
    Koma("koma"),
    Kone("kone"),
}

enum class Plan(val id: String) {
    Monthly("monthly"),
    Yearly("yearly"),
    None("none"),
}

@Serializable
data class KomaHistoryItem(
    @SerialName("updated_at") val updatedAt: Long = 0,
    val manga: KomaManga,
)

@Serializable
data class KomaManga(
    val title: String,
)
