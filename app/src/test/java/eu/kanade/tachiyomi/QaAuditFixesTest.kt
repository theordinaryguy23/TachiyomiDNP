package eu.kanade.tachiyomi

import eu.kanade.tachiyomi.data.sync.SyncKeyHelper
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.ui.source.browse.repos.RepoPresenter
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QaAuditFixesTest {
    @Test
    fun `SyncKeyHelper produces deterministic collision-free Firestore keys`() {
        val m1 = SyncKeyHelper.mangaKey(1L, "/manga/one")
        val m1Same = SyncKeyHelper.mangaKey(1L, "  /manga/one  ")
        val m2 = SyncKeyHelper.mangaKey(2L, "/manga/one")
        assertEquals(m1, m1Same)
        assertNotEquals(m1, m2)
        assertTrue(m1.startsWith("m_"))

        val c1 = SyncKeyHelper.categoryKey("Reading")
        val c1Normalized = SyncKeyHelper.categoryKey("  reading ")
        val c2 = SyncKeyHelper.categoryKey("Completed")
        assertEquals(c1, c1Normalized)
        assertNotEquals(c1, c2)
        assertTrue(c1.startsWith("c_"))

        val mc = SyncKeyHelper.mangaCategoryKey(1L, "/manga/one", "Reading")
        assertTrue(mc.startsWith("mc_"))

        val h1 = SyncKeyHelper.historyKey(1L, "/manga/one", "/ch/1")
        val h2 = SyncKeyHelper.historyKey(1L, "/manga/one", "/ch/2")
        assertNotEquals(h1, h2)
        assertTrue(h1.startsWith("h_"))

        // Verify Firestore even segment parity for document paths
        val docPaths = listOf(
            "users/u1/library_mangas/$m1",
            "users/u1/library_categories/$c1",
            "users/u1/library_manga_categories/$mc",
            "users/u1/history/$h1",
        )
        for (path in docPaths) {
            assertEquals("Expected even segments for $path", 0, path.split("/").size % 2)
        }
    }

    @Test
    fun `SyncKeyHelper preserves max reading time and compares sync watermarks`() {
        assertEquals(120_000L, SyncKeyHelper.resolveMergedTimeRead(120_000L, 60_000L))
        assertEquals(180_000L, SyncKeyHelper.resolveMergedTimeRead(120_000L, 180_000L))

        assertFalse(SyncKeyHelper.isRemoteNewer(0L, 0L))
        assertFalse(SyncKeyHelper.isRemoteNewer(1000L, 1000L))
        assertFalse(SyncKeyHelper.isRemoteNewer(900L, 1000L))
        assertTrue(SyncKeyHelper.isRemoteNewer(1500L, 1000L))
    }

    @Test
    fun `CloudflareInterceptor excludes HTTP 429 and detects challenge markers`() {
        assertTrue(CloudflareInterceptor.isCloudflareErrorCode(403))
        assertTrue(CloudflareInterceptor.isCloudflareErrorCode(503))
        assertFalse(CloudflareInterceptor.isCloudflareErrorCode(429))
        assertFalse(CloudflareInterceptor.isCloudflareErrorCode(451))
        assertFalse(CloudflareInterceptor.isCloudflareErrorCode(200))

        val challengeDoc = Jsoup.parse("<html><head><title>Just a moment...</title></head><body></body></html>")
        assertTrue(CloudflareInterceptor.hasChallengeMarkers(challengeDoc))

        val normalDoc = Jsoup.parse("<html><head><title>Manga Home</title></head><body><p>Hello</p></body></html>")
        assertFalse(CloudflareInterceptor.hasChallengeMarkers(normalDoc))
    }

    @Test
    fun `RepoPresenter does not double-append index suffix or misroute unrelated URLs`() {
        assertEquals(
            "https://example.com/repo/index.pb",
            RepoPresenter.formatStoredRepoUrl("https://example.com/repo/index.pb"),
        )
        assertEquals(
            "https://example.com/repo/repo.json",
            RepoPresenter.formatStoredRepoUrl("https://example.com/repo/repo.json"),
        )
        assertEquals(
            "https://example.com/repo/index.min.json",
            RepoPresenter.formatStoredRepoUrl("https://example.com/repo/index.min.json"),
        )
        assertEquals(
            "https://example.com/repo/index.pb",
            RepoPresenter.formatStoredRepoUrl("https://example.com/repo"),
        )

        // Exact Keiyoushi repo normalizes to canonical index.pb
        assertEquals(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
            RepoPresenter.normalizeRepoUrl("https://github.com/keiyoushi/extensions"),
        )
        // Custom repo or branch URL must NOT be rewritten to keiyoushi/extensions/repo/index.pb
        assertEquals(
            "https://raw.githubusercontent.com/keiyoushi/extensions/custom-branch/index.pb",
            RepoPresenter.normalizeRepoUrl("https://raw.githubusercontent.com/keiyoushi/extensions/custom-branch/index.pb"),
        )
        assertEquals(
            "https://example.com/mirror/github.com/keiyoushi/extensions/repo.json",
            RepoPresenter.normalizeRepoUrl("https://example.com/mirror/github.com/keiyoushi/extensions/repo.json"),
        )
    }
}
