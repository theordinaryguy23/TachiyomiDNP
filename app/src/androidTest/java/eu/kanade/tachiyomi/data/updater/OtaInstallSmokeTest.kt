package eu.kanade.tachiyomi.data.updater

import android.content.pm.PackageInstaller
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationManager
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * Runs only inside a disposable emulator app with an app-private signed debug
 * fixture. Never included in a production APK. The CI script subsequently taps
 * the actual notification and the Android system installer, not adb install.
 */
class OtaInstallSmokeTest {
    @Test fun verifiedUpdateRecoversStalledSessionAndOffersSystemInstaller() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Debug fixture only", BuildConfig.DEBUG)
        assertTrue("Test must be on emulator", android.os.Build.FINGERPRINT.contains("generic") ||
            android.os.Build.FINGERPRINT.contains("emulator") || android.os.Build.MODEL.contains("sdk", true))
        assertNull(OtaInstallState.read(context))
        val updates = File(context.cacheDir, "app_updates").apply { mkdirs() }
        val staged = File(updates, "update-ci-fixture.apk")
        assertTrue("CI fixture absent", staged.isFile)
        val bad = File(context.cacheDir, "ci-invalid-ota.apk").apply { writeText("truncated APK") }
        try {
            assertTrue("Invalid APK must be rejected", runCatching { OtaArchiveVerifier.verify(context, bad) }.isFailure)
            assertTrue("Same installed version must be rejected",
                runCatching { OtaArchiveVerifier.verify(context, File(context.applicationInfo.sourceDir)) }.isFailure)
        } finally { bad.delete() }
        val target = OtaArchiveVerifier.verify(context, staged)
        assertEquals(BuildConfig.VERSION_CODE.toLong() + 1, target)
        val installer = context.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) })
        val attempt = OtaInstallState.Attempt(id, staged.name, target, 0L)
        OtaInstallState.save(context, attempt)
        // An actual idle, app-owned PackageInstaller session is recovered.
        assertTrue(OtaInstallState.reconcile(context, timeout = true))
        for (i in 0 until 30) {
            if (installer.getSessionInfo(id) == null) break
            Thread.sleep(100)
        }
        assertNull("Stale session must be abandoned", installer.getSessionInfo(id))
        assertTrue(OtaInstallState.reconcile(context, timeout = true))
        assertEquals(OtaInstallPolicy.MANUAL_SESSION, OtaInstallState.read(context)?.sessionId)
        // A stale callback cannot clear or replace the newly ready attempt.
        OtaInstallState.terminal(context, id, false)
        assertEquals(OtaInstallPolicy.MANUAL_SESSION, OtaInstallState.read(context)?.sessionId)
        assertTrue(staged.isFile)
        assertTrue(context.notificationManager.activeNotifications.any { it.id == Notifications.ID_INSTALL })
    }
}
