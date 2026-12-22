package kone.feature.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AccountSyncOptionsTest {

    @Test
    fun `the account carries the settings and the shelves`() {
        val backup = CommunitySync.BACKUP_OPTIONS

        assertTrue(backup.libraryEntries)
        assertTrue(backup.categories)
        assertTrue(backup.history)
        assertTrue(backup.appSettings)
    }

    @Test
    fun `the account never carries the phone's extension stores or source settings`() {
        val backup = CommunitySync.BACKUP_OPTIONS
        val restore = CommunitySync.RESTORE_OPTIONS

        assertFalse(backup.extensionStores)
        assertFalse(backup.sourceSettings)
        assertFalse(restore.extensionStores)
        assertFalse(restore.sourceSettings)
    }

    @Test
    fun `the settings that travel are the ones someone chose, not the private or state keys`() {
        // Private keys hold the account's own sign-in token: uploading it would send the account its own
        // secret, so the account copy is written without them
        assertFalse(CommunitySync.BACKUP_OPTIONS.privateSettings)
    }

    @Test
    fun `a restored backup puts the settings back on a device that has no library yet`() {
        val options = CommunitySync.restoreOptionsFor(libraryEmpty = true)

        assertEquals(true, options.appSettings)
        assertEquals(true, options.libraryEntries)
        assertEquals(true, options.categories)
    }

    @Test
    fun `a phone that already has his library keeps its own settings`() {
        val options = CommunitySync.restoreOptionsFor(libraryEmpty = false)

        assertFalse(options.appSettings)
        assertEquals(true, options.libraryEntries)
        assertEquals(true, options.categories)
    }

    @Test
    fun `the upload always carries the settings the phone is running with`() {
        assertTrue(CommunitySync.BACKUP_OPTIONS.appSettings)
    }
}
