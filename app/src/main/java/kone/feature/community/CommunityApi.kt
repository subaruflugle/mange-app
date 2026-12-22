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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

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

    private val parser = CommunityJson.parser

    private val tokenPref = preferenceStore.getString(Preference.privateKey("community_token"), "")
    private val usernamePref = preferenceStore.getString(Preference.privateKey("community_username"), "")

    // The plan the account last reported, kept so the daily download limit holds while the server is unreachable.
    private val planPref = preferenceStore.getString(Preference.privateKey("community_plan"), "")
    private val planUntilPref = preferenceStore.getLong(Preference.privateKey("community_plan_until"), 0L)
    private val adminPref = preferenceStore.getBoolean(Preference.privateKey("community_admin"), false)

    /** The signed-in account's plan: "monthly", "yearly", or empty when it has none. */
    val cachedPlan: String
        get() = planPref.get()

    /** When the signed-in account's plan runs out, in epoch milliseconds; 0 when it has none. */
    val cachedPlanUntil: Long
        get() = planUntilPref.get()

    val cachedAdmin: Boolean
        get() = adminPref.get()

    val isSignedIn: Boolean
        get() = tokenPref.get().isNotEmpty()

    /** The signed-in username, or an empty string when signed out. */
    val username: Flow<String> = usernamePref.changes()

    suspend fun signIn(username: String, password: String) = authenticate("login", username, password)

    suspend fun register(username: String, password: String) = authenticate("register", username, password)

    fun signOut() {
        tokenPref.delete()
        usernamePref.delete()
        planPref.delete()
        planUntilPref.delete()
        adminPref.delete()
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

    /**
     * One page of a work's comments, in [sort] order. The server pages the comments that start a thread and sends
     * the replies of those with them, so [offset] counts the comments that start a thread.
     */
    suspend fun comments(workId: String, sort: CommentSort, limit: Int, offset: Int): CommentPage {
        val json = call("GET", "/api/works/$workId/comments?sort=${sort.id}&limit=$limit&offset=$offset")
        val comments = CommunityJson.decodeEach<Comment>(CommunityJson.array(json, "comments"))
        return CommentPage(comments, CommunityJson.int(json, "total") ?: comments.size)
    }

    /** Posts a comment, or a reply when [parentId] is given. */
    suspend fun postComment(workId: String, body: String, parentId: String? = null): Comment =
        decode(
            call(
                "POST",
                "/api/works/$workId/comments",
                buildJsonObject {
                    put("body", body)
                    parentId?.let { put("parent_id", it) }
                    put("is_spoiler", false)
                    put("lang", Locale.getDefault().language)
                },
            ),
        )

    /** The commenter's picture, when their account has one. */
    fun avatarUrl(username: String?, version: Long): String? =
        if (username.isNullOrBlank() || version <= 0) {
            null
        } else {
            "$SERVER_URL/api/img/avatar/$username?v=$version"
        }

    /** The account's banner, when it has one. The server keeps one picture per account and kind. */
    fun coverUrl(username: String?, version: Long): String? =
        if (username.isNullOrBlank() || version <= 0) {
            null
        } else {
            "$SERVER_URL/api/img/cover/$username?v=$version"
        }

    suspend fun voteComment(commentId: String, value: Int): Comment =
        decode(call("PUT", "/api/comments/$commentId/vote", buildJsonObject { put("value", value) }))

    suspend fun deleteComment(commentId: String) {
        call("DELETE", "/api/comments/$commentId")
    }

    /** One page of the account's history, newest first, or only what changed since [since]. */
    suspend fun history(limit: Int = HISTORY_PAGE_MAX, cursor: String? = null, since: Long? = null): HistoryPage {
        val query = buildString {
            append("/api/history?limit=").append(limit)
            cursor?.let { append("&cursor=").append(java.net.URLEncoder.encode(it, "UTF-8")) }
            since?.let { append("&since=").append(it) }
        }
        val json = call("GET", query)
        return HistoryPage(
            records = CommunityJson.decodeEach<HistoryRecord>(CommunityJson.array(json, "records")),
            next = CommunityJson.text(json, "next"),
            deleted = CommunityJson.decodeEach<DeletedHistory>(CommunityJson.array(json, "deleted")),
        )
    }

    /** Every history record on the account, newest first. */
    suspend fun allHistory(): List<HistoryRecord> {
        val records = LinkedHashMap<String, HistoryRecord>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = history(cursor = cursor)
            page.records.forEach { records[it.workId ?: it.title] = it }
            cursor = page.next
        } while (cursor != null && ++pages < MAX_HISTORY_PAGES)
        return records.values.toList()
    }

    /**
     * Saves reading positions to the account in one call. The server keeps the newest record per work and
     * answers with what it now holds.
     */
    suspend fun pushHistory(records: List<JsonObject>): HistoryPush {
        val body = buildJsonObject { put("records", JsonArray(records)) }
        val json = call("POST", "/api/history", body)
        return HistoryPush(
            saved = CommunityJson.int(json, "saved") ?: 0,
            stale = CommunityJson.int(json, "stale") ?: 0,
            records = CommunityJson.decodeEach<HistoryRecord>(CommunityJson.array(json, "records")),
        )
    }

    /** Subscription state of the signed-in account in kone. */
    suspend fun account(): Account = decode<Account>(call("GET", "/api/me").getValue("user").jsonObject).also {
        adminPref.set(it.isAdmin)
        planPref.set(it.proPlan.orEmpty())
        planUntilPref.set(it.proUntil ?: 0L)
    }

    /** The signed-in account's own profile: how many accounts it follows and how many follow it. */
    suspend fun myProfile(): Profile = decode(
        call("GET", "/api/users/${usernamePref.get().lowercase(Locale.ROOT)}").getValue("profile").jsonObject,
    )

    /**
     * The assistant's answer to [messages], pairs of (fromUser, text), oldest first. It can think for a while,
     * so it gets a longer read timeout than the rest of the calls.
     */
    suspend fun askAssistant(messages: List<Pair<Boolean, String>>): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put(
                "messages",
                JsonArray(
                    messages.map { (fromUser, text) ->
                        buildJsonObject {
                            put("role", if (fromUser) "user" else "model")
                            put("text", text)
                        }
                    },
                ),
            )
        }
        val request = Request.Builder()
            .url(SERVER_URL + "/api/ai")
            .header("X-Koma", "1")
            .header("X-App", "kone")
            .header("Authorization", "Bearer ${tokenPref.get()}")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        slowClient.newCall(request).await().use { response ->
            val text = response.body.string()
            val json = runCatching { parser.parseToJsonElement(text).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
            if (response.code == 401) {
                signOut()
                throw CommunityException(json["error"]?.jsonPrimitive?.contentOrNull, isUnauthorized = true)
            }
            if (!response.isSuccessful) {
                throw CommunityException(json["error"]?.jsonPrimitive?.contentOrNull ?: "HTTP ${response.code}")
            }
            json["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
    }

    /** Changes the account's display name and bio, and answers with the profile as it now stands. */
    suspend fun editProfile(display: String?, bio: String?): Profile = decode(
        call(
            "POST",
            "/api/profile",
            buildJsonObject {
                put("display", display.orEmpty())
                put("bio", bio.orEmpty())
            },
        ).getValue("profile").jsonObject,
    )

    /**
     * Sends a picture for the account: "avatar" for the profile picture, "cover" for the banner. The server keeps
     * JPEGs only, and only lets a paid plan set one.
     */
    suspend fun uploadImage(kind: String, jpeg: ByteArray): Profile {
        val request = Request.Builder()
            .url("$SERVER_URL/api/profile/image/$kind")
            .header("Authorization", "Bearer ${tokenPref.get()}")
            .put(jpeg.toRequestBody(IMAGE_MEDIA_TYPE))
            .build()
        return imageAnswer(request)
    }

    /** Takes the account's picture of [kind] away. */
    suspend fun deleteImage(kind: String): Profile {
        val request = Request.Builder()
            .url("$SERVER_URL/api/profile/image/$kind")
            .header("Authorization", "Bearer ${tokenPref.get()}")
            .delete()
            .build()
        return imageAnswer(request)
    }

    private suspend fun imageAnswer(request: Request): Profile = withContext(Dispatchers.IO) {
        client.newCall(request).await().use { response ->
            val text = response.body.string()
            val json = runCatching { parser.parseToJsonElement(text).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
            if (!response.isSuccessful) {
                throw CommunityException(json["error"]?.jsonPrimitive?.contentOrNull ?: "HTTP ${response.code}")
            }
            decode(json.getValue("profile").jsonObject)
        }
    }

    /** Takes [count] chapters from the day's download allowance; the answer says how many fit. */
    suspend fun takeQuota(count: Int): Quota =
        decode(call("POST", "/api/quota", buildJsonObject { put("use", count) }))

    /** Admin only: users of one of the two apps whose name starts with [query]. */
    suspend fun adminUsers(query: String, app: AdminApp): List<Account> {
        val path = "/api/admin/users?q=${java.net.URLEncoder.encode(query, "UTF-8")}&app=${app.id}"
        return CommunityJson.decodeEach<Account>(CommunityJson.array(call("GET", path), "users"))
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

    /** Admin only: deletes an account and everything it owns. */
    suspend fun deleteAccount(username: String) {
        call("POST", "/api/admin/delete", buildJsonObject { put("username", username) })
    }

    /** Whether the apps are stopped for maintenance, and what they say. The server answers this without a session. */
    suspend fun status(): Maintenance = decode(call("GET", "/api/status", authenticated = false))

    /** Admin only: turns maintenance mode on or off, with the message the apps show. */
    suspend fun setMaintenance(on: Boolean, message: String): Maintenance =
        decode(
            call(
                "POST",
                "/api/admin/maintenance",
                buildJsonObject {
                    put("on", on)
                    put("message", message)
                },
            ),
        )

    /** The .tachibk backup kone last saved to this account, or null when there is none. */
    suspend fun savedBackup(): ByteArray? = savedBlob(BACKUP_PATH)

    /** The backup Koma saved at the old progress slot, or null when there is none. */
    suspend fun savedProgress(): ByteArray? = savedBlob(PROGRESS_PATH)

    private suspend fun savedBlob(path: String): ByteArray? {
        val saved = call("GET", path, client = backupClient)["data"]?.jsonPrimitive?.contentOrNull
        if (saved.isNullOrEmpty()) return null
        return withContext(Dispatchers.Default) { Base64.decode(saved, Base64.NO_WRAP) }
    }

    suspend fun saveBackup(backup: ByteArray) {
        val encoded = withContext(Dispatchers.Default) { Base64.encodeToString(backup, Base64.NO_WRAP) }
        call("PUT", BACKUP_PATH, buildJsonObject { put("data", encoded) }, client = backupClient)
    }

    /**
     * The backup goes up as one request, base64 and a third bigger than the file, so on a slow connection it
     * needs longer than the client's two-minute call timeout or the copy never reaches the account.
     */
    private val backupClient by lazy {
        networkHelper.client.newBuilder()
            .writeTimeout(BACKUP_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .readTimeout(BACKUP_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .callTimeout(BACKUP_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .build()
    }

    /** The assistant answers in one long call, so it cannot share the client's short read timeout. */
    private val slowClient by lazy {
        networkHelper.client.newBuilder()
            .readTimeout(ASSISTANT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(ASSISTANT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    private inline fun <reified T> decode(json: JsonObject): T = CommunityJson.decode(json)

    private suspend fun call(
        method: String,
        path: String,
        body: JsonObject? = null,
        authenticated: Boolean = true,
        client: OkHttpClient = networkHelper.client,
    ): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(SERVER_URL + path)
            .header("X-Koma", "1")
            .header("X-App", "kone")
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
        const val BACKUP_PATH = "/api/backup/tachibk"
        const val PROGRESS_PATH = "/api/progress"
        const val BACKUP_TIMEOUT_MINUTES = 5L
        const val HISTORY_PAGE_MAX = 100
        const val MAX_HISTORY_PAGES = 20
        const val MAX_KEY_LENGTH = 512
        const val ASSISTANT_TIMEOUT_SECONDS = 120L
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val IMAGE_MEDIA_TYPE = "image/jpeg".toMediaType()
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
    /** The account's username when the server knows it, which is what the picture hangs off. */
    val username: String? = null,
    /** Bumped whenever the account changes its picture; 0 means it has none. */
    @SerialName("avatar_v") val avatarVersion: Long = 0,
    val body: String = "",
    @SerialName("created_at") val createdAt: String = "",
    val score: Double = 0.0,
    val up: Int = 0,
    val down: Int = 0,
    @SerialName("my_vote") val myVote: Int = 0,
    @SerialName("is_mine") val isMine: Boolean = false,
    /** The comment this one answers, when it is a reply. */
    @SerialName("parent_id") val parentId: String? = null,
    /** How deep in a thread this reply sits; 0 for a comment that starts one. */
    val depth: Int = 0,
    @SerialName("is_spoiler") val isSpoiler: Boolean = false,
    @SerialName("is_supporter") val isSupporter: Boolean = false,
    val deleted: Boolean = false,
    /** "monthly", "yearly" or "admin" for subscribers, otherwise null. */
    val badge: String? = null,
)

/** The order a work's comments are listed in. */
enum class CommentSort(val id: String) {
    Top("top"),
    New("new"),
}

@Serializable
data class Account(
    val username: String = "",
    val isAdmin: Boolean = false,
    val pro: Boolean = false,
    val proPlan: String? = null,
    val proUntil: Long? = null,
)

/** A profile: who the account is, what it follows, and the versions of its two pictures. */
@Serializable
data class Profile(
    val username: String = "",
    val display: String? = null,
    val bio: String? = null,
    val followers: Int = 0,
    val following: Int = 0,
    @SerialName("avatarV") val avatarVersion: Long = 0,
    @SerialName("coverV") val coverVersion: Long = 0,
)

/** The server's maintenance state: whether the apps are stopped, and the message they show while they are. */
@Serializable
data class Maintenance(
    val maintenance: Boolean = false,
    val message: String? = null,
)

@Serializable
private data class GrantResult(val user: Account)

/** The day's download allowance: how many chapters a plan allows, and how many of them were just granted. */
@Serializable
data class Quota(
    /** Null for the admin, who has no limit. */
    val limit: Int? = null,
    val used: Int = 0,
    val granted: Int = 0,
)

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
data class HistoryPage(
    val records: List<HistoryRecord> = emptyList(),
    val next: String? = null,
    val deleted: List<DeletedHistory> = emptyList(),
)

@Serializable
data class DeletedHistory(
    @SerialName("work_id") val workId: String = "",
    @SerialName("deleted_at") val deletedAt: Long = 0,
)

@Serializable
data class HistoryPush(
    val saved: Int = 0,
    val stale: Int = 0,
    val records: List<HistoryRecord> = emptyList(),
)

/** One work's reading position on the account. Every field but the title can be missing. */
@Serializable
data class HistoryRecord(
    @SerialName("work_id") val workId: String? = null,
    val title: String = "",
    val source: String? = null,
    @SerialName("source_id") val sourceId: String? = null,
    val chapter: HistoryChapter? = null,
    val page: Int? = null,
    val pages: Int? = null,
    val percent: Double? = null,
    val read: Boolean? = null,
    @SerialName("updated_at") val updatedAt: Long? = null,
    @SerialName("server_updated_at") val serverUpdatedAt: Long? = null,
    @SerialName("created_at") val createdAt: Long? = null,
)

@Serializable
data class HistoryChapter(
    val id: String? = null,
    val name: String? = null,
    val number: String? = null,
    val url: String? = null,
)
