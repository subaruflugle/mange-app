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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.interactor.GetLibraryManga
import java.io.File
import java.io.IOException

/**
 * Keeps the library, reading progress and history in step with the account: what the account holds is merged
 * in first, then everything on this device is saved back.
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
) {

    suspend fun sync() = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, FILE_NAME)
        try {
            // Read before the restore below fills the library from the account
            val libraryEmpty = getLibraryManga.await().isEmpty()
            api.savedBackup()?.let { saved ->
                file.writeBytes(saved)
                backupRestorerFactory.create(notifier = notifier, isSync = true)
                    .restore(Uri.fromFile(file), restoreOptionsFor(libraryEmpty))
            }

            file.delete()
            file.createNewFile()

            // Nothing on this device to save yet: the account keeps what it holds and sync still succeeds
            if (backupTo(file)) {
                val backup = file.readBytes()
                if (backup.size > MAX_BACKUP_BYTES) throw IOException("The backup is too large to save to the account")
                api.saveBackup(backup)
            }

            // The reading history the account holds becomes history on this device; the backup above doesn't
            // carry it, and a history that can't be read must not undo the library sync. What Koma read lives
            // only in its own backup, so that becomes account history first.
            runCatching { komaHistoryMigration.migrate() }

            // Koma's own backup carries its library and shelves too, which the account records never held.
            runCatching { komaImport.import() }
            runCatching { historySync.importFromAccount() }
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

        /**
         * Settings come back only on a device that has no library yet: that is a fresh install, which is the
         * one place they are wanted. A phone that already has his library keeps the settings it is running
         * with, so a Sync cannot put back an older value over something changed since the last one.
         */
        fun restoreOptionsFor(libraryEmpty: Boolean): RestoreOptions =
            RESTORE_OPTIONS.copy(appSettings = libraryEmpty)

        /** The server stores 8 MiB of base64, which holds a little over 6 MB of backup. */
        const val MAX_BACKUP_BYTES = 6_000_000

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

        val RESTORE_OPTIONS = RestoreOptions(
            appSettings = true,
            extensionStores = false,
            sourceSettings = false,
        )
    }
}
