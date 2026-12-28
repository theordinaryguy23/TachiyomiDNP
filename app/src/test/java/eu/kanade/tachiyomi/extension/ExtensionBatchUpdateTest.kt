package eu.kanade.tachiyomi.extension

import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.ui.extension.ExtensionBottomPresenter
import eu.kanade.tachiyomi.ui.extension.ExtensionIntallInfo
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ExtensionBatchUpdateTest {
    private fun extInfo(name: String) =
        ExtensionManager.ExtensionInfo(
            apkName = "$name.apk",
            apkUrl = "https://example.com/$name.apk",
            pkgName = "eu.kanade.tachiyomi.extension.en.$name",
            name = name,
            versionCode = 10L,
            libVersion = 1.4,
            repoUrl = "https://example.com",
        )

    private fun installedExt(name: String) =
        Extension.Installed(
            name = name,
            pkgName = "eu.kanade.tachiyomi.extension.en.$name",
            versionName = "1.4.1",
            versionCode = 9L,
            libVersion = 1.4,
            lang = "en",
            isNsfw = false,
            sources = emptyList(),
            pkgFactory = null,
            icon = null,
            hasUpdate = true,
            isShared = true,
        )

    @Test
    fun `runBatchInstalls processes extensions strictly sequentially without concurrent overlap`() =
        runBlocking {
            val batch = listOf("mangabat", "mangago", "mangahere", "manganato", "weebcentral").map(::extInfo)
            val activeInstalls = CopyOnWriteArrayList(batch.map { it.pkgName })
            val inFlight = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val order = mutableListOf<String>()
            val installedCallbacks = mutableListOf<String>()
            val progressSteps = mutableListOf<Pair<Int, Int>>()

            val result =
                ExtensionInstallerJob.runBatchInstalls(
                    extensions = batch,
                    activeInstalls = activeInstalls,
                    isStopped = { false },
                    installExtension = { ext ->
                        flow {
                            val current = inFlight.incrementAndGet()
                            maxConcurrent.accumulateAndGet(current, ::maxOf)
                            order.add(ext.pkgName)
                            emit(InstallStep.Downloading to null)
                            delay(5)
                            emit(InstallStep.Installing to null)
                            delay(5)
                            emit(InstallStep.Installed to null)
                            inFlight.decrementAndGet()
                        }
                    },
                    onExtensionInstalled = { installedCallbacks.add(it.pkgName) },
                    onExtensionFailed = { },
                    onProgress = { done, total -> progressSteps.add(done to total) },
                )

            assertEquals(1, maxConcurrent.get())
            assertEquals(batch.map { it.pkgName }, order)
            assertEquals(batch, result.succeeded)
            assertTrue(result.failed.isEmpty())
            assertEquals(batch.map { it.pkgName }, installedCallbacks)
            assertTrue(activeInstalls.isEmpty())
            assertEquals(listOf(1 to 5, 2 to 5, 3 to 5, 4 to 5, 5 to 5), progressSteps)
        }

    @Test
    fun `runBatchInstalls isolates error and exception without aborting remaining extensions`() =
        runBlocking {
            val batch = listOf("ext1", "ext2_err", "ext3_throw", "ext4_empty", "ext5_ok").map(::extInfo)
            val activeInstalls = CopyOnWriteArrayList(batch.map { it.pkgName })
            val installedCallbacks = mutableListOf<String>()
            val failedCallbacks = mutableListOf<String>()

            val result =
                ExtensionInstallerJob.runBatchInstalls(
                    extensions = batch,
                    activeInstalls = activeInstalls,
                    isStopped = { false },
                    installExtension = { ext ->
                        when (ext.name) {
                            "ext2_err" ->
                                flow {
                                    emit(InstallStep.Downloading to null)
                                    emit(InstallStep.Error to null)
                                }
                            "ext3_throw" -> throw IllegalStateException("DownloadManager failure")
                            "ext4_empty" -> emptyFlow()
                            else ->
                                flow {
                                    emit(InstallStep.Installed to null)
                                }
                        }
                    },
                    onExtensionInstalled = { installedCallbacks.add(it.pkgName) },
                    onExtensionFailed = { failedCallbacks.add(it.pkgName) },
                    onProgress = { _, _ -> },
                )

            assertEquals(listOf("ext1", "ext5_ok"), result.succeeded.map { it.name })
            assertEquals(listOf("ext2_err", "ext3_throw", "ext4_empty"), result.failed.map { it.name })
            // Failed extensions must NOT trigger onExtensionInstalled (which decrements update count)
            assertEquals(
                listOf(
                    "eu.kanade.tachiyomi.extension.en.ext1",
                    "eu.kanade.tachiyomi.extension.en.ext5_ok",
                ),
                installedCallbacks,
            )
            // Thrown and empty-flow extensions must trigger onExtensionFailed
            assertEquals(
                listOf(
                    "eu.kanade.tachiyomi.extension.en.ext3_throw",
                    "eu.kanade.tachiyomi.extension.en.ext4_empty",
                ),
                failedCallbacks,
            )
            assertTrue(activeInstalls.isEmpty())
        }

    @Test
    fun `runBatchInstalls stops cleanly when worker is stopped mid-batch`() =
        runBlocking {
            val batch = listOf("ext1", "ext2", "ext3").map(::extInfo)
            val activeInstalls = CopyOnWriteArrayList(batch.map { it.pkgName })
            var stopped = false

            val result =
                ExtensionInstallerJob.runBatchInstalls(
                    extensions = batch,
                    activeInstalls = activeInstalls,
                    isStopped = { stopped },
                    installExtension = {
                        flow {
                            emit(InstallStep.Installed to null)
                            stopped = true
                        }
                    },
                    onExtensionInstalled = { },
                    onExtensionFailed = { },
                    onProgress = { _, _ -> },
                )

            assertEquals(listOf("ext1"), result.succeeded.map { it.name })
            assertEquals(
                listOf(
                    "eu.kanade.tachiyomi.extension.en.ext2",
                    "eu.kanade.tachiyomi.extension.en.ext3",
                ),
                activeInstalls.toList(),
            )
        }

    @Test
    fun `runBatchInstalls skips hung flow and keeps first terminal outcome`() = runBlocking {
        val batch = listOf("hung", "duplicated", "next").map(::extInfo)
        val failed = mutableListOf<String>()
        val result = ExtensionInstallerJob.runBatchInstalls(
            extensions = batch,
            activeInstalls = CopyOnWriteArrayList(batch.map { it.pkgName }),
            isStopped = { false },
            installExtension = { ext ->
                flow {
                    when (ext.name) {
                        "hung" -> {
                            emit(InstallStep.Downloading to null)
                            awaitCancellation()
                        }
                        "duplicated" -> {
                            emit(InstallStep.Error to null)
                            emit(InstallStep.Installed to null)
                        }
                        else -> emit(InstallStep.Installed to null)
                    }
                }
            },
            onExtensionInstalled = {},
            onExtensionFailed = { failed.add(it.name) },
            onProgress = { _, _ -> },
            perExtensionTimeoutMs = 100,
        )
        assertEquals(listOf("next"), result.succeeded.map { it.name })
        assertEquals(listOf("hung", "duplicated"), result.failed.map { it.name })
        assertEquals(listOf("hung"), failed)
    }

    @Test
    fun `Finished for one extension preserves Pending, Installing, and Error states of siblings`() {
        val currentDownloads =
            mutableMapOf<String, ExtensionIntallInfo>(
                "pkg.mangahere" to (InstallStep.Installing to null),
                "pkg.mangabat" to (InstallStep.Installing to null),
                "pkg.manganato" to (InstallStep.Error to null),
                "pkg.mangago" to (InstallStep.Pending to null),
            )

        val shouldRebuild =
            ExtensionBottomPresenter.applyFlowEventToDownloads(
                eventKey = "Finished/pkg.mangahere",
                installInfo = InstallStep.Installed to null,
                currentDownloads = currentDownloads,
                getInstallInfo = { null },
            )

        assertTrue(shouldRebuild)
        assertNull(currentDownloads["pkg.mangahere"])
        assertEquals(InstallStep.Installing, currentDownloads["pkg.mangabat"]?.first)
        assertEquals(InstallStep.Error, currentDownloads["pkg.manganato"]?.first)
        assertEquals(InstallStep.Pending, currentDownloads["pkg.mangago"]?.first)
    }

    @Test
    fun `Finished batch event keeps Error retry states while clearing stale pending entries`() {
        val currentDownloads =
            mutableMapOf<String, ExtensionIntallInfo>(
                "pkg.manganato" to (InstallStep.Error to null),
                "pkg.mangago" to (InstallStep.Pending to null),
                "pkg.mangabat" to (InstallStep.Installing to null),
            )

        val shouldRebuild =
            ExtensionBottomPresenter.applyFlowEventToDownloads(
                eventKey = "Finished",
                installInfo = InstallStep.Installed to null,
                currentDownloads = currentDownloads,
                getInstallInfo = { pkg ->
                    if (pkg == "pkg.mangabat") InstallStep.Installing to null else null
                },
            )

        assertTrue(shouldRebuild)
        assertEquals(InstallStep.Error, currentDownloads["pkg.manganato"]?.first)
        assertEquals(InstallStep.Installing, currentDownloads["pkg.mangabat"]?.first)
        assertNull(currentDownloads["pkg.mangago"])
    }

    @Test
    fun `Finished Available event does not clear in-progress or error downloads`() {
        val currentDownloads =
            mutableMapOf<String, ExtensionIntallInfo>(
                "pkg.a" to (InstallStep.Pending to null),
                "pkg.b" to (InstallStep.Error to null),
            )

        val shouldRebuild =
            ExtensionBottomPresenter.applyFlowEventToDownloads(
                eventKey = "Finished/Available/42",
                installInfo = InstallStep.Done to null,
                currentDownloads = currentDownloads,
                getInstallInfo = { null },
            )

        assertTrue(shouldRebuild)
        assertEquals(InstallStep.Pending, currentDownloads["pkg.a"]?.first)
        assertEquals(InstallStep.Error, currentDownloads["pkg.b"]?.first)
    }

    @Test
    fun `per-package Error step stays in currentDownloads while Installed and Done are removed`() {
        val currentDownloads = mutableMapOf<String, ExtensionIntallInfo>()

        assertFalse(
            ExtensionBottomPresenter.applyFlowEventToDownloads(
                eventKey = "pkg.fail",
                installInfo = InstallStep.Error to null,
                currentDownloads = currentDownloads,
                getInstallInfo = { null },
            ),
        )
        assertEquals(InstallStep.Error, currentDownloads["pkg.fail"]?.first)

        currentDownloads["pkg.ok"] = InstallStep.Installing to null
        assertFalse(
            ExtensionBottomPresenter.applyFlowEventToDownloads(
                eventKey = "pkg.ok",
                installInfo = InstallStep.Installed to null,
                currentDownloads = currentDownloads,
                getInstallInfo = { null },
            ),
        )
        assertNull(currentDownloads["pkg.ok"])
    }

    @Test
    fun `canUpdateAll reflects whether any pending update is idle or in Error`() {
        val updates = listOf(installedExt("a"), installedExt("b"))

        // All actively updating -> Update all disabled
        assertFalse(
            ExtensionBottomPresenter.canUpdateAll(
                updates,
                mapOf(
                    updates[0].pkgName to (InstallStep.Installing to null),
                    updates[1].pkgName to (InstallStep.Pending to null),
                ),
            ),
        )

        // One in Error (Retry) -> Update all enabled
        assertTrue(
            ExtensionBottomPresenter.canUpdateAll(
                updates,
                mapOf(
                    updates[0].pkgName to (InstallStep.Installing to null),
                    updates[1].pkgName to (InstallStep.Error to null),
                ),
            ),
        )

        // One idle (not in map) -> Update all enabled
        assertTrue(
            ExtensionBottomPresenter.canUpdateAll(
                updates,
                mapOf(
                    updates[0].pkgName to (InstallStep.Installing to null),
                ),
            ),
        )
    }
}
