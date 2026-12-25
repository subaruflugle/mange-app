package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.interactor.GetLibraryManga
import kotlin.time.Clock

/**
 * Keeps the account and this phone in step without anyone tapping anything.
 *
 * The reading position is the part that moves on its own: the reader sends each position to the account as it
 * is taken, which is how Koma does it and what the other app reads back. The full copy - the library, the
 * shelves, the history, kone's own settings and every source's settings - goes up once the changes here have
 * stopped for a while, when the app starts, when an extension is installed or removed, and when it leaves the
 * foreground, the way it did before.
 *
 * Nothing runs on a timer. A full pass every few seconds imported the account's history again and again, which
 * is what put the same work on the History screen twice and made the app hang while it ran. The account's own
 * history is read back once per install, and when an account signs in; after that this phone is the one writing.
 */
@Inject
@SingleIn(AppScope::class)
class AccountAutoBackup(
    private val api: CommunityApi,
    private val sync: CommunitySync,
    private val duplicates: HistoryDuplicates,
    private val komaImportCleanup: KomaImportCleanup,
    private val getLibraryManga: GetLibraryManga,
    private val getCategories: GetCategories,
    private val getHistory: GetHistory,
    private val extensionManager: ExtensionManager,
    private val preferenceStore: PreferenceStore,
) {

    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val passes = Mutex()
    private var lastChangeAt = 0L

    /** Whether this install has already taken in what the account holds. */
    private val firstPassDone = preferenceStore.getBoolean(Preference.privateKey(FIRST_PASS_KEY), false)

    fun start(scope: CoroutineScope) {
        scope.launch { quietly { firstPass() } }
        scope.launch { for (signal in wake) quietly { firstPass() } }
        scope.launch { quietly { sync.upload() } }

        scope.launch {
            merge(
                getLibraryManga.subscribe().map { },
                getCategories.subscribe().map { },
                getHistory.subscribe("").map { },
                // an extension installed or removed changes what this phone holds, and nothing else notices
                extensionManager.loadedExtensionsFlow.map { },
                extensionManager.notLoadedExtensionsFlow.map { },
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

    /** An account has just signed in: its copy and its history are read once, and this phone starts saving. */
    fun signedIn() {
        firstPassDone.set(false)
        wake.trySend(Unit)
    }

    /** The app is leaving the foreground: save what is waiting now instead of leaving it only on the phone. */
    fun flush(scope: CoroutineScope) {
        scope.launch { quietly { sync.upload() } }
    }

    /**
     * The one pass that reads the account: a phone with no library takes the account's copy, and the account's
     * history becomes history here. Both are safe to run again - each leaves what the phone already holds alone -
     * but they are only worth running when there is something to take in.
     */
    private suspend fun firstPass() = passes.withLock {
        if (!api.isSignedIn) return@withLock

        // What kone once brought over from Koma comes out before anything is read back from the account. It has
        // its own flag, so a pass that could not reach the account is tried again on the next start.
        quietly { komaImportCleanup.run() }

        if (!firstPassDone.get()) {
            quietly { sync.restoreIfEmpty() }
            quietly { sync.firstSync() }
            firstPassDone.set(true)
        }

        // The rows the old timer duplicated are cleaned up once, on the first start after this version
        duplicates.cleanOnce()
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

    /** A failed pass is logged and shown on the Account screen; it never takes the app down. */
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

        /** Set once this install has taken in what the account holds. */
        const val FIRST_PASS_KEY = "community_account_first_pass_done"
    }
}
