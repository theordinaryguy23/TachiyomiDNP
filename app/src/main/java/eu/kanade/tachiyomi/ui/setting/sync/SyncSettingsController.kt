package eu.kanade.tachiyomi.ui.setting.sync

import eu.kanade.tachiyomi.BuildConfig
import android.content.Intent
import android.os.Bundle
import androidx.preference.PreferenceScreen
import com.google.android.gms.auth.api.signin.GoogleSignIn
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.sync.GoogleAuthManager
import eu.kanade.tachiyomi.data.sync.SyncWorker
import eu.kanade.tachiyomi.ui.setting.SettingsController
import eu.kanade.tachiyomi.ui.setting.onClick
import eu.kanade.tachiyomi.ui.setting.preference
import eu.kanade.tachiyomi.ui.setting.titleRes
import eu.kanade.tachiyomi.ui.setting.summaryRes
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Compatibility entry for users who have old Firestore data, not a new sync service. */
class SyncSettingsController : SettingsController() {
    companion object {
        const val RC_SIGN_IN = 9001
        var pendingSignInHandler: ((Intent?) -> Unit)? = null
    }

    private lateinit var googleAuthManager: GoogleAuthManager

    override fun setupPreferenceScreen(screen: PreferenceScreen): PreferenceScreen = screen.apply {
        titleRes = R.string.legacy_sync_recovery
        if (BuildConfig.IS_PREVIEW) {
            preference {
                titleRes = R.string.preview_account_disabled
                isSelectable = false
            }
            return@apply
        }
        preference {
            key = "legacy_account"
            titleRes = R.string.pref_sync_account_none
            summaryRes = R.string.legacy_sync_recovery_description
            isSelectable = false
        }
        preference {
            key = "legacy_sign_in"
            titleRes = R.string.pref_sync_sign_in
            onClick { launchSignIn() }
        }
        preference {
            key = "legacy_import"
            titleRes = R.string.legacy_sync_recovery_import
            summaryRes = R.string.legacy_sync_recovery_description
            onClick {
                val uid = googleAuthManager.getUserId()
                if (uid == null) {
                    context.toast(R.string.pref_sync_sign_in_first)
                    return@onClick
                }
                val activity = activity ?: return@onClick
                activity.materialAlertDialog()
                    .setTitle(R.string.legacy_sync_recovery_import)
                    .setMessage(R.string.legacy_sync_recovery_confirm)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        SyncWorker.startRecovery(activity.applicationContext, uid)
                        activity.toast(R.string.legacy_sync_recovery_queued)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)
        googleAuthManager = GoogleAuthManager(preferenceScreen.context)
        updateAccount()
    }

    private fun updateAccount() {
        val name = googleAuthManager.getDisplayName()
        val signedIn = googleAuthManager.isSignedIn()
        findPreference("legacy_account")?.title = if (signedIn && name != null) {
            preferenceScreen.context.getString(R.string.pref_sync_account_logged_in, name)
        } else {
            preferenceScreen.context.getString(R.string.pref_sync_account_none)
        }
        findPreference("legacy_sign_in")?.isVisible = !signedIn
        findPreference("legacy_import")?.isEnabled = signedIn
    }

    private fun launchSignIn() {
        val activity = activity ?: return
        try {
            pendingSignInHandler = { data ->
                viewScope.launchUI {
                    try {
                        val task = GoogleSignIn.getSignedInAccountFromIntent(data)
                        val account = task.result
                        val success = account != null && withContext(Dispatchers.IO) {
                            googleAuthManager.signInWithGoogle(account).isSuccess
                        }
                        updateAccount()
                        activity.toast(if (success) R.string.pref_sync_signed_in else R.string.pref_sync_sign_in_failed)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        activity.toast(R.string.pref_sync_sign_in_failed)
                    }
                }
            }
            activity.startActivityForResult(googleAuthManager.getSignInIntent(), RC_SIGN_IN)
        } catch (e: Exception) {
            pendingSignInHandler = null
            activity.toast(R.string.pref_sync_sign_in_failed)
        }
    }
}
