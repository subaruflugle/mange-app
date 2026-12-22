package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.interactor.GetLibraryManga
import kotlin.time.Clock

/**
 * Keeps the account up to date the way a backup file would, without anyone tapping Sync: a change to the
 * library, the shelves or the history marks the account as out of date, and the copy goes up once the changes
 * have stopped for a while. The app also saves when it starts and when it goes to the background, so a phone
 * that is wiped in between has nothing left only on it.
 *
 * A burst of changes is one upload: [QUIET_MILLIS] of calm after the last change, and never longer than
 * [MAX_WAIT_MILLIS] while changes keep coming. Nothing here runs on the main thread, and a failed upload
 * leaves the account's last good copy alone.
 */
@Inject
@SingleIn(AppScope::class)
class AccountAutoBackup(
    private val api: CommunityApi,
    private val sync: CommunitySync,
    private val getLibraryManga: GetLibraryManga,
    private val getCategories: GetCategories,
    private val getHistory: GetHistory,
    private val preferenceStore: PreferenceStore,
) {

    private val changes = Channel<Unit>(Channel.CONFLATED)
    private var lastChangeAt = 0L

    /** Starts the watch and takes the first copy, restoring the account's copy first when this phone is new. */
    fun start(scope: CoroutineScope) {
        scope.launch { quietly { if (api.isSignedIn) sync.restoreIfEmpty() } }
        scope.launch { quietly { sync.upload() } }

        scope.launch {
            merge(
                getLibraryManga.subscribe().map { },
                getCategories.subscribe().map { },
                getHistory.subscribe("").map { },
                preferenceStore.changes(),
            ).collect { markChanged() }
        }

        scope.launch {
            for (signal in changes) {
                waitForQuiet()
                quietly { sync.upload() }
            }
        }
    }

    /** The app is leaving the foreground: save what is waiting now instead of leaving it only on the phone. */
    fun flush(scope: CoroutineScope) {
        scope.launch { quietly { sync.upload() } }
    }

    private fun markChanged() {
        lastChangeAt = Clock.System.now().toEpochMilliseconds()
        changes.trySend(Unit)
    }

    /** Waits until the changes have stopped, but never longer than [MAX_WAIT_MILLIS] in one go. */
    private suspend fun waitForQuiet() {
        val startedAt = Clock.System.now().toEpochMilliseconds()
        while (true) {
            val now = Clock.System.now().toEpochMilliseconds()
            val quiet = now - lastChangeAt
            if (quiet >= QUIET_MILLIS) return
            if (now - startedAt >= MAX_WAIT_MILLIS) return
            delay(minOf(QUIET_MILLIS - quiet, MAX_WAIT_MILLIS - (now - startedAt)))
        }
    }

    /** A failed upload is logged and shown on the Account screen; it never takes the app down. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    private companion object {
        /** A burst of changes makes one upload: this much calm after the last one. */
        const val QUIET_MILLIS = 30_000L

        /** Changes that never stop still get one upload per this much time. */
        const val MAX_WAIT_MILLIS = 5 * 60_000L
    }
}
