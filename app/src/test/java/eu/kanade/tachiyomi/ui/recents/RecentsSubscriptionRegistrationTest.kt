package eu.kanade.tachiyomi.ui.recents

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentsSubscriptionRegistrationTest {
    @Test
    fun repeatedViewCreationAndPopRegisterOneListenerAndOneCollectorGroup() {
        val lifecycle = RecentsSubscriptionRegistration()
        var listeners = 0
        var collectors = 0
        repeat(25) {
            lifecycle.registerOnce {
                listeners++
                collectors += 5
            }
        }
        assertEquals(1, listeners)
        assertEquals(5, collectors)
        lifecycle.unregisterOnce { listeners-- }
        lifecycle.unregisterOnce { listeners-- }
        lifecycle.registerOnce { listeners++ }
        assertEquals(0, listeners)
    }

    @Test
    fun destroyBeforeCreationDoesNotUnregisterOrRegister() {
        val lifecycle = RecentsSubscriptionRegistration()
        var calls = 0
        lifecycle.unregisterOnce { calls++ }
        lifecycle.registerOnce { calls++ }
        assertEquals(0, calls)
    }
}
