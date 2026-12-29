package eu.kanade.tachiyomi.data.updater

import eu.kanade.tachiyomi.data.updater.OtaInstallPolicy.Recovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaInstallPolicyTest {
    @Test fun xiaomiFamilyNeverUsesUnattendedSession() {
        for (sdk in listOf(31, 35, 37)) {
            for (maker in listOf("Xiaomi", "POCO", "Redmi", "xiaomi")) {
                assertFalse(OtaInstallPolicy.useSession(sdk, maker, false))
            }
        }
        assertFalse(OtaInstallPolicy.useSession(37, "other", true))
    }

    @Test fun honorAndOtherModernDevicesMayUseSession() {
        assertTrue(OtaInstallPolicy.useSession(37, "HONOR", false))
        assertTrue(OtaInstallPolicy.useSession(35, "Google", false))
        assertFalse(OtaInstallPolicy.useSession(30, "Google", false))
    }

    @Test fun alreadyInstalledBeatsStaleSession() {
        assertEquals(Recovery.INSTALLED, OtaInstallPolicy.recover(129, 128, false, 42, true, true, true))
    }

    @Test fun readyApkIsReusableAndLostFileIsReported() {
        assertEquals(Recovery.READY, OtaInstallPolicy.recover(128, 129, true, -1, false, false, false))
        assertEquals(Recovery.READY, OtaInstallPolicy.recover(128, 129, true, 42, false, false, true))
        assertEquals(Recovery.MISSING_APK, OtaInstallPolicy.recover(128, 129, false, 42, false, false, true))
    }

    @Test fun confirmationIsNotAnIndefiniteInstallingState() {
        assertEquals(Recovery.WAIT_FOR_CONFIRMATION, OtaInstallPolicy.recover(128, 129, true, 42, true, true, true))
        assertEquals(Recovery.WAIT_FOR_SESSION, OtaInstallPolicy.recover(128, 129, true, 42, true, false, false))
        assertEquals(Recovery.RESOLVE_STALLED, OtaInstallPolicy.recover(128, 129, true, 42, true, false, true))
    }

    @Test fun timerCannotAbandonActiveOrUnknownSession() {
        assertFalse(OtaInstallPolicy.mayAbandon(false, true))
        assertFalse(OtaInstallPolicy.mayAbandon(false, null))
        assertTrue(OtaInstallPolicy.mayAbandon(false, false))
        assertTrue(OtaInstallPolicy.mayAbandon(true, true))
    }
}
