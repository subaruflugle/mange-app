package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import kotlin.time.Clock

/**
 * Sends the reading positions taken on this device to the account, so the other app can pick them up.
 *
 * Nothing here is allowed to slow the reader down: a position is kept in memory and a background flush
 * pushes what is waiting in batches. When the account is unreachable the positions stay put and the next
 * flush tries again; when the app is closed before they go out, the next reading of that chapter sends the
 * position again anyway.
 */
@Inject
@SingleIn(AppScope::class)
class HistoryPusher(
    private val api: CommunityApi,
    private val getManga: GetManga,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val pending = LinkedHashMap<String, JsonObject>()
    private var flushing = false

    /** Remembers where [chapter] of the work was left, and sends it when the account can be reached. */
    suspend fun pushProgress(mangaId: Long, chapter: Chapter, page: Int, pages: Int, read: Boolean) {
        if (!api.isSignedIn) return
        val manga = try {
            getManga.await(mangaId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A position that can't be read here is dropped: the reader must not fail because of the account
            logcat(LogPriority.ERROR, e)
            return
        } ?: return

        val workId = api.workIdOf(manga.title)
        val record = buildJsonObject {
            put("work_id", workId)
            put("title", manga.title)
            put("source", SOURCE_NAME)
            put(
                "chapter",
                buildJsonObject {
                    put("id", chapter.id.toString())
                    put("name", chapter.name)
                    chapter.number?.let { put("number", it) }
                    put("url", chapter.url)
                },
            )
            put("page", page)
            if (pages > 0) put("pages", pages)
            put("read", read)
            put("updated_at", Clock.System.now().toEpochMilliseconds())
        }

        mutex.withLock {
            // A newer position for the same work replaces the one still waiting
            pending.remove(workId)
            pending[workId] = record
            while (pending.size > MAX_PENDING) pending.remove(pending.keys.first())
        }
        scope.launch { flush() }
    }

    private suspend fun flush() {
        mutex.withLock {
            if (flushing || !api.isSignedIn) return
            flushing = true
        }
        try {
            var attempt = 0
            while (true) {
                val batch = mutex.withLock {
                    pending.entries.take(BULK_MAX).associate { it.key to it.value }
                }
                if (batch.isEmpty()) return

                val pushed = runCatching { api.pushHistory(batch.values.toList()) }
                    .onFailure { logcat(LogPriority.ERROR, it) }
                    .getOrNull()
                if (pushed == null) {
                    if (++attempt > MAX_ATTEMPTS) return
                    delay(RETRY_DELAY_MILLIS * attempt)
                    continue
                }

                mutex.withLock {
                    batch.forEach { (workId, record) ->
                        // Only drop what is still the position that went out
                        if (pending[workId] === record) pending.remove(workId)
                    }
                }
                attempt = 0
            }
        } finally {
            mutex.withLock { flushing = false }
        }
    }

    private companion object {
        const val SOURCE_NAME = "kone"

        /** The server takes 200 records in one call. */
        const val BULK_MAX = 200

        /** Positions waiting to go out; the oldest are dropped past this, the reader re-sends them anyway. */
        const val MAX_PENDING = 500

        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MILLIS = 2_000L
    }
}
