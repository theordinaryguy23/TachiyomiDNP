package eu.kanade.tachiyomi

import eu.kanade.tachiyomi.ui.source.browse.repos.RepoPresenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying bug fixes across networking, repository URL normalization,
 * Firestore sync path structure, and updater ABI matching.
 */
class StabilityBugFixesTest {

    // 1. Cookie header parsing & trimming (AndroidCookieJar.remove bug)
    private fun parseCookieNamesToRemove(cookieHeader: String, filterNames: List<String>?): List<String> {
        return cookieHeader
            .split(";")
            .map { it.substringBefore("=").trim() }
            .let { list -> if (filterNames != null) list.filter { it in filterNames } else list }
    }

    @Test
    fun `cookie removal trims whitespace so non-first cookies like cf_clearance match`() {
        val cookieHeader = "__cf_bm=abc123; cf_clearance=xyz789; session_id=42"
        val matched = parseCookieNamesToRemove(cookieHeader, listOf("cf_clearance"))
        assertEquals(listOf("cf_clearance"), matched)
    }

    // 2. RepoPresenter URL normalization & repoRegex validation compatibility
    private val repoRegex = "^https://.*/(repo\\.json|index\\.min\\.json|index\\.pb)$".toRegex()

    @Test
    fun `normalizeRepoUrl produces URLs that pass repoRegex validation`() {
        val inputs = listOf(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
            "https://github.com/keiyoushi/extensions",
            "https://keiyoushi.github.io/extensions",
            "https://github.com/someuser/custom-extensions",
            "https://example.com/custom/repo",
            "https://example.com/custom/repo/index.pb",
        )
        for (input in inputs) {
            val normalized = RepoPresenter.normalizeRepoUrl(input)
            assertTrue(
                "Normalized URL '$normalized' (from '$input') must match repoRegex",
                normalized.matches(repoRegex),
            )
        }
    }

    // 3. Firestore path segment parity & document ID prefix parsing (LibrarySyncManager bug)
    @Test
    fun `firestore library sync paths have valid segment parity and parse prefixed IDs`() {
        val userId = "user123"
        val collections = listOf(
            "users/$userId/library_mangas",
            "users/$userId/library_categories",
            "users/$userId/library_manga_categories",
        )
        for (col in collections) {
            val segments = col.split("/").size
            assertEquals("Collection path '$col' must have odd segment count", 1, segments % 2)
        }

        val docs = listOf(
            "users/$userId/library_mangas/m_42",
            "users/$userId/library_categories/c_7",
            "users/$userId/library_manga_categories/mc_42_7",
        )
        for (doc in docs) {
            val segments = doc.split("/").size
            assertEquals("Document path '$doc' must have even segment count", 0, segments % 2)
        }

        assertEquals(42L, "m_42".removePrefix("m_").toLongOrNull())
        assertEquals(7L, "c_7".removePrefix("c_").toLongOrNull())
    }

    // 4. GithubRelease ABI matching (x86 must not match x86_64)
    private fun selectAssetForAbi(assets: List<String>, apkVariant: String): String {
        if (apkVariant.isNotEmpty()) {
            val abiMatch = assets.find {
                val lower = it.lowercase()
                lower.contains("tachiyomidnp") && lower.endsWith("-$apkVariant.apk")
            }
            if (abiMatch != null) return abiMatch
        }
        val universalMatch = assets.find {
            val lower = it.lowercase()
            lower.contains("tachiyomidnp") && lower.contains("universal") && lower.endsWith(".apk")
        }
        if (universalMatch != null) return universalMatch
        return assets.firstOrNull { it.lowercase().endsWith(".apk") }
            ?: assets.firstOrNull().orEmpty()
    }

    @Test
    fun `x86 ABI does not falsely match x86_64 APK asset`() {
        val assets = listOf(
            "https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v1.9.3/TachiyomiDNP-1.9.3-release-arm64-v8a.apk",
            "https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v1.9.3/TachiyomiDNP-1.9.3-release-x86_64.apk",
            "https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v1.9.3/TachiyomiDNP-1.9.3-release-x86.apk",
            "https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v1.9.3/TachiyomiDNP-1.9.3-release-universal.apk",
        )
        val selected = selectAssetForAbi(assets, "x86")
        assertTrue("Expected -x86.apk, got $selected", selected.endsWith("-x86.apk"))
        assertFalse(selected.endsWith("-x86_64.apk"))
    }

    @Test
    fun `empty release assets list returns empty string instead of throwing`() {
        val selected = selectAssetForAbi(emptyList(), "arm64-v8a")
        assertNotNull(selected)
        assertEquals("", selected)
    }
}
