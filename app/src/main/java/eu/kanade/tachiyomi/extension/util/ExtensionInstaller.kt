package eu.kanade.tachiyomi.extension.util

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.extension.ExtensionInstallerJob
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.ShizukuInstaller
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.ui.extension.ExtensionIntallInfo
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The installer which installs, updates and uninstalls the extensions.
 *
 * @param context The application context.
 */
internal class ExtensionInstaller(
    private val context: Context,
) {
    /**
     * The system's download manager
     */
    private val downloadManager =
        context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /**
     * The broadcast receiver which listens to download completion events.
     */
    private val downloadReceiver = DownloadCompletionReceiver()
    private val receiverLock = Any()

    /**
     * The currently requested downloads, with the package name (unique id) as key, and the id
     * returned by the download manager.
     */
    val activeDownloads = ConcurrentHashMap<String, Long>()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Serializes OS-level installs (PackageInstaller and private file installs) so overlapping
     * sessions and confirmation dialogs never collide.
     */
    private val installMutex = Mutex()
    private val installCompletions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val activeInstallChannels = ConcurrentHashMap<String, Channel<ExtensionIntallInfo>>()

    @Volatile
    private var installer: ShizukuInstaller? = null

    private val shizukuInstaller: ShizukuInstaller?
        get() = installer ?: synchronized(this) {
            installer ?: run {
                try {
                    installer =
                        ShizukuInstaller(context) {
                            it.onDestroy()
                            ioScope.launch {
                                delay(500)
                                _downloadsSharedFlow.emit("Finished" to (InstallStep.Installed to null))
                            }
                            installer = null
                        }
                } catch (e: Exception) {
                    ioScope.launchUI {
                        context.toast(e.message)
                    }
                }
                installer
            }
        }

    /**
     * SharedFlow used to notify the installation step of every download.
     * Buffered so emitters do not stall when UI collectors rebuild lists.
     */
    private val _downloadsSharedFlow =
        MutableSharedFlow<Pair<String, ExtensionIntallInfo>>(extraBufferCapacity = 64)
    val downloadSharedFlow = _downloadsSharedFlow.asSharedFlow()

    /** Map of package name to installer session id */
    val downloadInstallerMap = ConcurrentHashMap<String, Int>()

    fun emitToFlow(
        name: String,
        extensionInfo: ExtensionIntallInfo,
    ) {
        activeInstallChannels[name]?.trySend(extensionInfo)
        if (!_downloadsSharedFlow.tryEmit(name to extensionInfo)) {
            ioScope.launch { _downloadsSharedFlow.emit(name to extensionInfo) }
        }
    }

    /**
     * Adds the given extension to the downloads queue and returns a flow containing its
     * step in the installation process.
     *
     * @param url The url of the apk.
     * @param extension The extension to install.
     */
    @Suppress("RedundantSuspendModifier")
    suspend fun downloadAndInstall(
        url: String,
        extension: ExtensionManager.ExtensionInfo,
        @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
    ): Flow<ExtensionIntallInfo> =
        channelFlow {
            val pkgName = extension.pkgName

            // Clean up any prior in-flight state for this package
            activeInstallChannels.remove(pkgName)?.close()
            if (activeDownloads.containsKey(pkgName)) {
                deleteDownload(pkgName)
            }
            downloadInstallerMap.remove(pkgName)?.let { oldInstall ->
                try {
                    context.packageManager.packageInstaller.abandonSession(oldInstall)
                } catch (_: Exception) {
                }
            }
            installCompletions.remove(pkgName)?.complete(false)

            // Subscribe BEFORE enqueueing the download so fast emissions cannot be dropped.
            val stepChannel = Channel<ExtensionIntallInfo>(Channel.UNLIMITED)
            activeInstallChannels[pkgName] = stepChannel

            var pollingJob: Job? = null
            var completed = false
            try {
                val downloadUri = url.toUri()
                val request =
                    DownloadManager
                        .Request(downloadUri)
                        .setTitle(extension.name)
                        .setMimeType(APK_MIME)
                        .setDestinationInExternalFilesDir(
                            context,
                            Environment.DIRECTORY_DOWNLOADS,
                            downloadUri.lastPathSegment,
                        ).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

                val id =
                    synchronized(receiverLock) {
                        downloadReceiver.register()
                        val enqueuedId = downloadManager.enqueue(request)
                        activeDownloads[pkgName] = enqueuedId
                        enqueuedId
                    }

                pollingJob =
                    launch(Dispatchers.IO) {
                        launch {
                            pollStatus(id).collect { info ->
                                if (info.first == InstallStep.Error) {
                                    setInstallationResult(pkgName, false)
                                } else {
                                    emitToFlow(pkgName, info)
                                }
                            }
                        }
                        launch {
                            pollInstallStatus(pkgName, extension.versionCode).collect { info ->
                                emitToFlow(pkgName, info)
                            }
                        }
                    }

                for (info in stepChannel) {
                    send(info)
                    if (info.first.isCompleted()) {
                        completed = true
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to download/install extension $pkgName")
                val err = InstallStep.Error to null
                emitToFlow(pkgName, err)
                send(err)
                completed = true
            } finally {
                pollingJob?.cancel()
                activeInstallChannels.remove(pkgName, stepChannel)
                stepChannel.close()
                if (!completed) {
                    downloadInstallerMap.remove(pkgName)?.let { sessionId ->
                        try {
                            context.packageManager.packageInstaller.abandonSession(sessionId)
                        } catch (_: Exception) {
                        }
                    }
                    installCompletions.remove(pkgName)?.complete(false)
                }
                deleteDownload(pkgName)
            }
        }.flowOn(Dispatchers.IO)

    /**
     * Returns a flow that polls the given download id for its status every second, as the
     * manager doesn't have any notification system. It'll stop once the download finishes
     * or is removed.
     *
     * @param id The id of the download to poll.
     */
    @SuppressLint("Range")
    private fun pollStatus(id: Long): Flow<ExtensionIntallInfo> {
        val query = DownloadManager.Query().setFilterById(id)

        return flow {
            while (true) {
                var rowExists = false
                val newDownloadState =
                    try {
                        downloadManager.query(query)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                rowExists = true
                                cursor.getInt(cursor.getColumnIndex(DownloadManager.COLUMN_STATUS))
                            } else {
                                null
                            }
                        }
                    } catch (_: Exception) {
                        null
                    }
                if (!rowExists) {
                    break
                }
                if (newDownloadState != null) {
                    emit(newDownloadState)
                }
                delay(1000)
            }
        }.distinctUntilChanged()
            .transformWhile {
                emit(it)
                !(it == DownloadManager.STATUS_SUCCESSFUL || it == DownloadManager.STATUS_FAILED)
            }.flatMapConcat { downloadState ->
                val step =
                    when (downloadState) {
                        DownloadManager.STATUS_PENDING -> InstallStep.Pending
                        DownloadManager.STATUS_RUNNING -> InstallStep.Downloading
                        DownloadManager.STATUS_FAILED -> InstallStep.Error
                        else -> return@flatMapConcat emptyFlow()
                    }
                flowOf(ExtensionIntallInfo(step, null))
            }
    }

    /**
     * Returns a flow that polls the given installer session for its progress every half second.
     * Cancelled automatically when the owning downloadAndInstall flow reaches a terminal step.
     *
     * @param pkgName The pkgName of the download mapped to the session to poll.
     * @param expectedVersionCode The target versionCode being installed for dead-session fallback.
     */
    private fun pollInstallStatus(
        pkgName: String,
        expectedVersionCode: Long,
    ): Flow<ExtensionIntallInfo> =
        flow {
            var missingSessionPolls = 0
            while (true) {
                val sessionId = downloadInstallerMap[pkgName]
                if (sessionId != null) {
                    val isShizukuActive = installer?.isInQueue(pkgName) == true
                    if (!isShizukuActive) {
                        val session =
                            context.packageManager.packageInstaller.getSessionInfo(sessionId)
                        if (session != null) {
                            missingSessionPolls = 0
                            emit(InstallStep.Installing to session)
                        } else {
                            missingSessionPolls++
                            // Allow normal PACKAGE_INSTALLED_ACTION callbacks to arrive first.
                            // If the session disappeared without a callback (e.g. OEM dropped it),
                            // verify whether the package actually updated and unblock the queue.
                            if (missingSessionPolls >= MISSING_SESSION_POLL_LIMIT) {
                                val installedPkg =
                                    ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkgName)
                                val installedVersion =
                                    installedPkg?.let { PackageInfoCompat.getLongVersionCode(it) } ?: -1L
                                val succeeded =
                                    expectedVersionCode > 0 && installedVersion >= expectedVersionCode
                                Timber.w(
                                    "Session $sessionId disappeared without callback for $pkgName " +
                                        "(installedVersion=$installedVersion, expected=$expectedVersionCode)",
                                )
                                setInstallationResult(pkgName, succeeded)
                                break
                            }
                        }
                    }
                } else {
                    missingSessionPolls = 0
                }
                delay(500)
            }
        }.catch {
            Timber.e(it)
        }

    /**
     * Starts installation of the extension at the given uri, serialized via [installMutex]
     * so concurrent downloads never collide in Android's PackageInstaller.
     *
     * @param downloadId The download id.
     * @param pkgName The package name of the extension.
     * @param uri The uri of the extension to install.
     */
    fun installApk(
        downloadId: Long,
        uri: Uri,
        pkgNameOverride: String? = null,
    ) {
        val pkgName = pkgNameOverride ?: activeDownloads.entries.find { it.value == downloadId }?.key
        if (pkgName == null) {
            Timber.e("installApk: could not resolve pkgName for downloadId=$downloadId")
            return
        }
        val prefs: PreferencesHelper = Injekt.get()

        // ShizukuInstaller maintains its own internal serial queue.
        if (prefs.extensionInstaller().get() == SHIZUKU) {
            val shizuku = shizukuInstaller
            if (shizuku != null) {
                setInstalling(pkgName, uri.hashCode())
                shizuku.addToQueue(downloadId, pkgName, uri)
            } else {
                setInstallationResult(pkgName, false)
            }
            return
        }

        ioScope.launch {
            installMutex.withLock {
                // On HyperOS, PackageInstaller is blocked by the OS.
                // Auto-fallback to private install to avoid install failures.
                if (DeviceUtil.isHyperOS) {
                    Timber.d("installApk: HyperOS detected, pkgName=$pkgName, uri=$uri")
                    installPrivately(downloadId, pkgName, uri)
                    return@withLock
                }

                if (prefs.extensionInstaller().get() == PRIVATE) {
                    installPrivately(downloadId, pkgName, uri)
                    return@withLock
                }

                val extensionManager = Injekt.get<ExtensionManager>()
                if (extensionManager.installedExtensionsFlow.value
                        .find { it.pkgName == pkgName }
                        ?.isShared == false
                ) {
                    installPrivately(downloadId, pkgName, uri)
                    return@withLock
                }

                val useActivity =
                    !ExtensionLoader.isExtensionInstalledByApp(context, pkgName) ||
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.S

                val completion = CompletableDeferred<Boolean>()
                installCompletions[pkgName] = completion
                try {
                    ExtensionInstallBroadcast.createAndCommitSession(
                        context = context,
                        uri = uri,
                        downloadId = downloadId,
                        pkgName = pkgName,
                        useActivityCallback = useActivity,
                    )
                    completion.await()
                } finally {
                    installCompletions.remove(pkgName, completion)
                }
            }
        }
    }

    private fun installPrivately(
        downloadId: Long,
        pkgName: String?,
        uri: Uri,
    ) {
        val tempFile = File(context.cacheDir, "temp_$downloadId")

        pkgName ?: return
        if (tempFile.exists() && !tempFile.delete()) {
            // Unlikely but just in case
            setInstallationResult(pkgName, false)
            return
        }

        try {
            val inputStream = context.contentResolver.openInputStream(uri)
            if (inputStream == null) {
                Timber.e("installPrivately: openInputStream returned null for uri=$uri")
                setInstallationResult(pkgName, false)
                return
            }
            inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            Timber.d("installPrivately: copied ${tempFile.length()} bytes for $pkgName")

            if (ExtensionLoader.installPrivateExtensionFile(context, tempFile)) {
                Timber.d("installPrivately: SUCCESS for $pkgName")
                setInstallationResult(pkgName, true)
            } else {
                Timber.e("installPrivately: installPrivateExtensionFile returned false for $pkgName")
                setInstallationResult(pkgName, false)
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to read downloaded extension file.")
            setInstallationResult(pkgName, false)
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Starts an intent to uninstall the extension by the given package name.
     *
     * @param pkgName The package name of the extension to uninstall
     */
    fun uninstallApk(pkgName: String) {
        if (context.isPackageInstalled(pkgName)) {
            @Suppress("DEPRECATION")
            val intent =
                Intent(Intent.ACTION_UNINSTALL_PACKAGE, "package:$pkgName".toUri())
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            ExtensionLoader.uninstallPrivateExtension(context, pkgName)
            ExtensionInstallReceiver.notifyRemoved(context, pkgName)
        }
    }

    /**
     * Sets the result of the installation of an extension.
     *
     * @param pkgName the name of the package being installed
     * @param sessionId The id of the package manager's session or other installer.
     */
    fun setInstalling(
        pkgName: String,
        sessionId: Int,
    ) {
        downloadInstallerMap[pkgName] = sessionId
        emitToFlow(pkgName, ExtensionIntallInfo(InstallStep.Installing, null))
    }

    suspend fun setPending(pkgName: String) {
        emitToFlow(pkgName, ExtensionIntallInfo(InstallStep.Pending, null))
    }

    fun cancelInstallation(sessionId: Int) {
        val pkgName = downloadInstallerMap.entries.find { it.value == sessionId }?.key ?: return
        setInstallationResult(pkgName, false)
        try {
            context.packageManager.packageInstaller.abandonSession(sessionId)
        } catch (_: Exception) {
        }
    }

    fun cleanUpInstallation(pkgName: String) {
        val sessionId = downloadInstallerMap.remove(pkgName)
        installCompletions.remove(pkgName)?.complete(false)
        if (sessionId != null) {
            try {
                context.packageManager.packageInstaller.abandonSession(sessionId)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Sets the result of the installation of an extension.
     *
     * @param pkgName The package name of the extension.
     * @param result Whether the extension was installed or not.
     */
    fun setInstallationResult(
        pkgName: String,
        result: Boolean,
    ) {
        downloadInstallerMap.remove(pkgName)
        installCompletions.remove(pkgName)?.complete(result)
        if (result) {
            deleteDownload(pkgName)
        }
        val step = if (result) InstallStep.Installed else InstallStep.Error
        emitToFlow(pkgName, ExtensionIntallInfo(step, null))
    }

    /**
     * Deletes the download for the given package name.
     *
     * @param pkgName The package name of the download to delete.
     */
    private fun deleteDownload(pkgName: String) {
        val downloadId =
            synchronized(receiverLock) {
                val id = activeDownloads.remove(pkgName)
                if (activeDownloads.isEmpty()) {
                    downloadReceiver.unregister()
                }
                id
            }
        if (downloadId != null) {
            try {
                downloadManager.remove(downloadId)
            } catch (e: Exception) {
                Timber.w(e, "Failed to remove download $downloadId for $pkgName")
            }
        }
        ExtensionInstallerJob.removeActiveInstall(pkgName)
    }

    /**
     * Receiver that listens to download status events.
     */
    private inner class DownloadCompletionReceiver : BroadcastReceiver() {
        /**
         * Whether this receiver is currently registered.
         */
        private var isRegistered = false

        /**
         * Registers this receiver if it's not already. Caller must hold [receiverLock].
         */
        fun register() {
            if (isRegistered) return
            isRegistered = true

            val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            ContextCompat.registerReceiver(context, this, filter, ContextCompat.RECEIVER_EXPORTED)
        }

        /**
         * Unregisters this receiver if it's not already. Caller must hold [receiverLock].
         */
        fun unregister() {
            if (!isRegistered) return
            isRegistered = false

            try {
                context.unregisterReceiver(this)
            } catch (_: IllegalArgumentException) {
            }
        }

        /**
         * Called when a download event is received. It looks for the download in the current active
         * downloads and notifies its installation step.
         */
        @SuppressLint("Range")
        override fun onReceive(
            context: Context,
            intent: Intent?,
        ) {
            val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: return
            if (id == -1L) return

            val pkgName = activeDownloads.entries.find { id == it.value }?.key ?: return

            val uri = downloadManager.getUriForDownloadedFile(id)
            Timber.d("DownloadCompleteReceiver: id=$id, pkgName=$pkgName, uri=$uri")

            val query = DownloadManager.Query().setFilterById(id)
            downloadManager.query(query)?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    Timber.e("DownloadCompleteReceiver: cursor empty for id=$id pkgName=$pkgName")
                    setInstallationResult(pkgName, false)
                    return@use
                }

                val status = cursor.getInt(cursor.getColumnIndex(DownloadManager.COLUMN_STATUS))
                if (status != DownloadManager.STATUS_SUCCESSFUL) {
                    Timber.e("DownloadCompleteReceiver: download failed with status=$status for pkgName=$pkgName")
                    setInstallationResult(pkgName, false)
                    return@use
                }

                val localUriStr =
                    cursor.getString(cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI))
                Timber.d("DownloadCompleteReceiver: localUriStr=$localUriStr")

                val installUri =
                    when {
                        // file:// URI → convert via FileProvider
                        localUriStr?.startsWith(FILE_SCHEME) == true -> {
                            File(localUriStr.removePrefix(FILE_SCHEME)).getUriCompat(context)
                        }
                        // content:// URI (Android 10+) → use directly
                        uri != null -> uri
                        // Fallback: try to open via download manager content URI
                        else -> {
                            Timber.e("DownloadCompleteReceiver: both localUriStr and uri are null/empty")
                            downloadManager.getUriForDownloadedFile(id) ?: run {
                                Timber.e("DownloadCompleteReceiver: fallback also failed, aborting install")
                                setInstallationResult(pkgName, false)
                                return@use
                            }
                        }
                    }

                emitToFlow(pkgName, ExtensionIntallInfo(InstallStep.Loading, null))
                installApk(id, installUri, pkgName)
            } ?: run {
                Timber.e("DownloadCompleteReceiver: query returned null cursor for id=$id pkgName=$pkgName")
                setInstallationResult(pkgName, false)
            }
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

        /** 20 polls * 500ms = 10s grace period before treating a vanished session as lost. */
        private const val MISSING_SESSION_POLL_LIMIT = 20
    }
}

