package eu.kanade.tachiyomi.data.updater

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticUpdatePolicyTest {
    @Test
    fun disabledAutomaticAppDownloadDoesNotStartEvenIfPreviouslyQueued() {
        assertTrue(AutomaticUpdatePolicy.appDownloadAllowed(true, AppDownloadInstallJob.ONLY_ON_UNMETERED))
        assertFalse(AutomaticUpdatePolicy.appDownloadAllowed(true, AppDownloadInstallJob.NEVER))
    }

    @Test
    fun disablingAutomaticDownloadDoesNotPreventExplicitAppUpdate() {
        assertTrue(AutomaticUpdatePolicy.appDownloadAllowed(false, AppDownloadInstallJob.NEVER))
    }

    @Test
    fun disabledExtensionChecksRejectPeriodicDeferredAndForegroundAutomaticPaths() {
        assertTrue(AutomaticUpdatePolicy.extensionCheckAllowed(true, true))
        assertFalse(AutomaticUpdatePolicy.extensionCheckAllowed(true, false))
    }

    @Test
    fun explicitExtensionCheckIsIndependentOfAutomaticPreference() {
        assertTrue(AutomaticUpdatePolicy.extensionCheckAllowed(false, false))
    }
}
