package eu.kanade.tachiyomi.extension

import eu.kanade.tachiyomi.extension.api.ExtensionApi
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class RepositoryTransportTest {
    @Test
    fun secureRepoCannotDowngradeButExplicitLegacyHttpWorks() {
        val api = ExtensionApi()
        api.validateRepositoryUrl("https://example.test/index.pb", false)
        assertThrows(IOException::class.java) { api.validateRepositoryUrl("http://example.test/index.pb", false) }
        api.validateRepositoryUrl("http://example.test/index.pb", true)
        assertThrows(IOException::class.java) { api.validateRepositoryUrl("file:///data/private", true) }
    }
}
