package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.preference.Preference
import eu.kanade.tachiyomi.data.preference.PreferenceKeys

/** Auth/account and sync watermarks belong to a device/account, not library backups. */
internal object BackupPreferencePolicy {
    private val deviceSyncKeys = setOf(
        PreferenceKeys.syncEnabled,
        PreferenceKeys.autoSync,
        PreferenceKeys.syncAccount,
        PreferenceKeys.lastLibrarySyncTime,
        PreferenceKeys.lastCategorySyncTime,
        PreferenceKeys.googleDriveBackupEnabled,
        PreferenceKeys.googleDriveBackupAccount,
        PreferenceKeys.googleDriveBackupLastSync,
    )

    fun exclude(key: String): Boolean = Preference.isPrivate(key) || key in deviceSyncKeys

    fun localBackupAllowed(automatic: Boolean, intervalHours: Int): Boolean = !automatic || intervalHours > 0
}
