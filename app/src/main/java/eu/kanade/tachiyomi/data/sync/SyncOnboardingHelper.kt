package eu.kanade.tachiyomi.data.sync

import com.google.firebase.auth.FirebaseAuth
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import timber.log.Timber

object SyncOnboardingHelper {
    fun shouldShow(preferences: PreferencesHelper): Boolean {
        if (preferences.shownSyncOnboarding().get()) return false
        if (preferences.googleSyncAccount().get().isNotEmpty()) return false
        return try {
            FirebaseAuth.getInstance().currentUser == null
        } catch (e: Exception) {
            Timber.w(e, "FirebaseAuth not initialized when checking sync onboarding")
            true
        }
    }

    fun markShown(preferences: PreferencesHelper) {
        preferences.shownSyncOnboarding().set(true)
    }
}
