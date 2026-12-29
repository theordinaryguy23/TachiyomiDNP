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
import eu.kanade.tachiyomi.util.storage.saveTo
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.connectivityManager
import eu.kanade.tachiyomi.util.system.jobIsRunning
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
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
        // Reuse a verified pending APK or existing session; never commit overlapping self-updates.
        if (OtaInstallState.reconcile(context)) return Result.success()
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
            val targetVersion = verifyUpdateArchive(staged)
            val apkFile = File(updateDirectory, "${staged.nameWithoutExtension}.apk")
            if (!staged.renameTo(apkFile) || !apkFile.isFile) throw IOException("Could not finalize verified update")
            partial = null
            if (isStopped) { apkFile.delete(); throw CancellationException("Update cancelled") }

            PreferenceManager.getDefaultSharedPreferences(context).edit {
                putBoolean(NOTIFY_ON_INSTALL_KEY, notifyOnInstall)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                OtaInstallPolicy.useSession(Build.VERSION.SDK_INT, Build.MANUFACTURER, DeviceUtil.isXiaomiOrHyperOS)
            ) {
                startInstalling(apkFile, targetVersion)
            } else {
                // Xiaomi/POCO/Redmi and older Android use a user-initiated system installer.
                // This is still OTA download, not unattended installation.
                OtaInstallState.ready(context, OtaInstallState.Attempt(
                    OtaInstallPolicy.MANUAL_SESSION, apkFile.name, targetVersion, System.currentTimeMillis(),
                ))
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
    private fun verifyUpdateArchive(file: File): Long {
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
        return PackageInfoCompat.getLongVersionCode(candidate)
    }

    @RequiresApi(31)
    private fun startInstalling(file: File, targetVersion: Long) {
        val installer = context.packageManager.packageInstaller
        var sessionId: Int? = null
        val manual = OtaInstallState.Attempt(OtaInstallPolicy.MANUAL_SESSION, file.name, targetVersion, System.currentTimeMillis())
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                setSize(file.length())
            }
            val id = installer.createSession(params)
            sessionId = id
            installer.openSession(id).use { session ->
                file.inputStream().use { data ->
                    session.openWrite("package", 0, file.length()).use { out ->
                        data.copyTo(out)
                        session.fsync(out)
                    }
                }
                if (isStopped) throw CancellationException("Update cancelled")

                // Publish state and Installing BEFORE commit: a fast callback must
                // never be overwritten by a late Installing notification.
                OtaInstallState.save(context, manual.copy(sessionId = id))
                OtaInstallState.schedule(context, id)
                notifier.onInstalling(id)
                val status = Intent(context, AppUpdateBroadcast::class.java)
                    .setAction(PACKAGE_INSTALLED_ACTION)
                val pending = PendingIntent.getBroadcast(context, id, status,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                OtaInstallState.commitIfCurrent(context, id) { session.commit(pending.intentSender) }
            }
        } catch (error: Exception) {
            Timber.w(error, "OTA session could not be committed")
            sessionId?.let { runCatching { installer.abandonSession(it) } }
            val stillExists = sessionId?.let { id ->
                runCatching { installer.getSessionInfo(id) != null }.getOrDefault(true)
            } == true
            if (stillExists) {
                val id = checkNotNull(sessionId)
                OtaInstallState.save(context, manual.copy(sessionId = id))
                notifier.onInstallStalled(id)
                OtaInstallState.schedule(context, id)
            } else if (error is CancellationException) {
                OtaInstallState.clear(context, true)
                file.delete()
            } else {
                OtaInstallState.ready(context, manual)
            }
            if (error is CancellationException) throw error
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
