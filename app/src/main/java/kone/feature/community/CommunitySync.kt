package kone.feature.community

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.EmptyBackupException
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetLibraryManga
import java.io.File
import java.io.IOException

/**
 * Keeps the library, the shelves, the history and the settings in step with the account.
 *
 * The two directions are separate on purpose. Reading the account's copy back is a convenience for a phone
 * that has nothing yet; saving this phone's copy is the thing that must not be lost, so a copy that cannot be
 * read back never stops the phone from writing its own over it.
 */
@Inject
@SingleIn(AppScope::class)
class CommunitySync(
    private val context: Context,
    private val api: CommunityApi,
    private val backupCreatorFactory: BackupCreator.Factory,
    private val backupRestorerFactory: BackupRestorer.Factory,
    private val notifier: BackupNotifier,
    private val historySync: HistorySync,
    private val komaHistoryMigration: KomaHistoryMigration,
    private val komaImport: KomaBackupImport,
    private val getLibraryManga: GetLibraryManga,
    private val backupState: AccountBackupState,
) {

    /**
     * Reads what the account holds into this phone, once: the copy on a phone that has none, and the reading
     * history Koma left there. Nothing here runs on a timer - the reader saves each position as it is taken,
     * and this phone's own copy goes up after that - so a pass that ran again and again can no longer write the
     * same reading into the history twice.
     */
    suspend fun firstSync() = withContext(Dispatchers.IO) {
        if (!api.isSignedIn) return@withContext

        // A copy that cannot be read back must not stop this phone's copy from being saved
        runCatching { restoreIfEmpty() }
            .onFailure {
                if (it is CancellationException) throw it
                logcat(LogPriority.ERROR, it)
            }

        // What Koma read lives only in its own backup, so that becomes account history first, and the
        // account's history then becomes history on this device
        runCatching { komaHistoryMigration.migrate() }
        runCatching { komaImport.import() }
        runCatching { historySync.importFromAccount() }
    }

    /**
     * Puts the account's copy on a phone that has no library yet - a fresh install - and leaves a phone that
     * already has one alone, so its own settings and library are never replaced by an older copy.
     */
    suspend fun restoreIfEmpty(): Boolean = withContext(Dispatchers.IO) {
        if (!api.isSignedIn) return@withContext false
        if (getLibraryManga.await().isNotEmpty()) return@withContext false

        val saved = api.savedBackup() ?: return@withContext false
        val file = File(context.cacheDir, FILE_NAME)
        try {
            file.writeBytes(saved)
            backupRestorerFactory.create(notifier = notifier, isSync = true)
                .restore(Uri.fromFile(file), RESTORE_OPTIONS)
            true
        } finally {
            file.delete()
        }
    }

    /**
     * Saves this phone's copy to the account and answers how many bytes went up, or 0 when there was nothing
     * to save. It never sends an empty library: an account that holds his library must not be overwritten by a
     * phone that has not restored it yet.
     */
    suspend fun upload(): Int = withContext(Dispatchers.IO) {
        if (!api.isSignedIn) return@withContext 0
        if (getLibraryManga.await().isEmpty()) return@withContext 0

        val file = File(context.cacheDir, FILE_NAME)
        try {
            file.delete()
            file.createNewFile()

            // Nothing on this device to save yet: the account keeps what it holds
            if (!backupTo(file)) return@withContext 0

            val backup = file.readBytes()
            if (backup.size > MAX_BACKUP_BYTES) throw IOException(TOO_LARGE)
            try {
                api.saveBackup(backup)
                backupState.recordSaved(backup.size)
                backup.size
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backupState.recordFailure(e.message.orEmpty())
                throw e
            }
        } finally {
            file.delete()
        }
    }

    /** Writes this device's library into [file], or leaves it out when there is nothing to back up. */
    private suspend fun backupTo(file: File): Boolean = try {
        backupCreatorFactory.create(isAutoBackup = false).backup(Uri.fromFile(file), BACKUP_OPTIONS)
        true
    } catch (_: EmptyBackupException) {
        false
    }

    internal companion object {
        const val FILE_NAME = "account_sync.tachibk"

        /** The server stores 8 MiB of base64, which holds a little over 6 MB of backup. */
        const val MAX_BACKUP_BYTES = 6_000_000

        const val TOO_LARGE = "The backup is too large to save to the account"

        /**
         * The account carries the library, the shelves, the history and kone's own settings, which is what a
         * new phone needs to come back the same. Extension stores and per-source settings stay on the phone:
         * neither was asked for, and the store list is the only part of them a backup can hold anyway.
         *
         * Settings travel without the private ones, so the account's own sign-in token is never uploaded to
         * the account it belongs to, and without app state, which is not a setting anyone chose.
         */
        val BACKUP_OPTIONS = BackupOptions(
            appSettings = true,
            extensionStores = false,
            sourceSettings = false,
        )

        /**
         * Settings are restored, but only ever on a phone with no library yet: that is a fresh install, the one
         * place they are wanted. A phone that already has his library keeps the settings it is running with,
         * so a Sync cannot put an older value back over something changed since the last one.
         */
        val RESTORE_OPTIONS = RestoreOptions(
            appSettings = true,
            extensionStores = false,
            sourceSettings = false,
        )
    }
}
