package eu.kanade.tachiyomi.ui.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceWebViewPolicyTest {
    @Test
    fun initialHeadersAreLimitedEvenOnSameOrigin() {
        val headers = linkedMapOf(
            "Authorization" to "Bearer fixture",
            "COOKIE" to "session=fixture",
            "Referer" to "https://example.test/?token=fixture",
            "X-Api-Key" to "fixture",
            "Accept-Language" to "en",
            "accept" to "text/html",
        )
        assertEquals(
            mapOf("Accept-Language" to "en", "accept" to "text/html"),
            SourceWebViewPolicy.initialHeaders("https://example.test", "https://example.test:443/chapter", headers),
        )
        for (url in listOf(
            "https://other.test/chapter",
            "https://example.test:444/chapter",
            "http://example.test/chapter",
            "https://example.test.evil.test/chapter",
        )) {
            assertTrue(SourceWebViewPolicy.initialHeaders("https://example.test", url, headers).isEmpty())
        }
    }

    @Test
    fun webNavigationAllowsOrdinaryBrowserSchemesOnly() {
        assertTrue(SourceWebViewPolicy.canNavigate("https://example.test"))
        assertTrue(SourceWebViewPolicy.canNavigate("blob:https://example.test/id"))
        assertFalse(SourceWebViewPolicy.canNavigate("file:///private"))
        assertFalse(SourceWebViewPolicy.canNavigate("javascript:alert(1)"))
        assertFalse(SourceWebViewPolicy.canNavigate("intent://example.test"))
    }
}
