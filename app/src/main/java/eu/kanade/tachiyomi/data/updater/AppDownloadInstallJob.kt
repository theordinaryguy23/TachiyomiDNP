package eu.kanade.tachiyomi.data.updater

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.ProgressListener
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.storage.saveTo
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.connectivityManager
import eu.kanade.tachiyomi.util.system.jobIsRunning
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference

@OptIn(DelicateCoroutinesApi::class)
class AppDownloadInstallJob(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    private val notifier = AppUpdateNotifier(context.localeContext)
    private val network: NetworkHelper by injectLazy()
    private var runningCall: Call? = null
    val preferences = Injekt.get<PreferencesHelper>()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = notifier.onDownloadStarted().build()
        val id = Notifications.ID_UPDATER
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    override suspend fun doWork(): Result {
        val idleRun = inputData.getBoolean(IDLE_RUN, false)
        val url: String
        if (idleRun) {
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                return Result.failure()
            }
            if (preferences.appShouldAutoUpdate() == ONLY_ON_UNMETERED &&
                context.connectivityManager.isActiveNetworkMetered
            ) {
                return Result.retry()
            }

            val result =
                withIOContext {
                    AppUpdateChecker().checkForUpdate(context, true, doExtrasAfterNewUpdate = false)
                }
            if (result is AppUpdateResult.NewUpdate) {
                AppUpdateNotifier(context.localeContext).cancel()
                AppUpdateNotifier.releasePageUrl = result.release.releaseLink
                url = result.release.downloadLink
            } else {
                return Result.success()
            }
        } else {
            url = inputData.getString(EXTRA_DOWNLOAD_URL) ?: return Result.failure()
        }

        tryToSetForeground()
        instance = WeakReference(this)

        val notifyOnInstall = inputData.getBoolean(EXTRA_NOTIFY_ON_INSTALL, false)

        return try {
            if (withIOContext { downloadApk(url, notifyOnInstall) }) Result.success() else Result.failure()
        } finally {
            runningCall?.cancel()
            if (instance?.get() === this) instance = null
        }
    }

    /**
     * Called to start downloading apk of new update
     *
     * @param url url location of file
     */
    private suspend fun downloadApk(
        url: String,
        notifyOnInstall: Boolean,
    ): Boolean = coroutineScope {
        val progressListener =
            object : ProgressListener {
                // Progress of the download
                var savedProgress = 0

                // Keep track of the last notification sent to avoid posting too many.
                var lastTick = 0L

                override fun update(
                    bytesRead: Long,
                    contentLength: Long,
                    done: Boolean,
                ) {
                    val progress = (100 * (bytesRead.toFloat() / contentLength)).toInt()
                    val currentTime = System.currentTimeMillis()
                    if (progress > savedProgress && currentTime - 200 > lastTick) {
                        savedProgress = progress
                        lastTick = currentTime
                        notifier.onProgressChange(progress)
                    }
                }
            }

        var partial: File? = null
        try {
            val updateDirectory = File(context.cacheDir, "app_updates")
            check(updateDirectory.isDirectory || updateDirectory.mkdirs()) { "Could not create update directory" }
            // Do not expose an incomplete APK through the provider or overwrite another session.
            val stagingDirectory = File(context.cacheDir, "app_updates_staging")
            check(stagingDirectory.isDirectory || stagingDirectory.mkdirs()) { "Could not create update staging directory" }
            val staged = File.createTempFile("update-", ".apk", stagingDirectory)
            partial = staged
            val call = network.secureClient.newCachelessCallWithProgress(GET(url), progressListener)
            runningCall = call
            call.await().use { response ->
                if (!response.isSuccessful) throw IOException("Update download failed (HTTP ${response.code})")
                val body = response.body ?: throw IOException("Empty response body")
                val expectedSize = body.contentLength()
                body.source().saveTo(staged.outputStream())
                if (expectedSize >= 0L && staged.length() != expectedSize) throw IOException("Incomplete update download")
            }
            if (isStopped) throw CancellationException("Update cancelled")
            verifyUpdateArchive(staged)
            val apkFile = File(updateDirectory, "${staged.nameWithoutExtension}.apk")
            if (!staged.renameTo(apkFile) || !apkFile.isFile) throw IOException("Could not finalize verified update")
            partial = null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startInstalling(apkFile, notifyOnInstall)
            } else {
                notifier.onDownloadFinished(apkFile.getUriCompat(context))
            }
            true
        } catch (error: Exception) {
            Timber.e(error)
            if (error is CancellationException || isStopped ||
                (error is StreamResetException && error.errorCode == ErrorCode.CANCEL)
            ) {
                notifier.cancel()
                if (error is CancellationException) throw error
            } else {
                notifier.onDownloadError(url)
            }
            false
        } finally {
            partial?.delete()
        }
    }

    // Preflight only; Android's PackageInstaller remains the final signature authority.
    @Suppress("DEPRECATION")
    private fun verifyUpdateArchive(file: File) {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val current = manager.getPackageInfo(context.packageName, flags)
        val candidate = manager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw IOException("Invalid update APK")
        if (candidate.packageName != current.packageName ||
            PackageInfoCompat.getLongVersionCode(candidate) <= PackageInfoCompat.getLongVersionCode(current)
        ) throw IOException("Update APK package or version does not match")

        fun activeSigners(info: PackageInfo): Set<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners.orEmpty()
            } else {
                info.signatures.orEmpty()
            }.map { it.toCharsString() }.toSet()

        val installed = activeSigners(current)
        val next = activeSigners(candidate)
        val lineage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            candidate.signingInfo?.hasMultipleSigners() == false
        ) {
            candidate.signingInfo?.signingCertificateHistory.orEmpty().map { it.toCharsString() }.toSet()
        } else {
            emptySet()
        }
        if (!UpdateSigningPolicy.accepts(installed, next, lineage)) throw IOException("Update APK signer does not match")
    }

    @RequiresApi(31)
    private suspend fun startInstalling(
        file: File,
        notifyOnInstall: Boolean,
    ) {
        val packageInstaller = context.packageManager.packageInstaller
        var uncommittedSession: Int? = null
        try {
            val params =
                PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL,
                )
            params.setAppPackageName(context.packageName)
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val sessionId = packageInstaller.createSession(params)
            uncommittedSession = sessionId
            packageInstaller.openSession(sessionId).use { session ->
                file.inputStream().use { data ->
                    session.openWrite("package", 0, file.length()).use { packageInSession ->
                        data.copyTo(packageInSession)
                        session.fsync(packageInSession)
                    }
                }
                if (isStopped) throw CancellationException("Update cancelled")
                if (notifyOnInstall) {
                    PreferenceManager.getDefaultSharedPreferences(context).edit {
                        putBoolean(NOTIFY_ON_INSTALL_KEY, true)
                    }
                }

                val newIntent =
                    Intent(context, AppUpdateBroadcast::class.java)
                        .setAction(PACKAGE_INSTALLED_ACTION)
                        .putExtra(EXTRA_NOTIFY_ON_INSTALL, notifyOnInstall)
                        .putExtra(EXTRA_FILE_URI, file.getUriCompat(context).toString())

                val pendingIntent =
                    PendingIntent.getBroadcast(
                        context,
                        sessionId,
                        newIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                session.commit(pendingIntent.intentSender)
                uncommittedSession = null
            }
            notifier.onInstalling()
            withContext(Dispatchers.IO) {
                // On HyperOS, PackageInstaller is blocked by the OS.
                // Use a shorter timeout to fall back to manual install faster.
                val timeoutDelay = if (DeviceUtil.isHyperOS) 3000L else 5000L
                GlobalScope.launchUI {
                    delay(timeoutDelay)
                    val hasNotification =
                        context.notificationManager
                            .activeNotifications
                            .any { it.id == Notifications.ID_UPDATER }
                    // If the package manager crashes for whatever reason (china phone / HyperOS)
                    // set a timeout and let the user manually install
                    if (packageInstaller.getSessionInfo(sessionId) == null && !hasNotification) {
                        notifier.cancelInstallNotification()
                        notifier.onDownloadFinished(file.getUriCompat(context))
                        PreferenceManager.getDefaultSharedPreferences(context).edit {
                            remove(NOTIFY_ON_INSTALL_KEY)
                        }
                    }
                }
            }
        } catch (error: Exception) {
            uncommittedSession?.let { runCatching { packageInstaller.abandonSession(it) } }
            if (error is CancellationException) {
                PreferenceManager.getDefaultSharedPreferences(context).edit { remove(NOTIFY_ON_INSTALL_KEY) }
                throw error
            }
            // The verified APK remains available for the platform's manual installer.
            context.toast(error.message)
            notifier.cancelInstallNotification()
            notifier.onDownloadFinished(file.getUriCompat(context))
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                remove(NOTIFY_ON_INSTALL_KEY)
            }
        }
    }

    companion object {
        private const val TAG = "AppDownloadInstaller"
        const val PACKAGE_INSTALLED_ACTION =
            "${BuildConfig.APPLICATION_ID}.SESSION_SELF_API_PACKAGE_INSTALLED"
        internal const val EXTRA_FILE_URI = "${BuildConfig.APPLICATION_ID}.AppInstaller.FILE_URI"
        internal const val EXTRA_NOTIFY_ON_INSTALL = "ACTION_ON_INSTALL"
        internal const val EXTRA_DOWNLOAD_URL = "DOWNLOAD_URL"
        internal const val NOTIFY_ON_INSTALL_KEY = "notify_on_install_complete"
        private const val IDLE_RUN = "idle_run"

        const val ALWAYS = 0
        const val ONLY_ON_UNMETERED = 1
        const val NEVER = 2

        private var instance: WeakReference<AppDownloadInstallJob>? = null

        fun start(
            context: Context,
            url: String?,
            notifyOnInstall: Boolean,
            waitUntilIdle: Boolean = false,
        ) {
            val data = Data.Builder()
            data.putString(EXTRA_DOWNLOAD_URL, url)
            data.putBoolean(EXTRA_NOTIFY_ON_INSTALL, notifyOnInstall)
            val request =
                OneTimeWorkRequestBuilder<AppDownloadInstallJob>()
                    .addTag(TAG)
                    .apply {
                        if (waitUntilIdle) {
                            data.putBoolean(IDLE_RUN, true)
                            val shouldAutoUpdate = Injekt.get<PreferencesHelper>().appShouldAutoUpdate()
                            val constraints =
                                Constraints
                                    .Builder()
                                    .setRequiredNetworkType(
                                        if (shouldAutoUpdate == ALWAYS) {
                                            NetworkType.CONNECTED
                                        } else {
                                            NetworkType.UNMETERED
                                        },
                                    ).setRequiresDeviceIdle(true)
                                    .build()
                            setConstraints(constraints)
                        } else {
                            setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        }
                        setInputData(data.build())
                    }.build()
            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }

        fun stop(context: Context) {
            instance?.get()?.runningCall?.cancel()
            WorkManager.getInstance(context).cancelUniqueWork(TAG)
        }

        fun isRunning(context: Context) = WorkManager.getInstance(context).jobIsRunning(TAG)
    }
}
