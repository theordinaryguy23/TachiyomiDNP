package eu.kanade.tachiyomi.extension.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class ExtensionOperationSafetyTest {
    @Test
    fun `stale download and session cannot register or confirm`() {
        val state = InstallOperationState()
        state.assignDownload(10)
        assertFalse(state.registerSession(9, 4))
        assertTrue(state.registerSession(10, 5))
        assertFalse(state.registerSession(10, 6))
        assertFalse(state.claimConfirmation(9, 5))
        assertFalse(state.claimConfirmation(10, 4))
        assertTrue(state.claimConfirmation(10, 5))
        assertFalse(state.claimConfirmation(10, 5))
        assertEquals(5, state.close())
        assertFalse(state.matchesSession(10, 5))
        assertFalse(state.acceptTerminal(10))
        assertNull(state.close())
    }

    @Test
    fun `exactly one callback can win concurrently`() {
        val state = InstallOperationState()
        state.assignDownload(42)
        val start = CountDownLatch(1)
        val successes = AtomicInteger()
        val threads = List(20) {
            Thread {
                start.await()
                if (state.acceptTerminal(42)) successes.incrementAndGet()
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, successes.get())
        assertFalse(state.isActive(42))
    }

    @Test
    fun `old operation callback cannot affect new download`() {
        val first = InstallOperationState()
        first.assignDownload(111)
        first.registerSession(111, 1001)
        first.close()
        val retry = InstallOperationState()
        retry.assignDownload(112)
        retry.registerSession(112, 1002)
        assertFalse(retry.acceptTerminal(111))
        assertFalse(retry.matchesSession(112, 1001))
        assertTrue(retry.matchesSession(112, 1002))
        assertTrue(retry.acceptTerminal(112))
    }

    @Test
    fun `successful verified replacement commits new bytes`() = withTempDirectory { root ->
        val old = File(root, "extension.ext").apply { writeText("known-old") }
        val fresh = File(root, "new.apk").apply { writeText("verified-new") }
        assertTrue(AtomicExtensionFile.replace(fresh, old, verify = { it.readText() == "verified-new" }))
        assertEquals("verified-new", old.readText())
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".extension-") })
    }

    @Test
    fun `failed validation preserves installed extension`() = withTempDirectory { root ->
        val old = File(root, "extension.ext").apply { writeText("known-old") }
        val fresh = File(root, "new.apk").apply { writeText("corrupt") }
        assertFalse(AtomicExtensionFile.replace(fresh, old, verify = { false }))
        assertEquals("known-old", old.readText())
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".extension-") })
    }

    @Test
    fun `failed atomic commit preserves installed extension`() = withTempDirectory { root ->
        val old = File(root, "extension.ext").apply { writeText("known-old") }
        val fresh = File(root, "new.apk").apply { writeText("verified-new") }
        assertFalse(
            AtomicExtensionFile.replace(fresh, old, verify = { true }, commit = { _, _ ->
                throw IOException("injected commit failure")
            }),
        )
        assertEquals("known-old", old.readText())
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".extension-") })
    }

    private fun withTempDirectory(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("extension-atomic-test").toFile()
        try {
            block(dir)
        } finally {
            // A read-only APK is intentional; make cleanup portable to Windows test runners.
            dir.walkBottomUp().forEach { it.setWritable(true); it.delete() }
        }
    }
}
