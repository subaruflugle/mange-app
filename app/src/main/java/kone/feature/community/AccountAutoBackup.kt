package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.interactor.GetLibraryManga
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps this phone and the account in step without anyone tapping anything. Every [INTERVAL_MILLIS] it takes in
 * what the account changed and, when the library, the shelves, the history or the settings changed here, saves
 * this phone's copy. The first pass after the app starts or an account signs in is the full one: it brings the
 * account's copy onto a phone that has none and pulls all of the account's history.
 *
 * The app also saves when it goes to the background, so a phone that is wiped in between has nothing left only
 * on it. Nothing here runs on the main thread, and a failed pass leaves the account's last good copy alone and
 * is tried again on the next one.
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

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val changed = AtomicBoolean(false)
    private val passes = Mutex()

    @Volatile
    private var fullPassPending = true

    fun start(scope: CoroutineScope) {
        scope.launch {
            merge(
                getLibraryManga.subscribe().map { },
                getCategories.subscribe().map { },
                getHistory.subscribe("").map { },
                preferenceStore.changes(),
            ).collect { changed.set(true) }
        }

        scope.launch {
            while (true) {
                quietly { pass() }
                withTimeoutOrNull(INTERVAL_MILLIS) { wake.receive() }
            }
        }
    }

    /** An account has just signed in: its first pass is the full one, and it runs now. */
    fun signedIn() {
        fullPassPending = true
        wake.trySend(Unit)
    }

    /** The app is leaving the foreground: save what is waiting now instead of leaving it only on the phone. */
    fun flush(scope: CoroutineScope) {
        scope.launch { quietly { passes.withLock { saveIfChanged() } } }
    }

    private suspend fun pass() = passes.withLock {
        if (!api.isSignedIn) {
            fullPassPending = true
            return@withLock
        }
        if (fullPassPending) {
            sync.sync()
            fullPassPending = false
            changed.set(false)
            return@withLock
        }
        sync.pullChanges()
        saveIfChanged()
    }

    /** A save that fails stays marked as waiting, so the next pass tries it again. */
    private suspend fun saveIfChanged() {
        if (!changed.getAndSet(false)) return
        try {
            sync.upload()
        } catch (e: Exception) {
            changed.set(true)
            throw e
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
        const val INTERVAL_MILLIS = 10_000L
    }
}
