package kone.feature.community

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import kotlin.time.Clock

/**
 * What the account answered the last time the phone asked it to keep a copy, kept where the Account screen can
 * show it: without this, a sync that saved nothing looks exactly like one that did.
 *
 * The keys are private, so this record never travels inside the backup it describes.
 */
@Inject
@SingleIn(AppScope::class)
class AccountBackupState(
    private val preferenceStore: PreferenceStore,
) {

    private val savedAt = preferenceStore.getLong(Preference.privateKey(SAVED_AT_KEY), 0L)
    private val savedBytes = preferenceStore.getLong(Preference.privateKey(SAVED_BYTES_KEY), 0L)
    private val result = preferenceStore.getString(Preference.privateKey(RESULT_KEY), "")

    /** The last copy the account took, and what the last attempt answered. */
    val last: Last
        get() = Last(savedAt = savedAt.get(), bytes = savedBytes.get(), result = result.get())

    fun recordSaved(bytes: Int) {
        savedAt.set(Clock.System.now().toEpochMilliseconds())
        savedBytes.set(bytes.toLong())
        result.set(SAVED)
    }

    /** A failure says why it failed; it does not erase when the last good copy was saved. */
    fun recordFailure(message: String) {
        result.set(message.ifBlank { FAILED })
    }

    data class Last(
        val savedAt: Long,
        val bytes: Long,
        val result: String,
    ) {
        /** Whether the account has ever taken a copy from this phone. */
        val hasSaved: Boolean get() = savedAt > 0

        /** Whether the last attempt is the one that saved. */
        val lastSucceeded: Boolean get() = result == SAVED
    }

    private companion object {
        const val SAVED_AT_KEY = "account_backup_saved_at"
        const val SAVED_BYTES_KEY = "account_backup_saved_bytes"
        const val RESULT_KEY = "account_backup_result"
        const val SAVED = "saved"
        const val FAILED = "failed"
    }
}
