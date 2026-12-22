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
) {

    suspend fun sync() = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, FILE_NAME)
        try {
            api.savedBackup()?.let { saved ->
                file.writeBytes(saved)
                backupRestorerFactory.create(notifier = notifier, isSync = true)
                    .restore(Uri.fromFile(file), RESTORE_OPTIONS)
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

    private companion object {
        const val FILE_NAME = "account_sync.tachibk"

        /** The server stores 8 MiB of base64, which holds a little over 6 MB of backup. */
        const val MAX_BACKUP_BYTES = 6_000_000

        val BACKUP_OPTIONS = BackupOptions(
            appSettings = false,
            extensionStores = false,
            sourceSettings = false,
        )

        val RESTORE_OPTIONS = RestoreOptions(
            appSettings = false,
            extensionStores = false,
            sourceSettings = false,
        )
    }
}
