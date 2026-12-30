package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.preference.Preference
import eu.kanade.tachiyomi.data.preference.PreferenceKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPolicyTest {
    @Test
    fun fullBackupIncludesEveryOptionAndNonLibraryHistory() {
        val flags = BackupConst.BACKUP_CATEGORY or BackupConst.BACKUP_CHAPTER or
            BackupConst.BACKUP_HISTORY or BackupConst.BACKUP_TRACK or BackupConst.BACKUP_APP_PREFS or
            BackupConst.BACKUP_SOURCE_PREFS or BackupConst.BACKUP_CUSTOM_INFO or BackupConst.BACKUP_READ_MANGA
        assertEquals(flags, BackupConst.BACKUP_ALL)
    }

    @Test
    fun automaticNamesAreUniqueAndRotationRecognizesLegacyNames() {
        val first = Backup.getAutomaticBackupFilename()
        val second = Backup.getAutomaticBackupFilename()
        assertNotEquals(first, second)
        assertTrue(Backup.filenameRegex.matches(first))
        assertTrue(Backup.filenameRegex.matches(second))
        assertTrue(Backup.filenameRegex.matches("tachiyomi_2025-01-01_12-00.tachibk"))
        assertTrue(Backup.filenameRegex.matches("tachiyomi_2025-01-01_12-00.proto.gz"))
        assertFalse(Backup.filenameRegex.matches("$first.partial"))
    }

    @Test
    fun disabledAutomaticLocalBackupDoesNotBlockManualExport() {
        assertFalse(BackupPreferencePolicy.localBackupAllowed(true, 0))
        assertTrue(BackupPreferencePolicy.localBackupAllowed(true, 24))
        assertTrue(BackupPreferencePolicy.localBackupAllowed(false, 0))
    }

    @Test
    fun accountAndSyncStateDoNotTravelInBackupsButNormalPreferencesDo() {
        assertTrue(BackupPreferencePolicy.exclude(Preference.privateKey("password")))
        assertTrue(BackupPreferencePolicy.exclude(PreferenceKeys.googleDriveBackupAccount))
        assertTrue(BackupPreferencePolicy.exclude(PreferenceKeys.googleDriveBackupLastSync))
        assertTrue(BackupPreferencePolicy.exclude(PreferenceKeys.googleDriveBackupEnabled))
        assertTrue(BackupPreferencePolicy.exclude(PreferenceKeys.lastLibrarySyncTime))
        assertTrue(BackupPreferencePolicy.exclude(PreferenceKeys.syncAccount))
        assertFalse(BackupPreferencePolicy.exclude("library_sorting_mode"))
    }
}
