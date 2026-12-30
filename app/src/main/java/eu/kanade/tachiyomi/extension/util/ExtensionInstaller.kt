package eu.kanade.tachiyomi.extension.util

import eu.kanade.tachiyomi.BuildConfig
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.net.toUri
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.ShizukuInstaller
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.ui.extension.ExtensionIntallInfo
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Owns exactly one in-flight operation per package. All asynchronous results are scoped to a download ID. */
internal class ExtensionInstaller(private val context: Context) {
    private val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val activeDownloads = ConcurrentHashMap<String, Long>()
    val downloadInstallerMap = ConcurrentHashMap<String, Int>()
    private val operations = ConcurrentHashMap<String, Operation>()
    private val installMutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Operation(val extension: ExtensionManager.ExtensionInfo) {
        val callback = CompletableDeferred<Boolean>()
        val ownership = InstallOperationState()
        @Volatile var step: InstallStep = InstallStep.Pending
        @Volatile var shizuku: ShizukuInstaller? = null
    }

    @Volatile
    private var installer: ShizukuInstaller? = null

    private val shizukuInstaller: ShizukuInstaller?
        get() = installer ?: synchronized(this) {
            installer ?: try {
                ShizukuInstaller(context) { finished ->
                    finished.onDestroy()
                    synchronized(this) {
                        if (installer === finished) installer = null
                    }
                }.also { installer = it }
            } catch (e: Exception) {
                ioScope.launchUI { context.toast(e.message) }
                null
            }
        }

    private val _downloadsSharedFlow = MutableSharedFlow<Pair<String, ExtensionIntallInfo>>(extraBufferCapacity = 64)
    val downloadSharedFlow = _downloadsSharedFlow.asSharedFlow()

    fun emitToFlow(name: String, extensionInfo: ExtensionIntallInfo) {
        if (!_downloadsSharedFlow.tryEmit(name to extensionInfo)) {
            ioScope.launch { _downloadsSharedFlow.emit(name to extensionInfo) }
        }
    }

    fun currentStep(pkgName: String): InstallStep? = operations[pkgName]?.step

    @Suppress("RedundantSuspendModifier")
    suspend fun downloadAndInstall(
        url: String,
        extension: ExtensionManager.ExtensionInfo,
        @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
    ): Flow<ExtensionIntallInfo> = channelFlow {
        val pkgName = extension.pkgName
        val op = Operation(extension)
        // A rapid duplicate click cannot cancel, clear or replace an existing operation.
        if (operations.putIfAbsent(pkgName, op) != null) {
            send(InstallStep.Error to null)
            return@channelFlow
        }

        suspend fun progress(info: ExtensionIntallInfo) {
            op.step = info.first
            emitToFlow(pkgName, info)
            send(info)
        }

        var success = false
        var staged: File? = null
        try {
            progress(InstallStep.Pending to null)
            success = withTimeoutOrNull(OPERATION_TIMEOUT_MS) {
                // Do not reuse the APK filename from an older attempt or a different source.
                val request = DownloadManager.Request(url.toUri())
                    .setTitle(extension.name)
                    .setMimeType(APK_MIME)
                    .setDestinationInExternalFilesDir(
                        context,
                        Environment.DIRECTORY_DOWNLOADS,
                        "extension-${UUID.randomUUID()}.apk",
                    )
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                val id = downloadManager.enqueue(request)
                op.ownership.assignDownload(id)
                activeDownloads[pkgName] = id

                // Polling is the source of truth. A missing/late ACTION_DOWNLOAD_COMPLETE
                // broadcast can no longer strand an entire sequential batch.
                val uri = waitForDownload(id) { step ->
                    if (op.step != step) progress(step to null)
                } ?: return@withTimeoutOrNull false

                progress(InstallStep.Loading to null)
                val candidate = File.createTempFile("extension-", ".apk", context.cacheDir)
                staged = candidate
                runInterruptible {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Unable to open completed extension download")
                    input.use { source ->
                        candidate.outputStream().use { destination ->
                            source.copyTo(destination)
                            destination.fd.sync()
                        }
                    }
                }
                if (!candidate.setReadOnly() || candidate.length() <= 0) return@withTimeoutOrNull false
                val expected = ExtensionLoader.validateDownloadedExtension(
                    context,
                    candidate,
                    extension.pkgName,
                    extension.versionCode,
                ) ?: return@withTimeoutOrNull false

                installMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    if (op.callback.isCompleted || !op.ownership.isActive(id)) return@withLock false
                    progress(InstallStep.Installing to null)
                    val installationResult = withTimeoutOrNull(INSTALL_TIMEOUT_MS) {
                        val prefs: PreferencesHelper = Injekt.get()
                        val extensionManager: ExtensionManager = Injekt.get()
                        val selected = if (BuildConfig.IS_PREVIEW) PRIVATE else prefs.extensionInstaller().get()
                        val isPrivate = extensionManager.installedExtensionsFlow.value
                            .find { it.pkgName == pkgName }?.isShared == false
                        when {
                            selected == SHIZUKU -> {
                                val shizuku = shizukuInstaller ?: return@withTimeoutOrNull false
                                op.shizuku = shizuku
                                shizuku.addToQueue(id, pkgName, Uri.fromFile(candidate))
                                op.callback.await()
                            }
                            // Respect the chosen installer. Do not automatically use private
                            // loading to work around a device's PackageInstaller confirmation.
                            selected == PRIVATE || isPrivate -> {
                                currentCoroutineContext().ensureActive()
                                ExtensionLoader.installPrivateExtensionFile(context, candidate, expected)
                            }
                            else -> {
                                val useActivity = !ExtensionLoader.isExtensionInstalledByApp(context, pkgName) ||
                                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                                ExtensionInstallBroadcast.createAndCommitSession(
                                    context = context,
                                    uri = Uri.fromFile(candidate),
                                    downloadId = id,
                                    pkgName = pkgName,
                                    useActivityCallback = useActivity,
                                )
                                awaitSystemInstall(op, expected, ::progress)
                            }
                        }
                    }
                    // A late/lost callback or a cancelled confirmation is never enough to claim
                    // success; verify the actual requested package, version and signer.
                    val installed = ExtensionLoader.installedExtensionMatches(context, expected)
                    if (installationResult == null) {
                        Timber.w("Extension install timed out for $pkgName; installed=$installed")
                    }
                    installationResult != false && installed
                }
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Extension install failed: $pkgName")
        } finally {
            // No further callbacks or stale confirmation intents may affect this operation.
            val sessionId = op.ownership.close()
            if (!success) {
                op.callback.complete(false)
                op.shizuku?.cancelDownload(op.ownership.downloadId)
                sessionId?.let(::abandonSession)
            }
            downloadInstallerMap.remove(pkgName, sessionId ?: -1)
            activeDownloads.remove(pkgName, op.ownership.downloadId)
            if (op.ownership.downloadId >= 0) {
                try {
                    downloadManager.remove(op.ownership.downloadId)
                } catch (error: Exception) {
                    Timber.w(error, "Failed to clean extension download $pkgName")
                }
            }
            staged?.delete()
            // Keep ownership through terminal publish so a new operation cannot receive the
            // previous operation's result. A cancelled collector still gets a UI error event.
            val terminal = if (success) InstallStep.Installed else InstallStep.Error
            op.step = terminal
            emitToFlow(pkgName, terminal to null)
            operations.remove(pkgName, op)
        }
        send((if (success) InstallStep.Installed else InstallStep.Error) to null)
    }.flowOn(Dispatchers.IO)

    @SuppressLint("Range")
    private suspend fun waitForDownload(id: Long, progress: suspend (InstallStep) -> Unit): Uri? {
        val query = DownloadManager.Query().setFilterById(id)
        var missingPolls = 0
        return withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
            while (true) {
                currentCoroutineContext().ensureActive()
                val row = try {
                    downloadManager.query(query)?.use { cursor ->
                        if (!cursor.moveToFirst()) null else {
                            cursor.getInt(cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)) to
                                cursor.getString(cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI))
                        }
                    }
                } catch (e: Exception) {
                    Timber.w(e, "Cannot query extension download $id")
                    null
                }
                if (row == null) {
                    // Grace period for OEM providers that briefly omit a new/transitioning row.
                    if (++missingPolls >= MISSING_DOWNLOAD_POLL_LIMIT) return@withTimeoutOrNull null
                } else {
                    missingPolls = 0
                    when (row.first) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            val uri = downloadManager.getUriForDownloadedFile(id)
                                ?: row.second?.toUri()?.takeIf { it.scheme == "file" || it.scheme == "content" }
                            return@withTimeoutOrNull uri
                        }
                        DownloadManager.STATUS_FAILED -> return@withTimeoutOrNull null
                        DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> progress(InstallStep.Pending)
                        DownloadManager.STATUS_RUNNING -> progress(InstallStep.Downloading)
                    }
                }
                delay(DOWNLOAD_POLL_MS)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
    }

    private suspend fun awaitSystemInstall(
        op: Operation,
        expected: ExtensionLoader.ArchiveIdentity,
        progress: suspend (ExtensionIntallInfo) -> Unit,
    ): Boolean {
        var missingSessionPolls = 0
        while (true) {
            // Receiver callback and PackageInstaller session polling are independent.
            val result = withTimeoutOrNull(SESSION_POLL_MS) { op.callback.await() }
            if (result != null) return result
            val sessionId = op.ownership.sessionId ?: return false
            val session = try {
                context.packageManager.packageInstaller.getSessionInfo(sessionId)
            } catch (e: Exception) {
                Timber.w(e, "Cannot query installer session $sessionId")
                null
            }
            if (session != null) {
                missingSessionPolls = 0
                progress(InstallStep.Installing to session)
            } else if (++missingSessionPolls >= MISSING_SESSION_POLL_LIMIT) {
                // Only conclude success if the actual installed package matches the verified archive.
                return ExtensionLoader.installedExtensionMatches(context, expected)
            }
        }
    }

    fun registerSession(downloadId: Long, sessionId: Int): Boolean {
        val op = findOperation(downloadId) ?: return false
        if (!op.ownership.registerSession(downloadId, sessionId)) return false
        downloadInstallerMap[op.extension.pkgName] = sessionId
        // Close may race the map write. Remove only this session, never a newer one.
        if (!op.ownership.matchesSession(downloadId, sessionId)) {
            downloadInstallerMap.remove(op.extension.pkgName, sessionId)
            return false
        }
        return true
    }

    fun isActiveDownload(downloadId: Long, pkgName: String?): Boolean {
        val op = findOperation(downloadId) ?: return false
        return (pkgName == null || op.extension.pkgName == pkgName) && op.ownership.isActive(downloadId)
    }

    fun isActiveSession(downloadId: Long, pkgName: String?, sessionId: Int): Boolean {
        val op = findOperation(downloadId) ?: return false
        return (pkgName == null || op.extension.pkgName == pkgName) &&
            op.ownership.matchesSession(downloadId, sessionId)
    }

    fun claimConfirmation(downloadId: Long, sessionId: Int): Boolean =
        findOperation(downloadId)?.ownership?.claimConfirmation(downloadId, sessionId) == true

    fun setInstallationResult(downloadId: Long, result: Boolean, sessionId: Int? = null) {
        val op = findOperation(downloadId) ?: return
        if (sessionId != null && !op.ownership.matchesSession(downloadId, sessionId)) return
        if (op.ownership.acceptTerminal(downloadId)) op.callback.complete(result)
    }

    // Compatibility for existing synchronous callers: do not overwrite an owned operation.
    fun setInstallationResult(pkgName: String, result: Boolean) {
        if (operations[pkgName] == null) {
            emitToFlow(pkgName, (if (result) InstallStep.Installed else InstallStep.Error) to null)
        }
    }

    fun setInstalling(pkgName: String, sessionId: Int) {
        activeDownloads[pkgName]?.let { registerSession(it, sessionId) }
    }

    suspend fun setPending(pkgName: String) {
        if (operations[pkgName] == null) emitToFlow(pkgName, InstallStep.Pending to null)
    }

    fun cancelInstallation(sessionId: Int) {
        val op = operations.values.find { it.ownership.sessionId == sessionId } ?: return
        if (op.ownership.acceptTerminal(op.ownership.downloadId)) {
            op.callback.complete(false)
            abandonSession(sessionId)
        }
    }

    fun cleanUpInstallation(pkgName: String) {
        val op = operations[pkgName] ?: return
        if (op.ownership.acceptTerminal(op.ownership.downloadId)) {
            op.callback.complete(false)
            op.shizuku?.cancelDownload(op.ownership.downloadId)
            op.ownership.sessionId?.let(::abandonSession)
        }
    }

    private fun findOperation(downloadId: Long): Operation? =
        operations.values.find { it.ownership.downloadId == downloadId && it.ownership.isActive(downloadId) }

    private fun abandonSession(sessionId: Int) {
        try {
            context.packageManager.packageInstaller.abandonSession(sessionId)
        } catch (_: Exception) {
            // It may already have been committed/abandoned by the OS.
        }
    }

    fun uninstallApk(pkgName: String) {
        if (BuildConfig.IS_PREVIEW) {
            ExtensionLoader.uninstallPrivateExtension(context, pkgName)
            ExtensionInstallReceiver.notifyRemoved(context, pkgName)
            return
        }
        if (context.isPackageInstalled(pkgName)) {
            @Suppress("DEPRECATION")
            val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, "package:$pkgName".toUri())
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            ExtensionLoader.uninstallPrivateExtension(context, pkgName)
            ExtensionInstallReceiver.notifyRemoved(context, pkgName)
        }
    }

    companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
        const val EXTRA_DOWNLOAD_ID = "ExtensionInstaller.extra.DOWNLOAD_ID"
        const val EXTRA_PKG_NAME = "ExtensionInstaller.extra.PKG_NAME"
        const val FILE_SCHEME = "file://"
        const val PACKAGE_INSTALLER = 0
        const val SHIZUKU = 1
        const val PRIVATE = 2

        private const val DOWNLOAD_POLL_MS = 1000L
        private const val SESSION_POLL_MS = 500L
        private const val MISSING_DOWNLOAD_POLL_LIMIT = 5
        private const val MISSING_SESSION_POLL_LIMIT = 20
        private const val DOWNLOAD_TIMEOUT_MS = 5 * 60_000L
        private const val INSTALL_TIMEOUT_MS = 3 * 60_000L
        private const val OPERATION_TIMEOUT_MS = 9 * 60_000L
    }
}
