package eu.kanade.tachiyomi.extension

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.ui.extension.ExtensionIntallInfo
import eu.kanade.tachiyomi.util.system.jobIsRunning
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max

class ExtensionInstallerJob(
    val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    private val notifier = ExtensionInstallNotifier(context.localeContext)

    private val preferences: PreferencesHelper = Injekt.get()

    private val activeInstalls = CopyOnWriteArrayList<String>()

    val extensionManager: ExtensionManager = Injekt.get()

    private var job: Job? = null

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = notifier.progressNotificationBuilder.build()
        val id = Notifications.ID_EXTENSION_PROGRESS
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    override suspend fun doWork(): Result {
        tryToSetForeground()

        instance = WeakReference(this)

        context.notificationManager.cancel(Notifications.ID_UPDATES_TO_EXTS)
        val showUpdated = inputData.getInt(KEY_SHOW_UPDATED, -1)
        val showUpdatedNotification = showUpdated > -1
        val reRunUpdateCheck = showUpdated > 0

        if (!showUpdatedNotification && !preferences.hasPromptedBeforeUpdateAll().get()) {
            context.toast(R.string.some_extensions_may_prompt)
            preferences.hasPromptedBeforeUpdateAll().set(true)
        }

        val json = inputData.getString(KEY_EXTENSION) ?: return Result.failure()

        val infos =
            try {
                Json.decodeFromString<Array<ExtensionManager.ExtensionInfo>>(json)
            } catch (e: Exception) {
                Timber.e(e, "Cannot decode string")
                null
            } ?: return Result.failure()
        val list =
            infos.filter {
                val installedExt =
                    extensionManager.installedExtensionsFlow.value.find { installed ->
                        installed.pkgName == it.pkgName
                    } ?: return@filter false
                installedExt.versionCode < it.versionCode || installedExt.libVersion < it.libVersion
            }

        activeInstalls.clear()
        activeInstalls.addAll(list.map { it.pkgName })
        list.forEach { extensionManager.setPending(it.pkgName) }
        notifier.showProgressNotification(0, list.size)

        var batchResult = BatchInstallResult(emptyList(), emptyList())
        try {
            coroutineScope {
                job =
                    launchIO {
                        batchResult =
                            runBatchInstalls(
                                extensions = list,
                                activeInstalls = activeInstalls,
                                isStopped = { isStopped },
                                installExtension = { ext ->
                                    extensionManager.installExtension(ext, this)
                                },
                                onExtensionInstalled = {
                                    val prefCount = preferences.extensionUpdatesCount().get()
                                    preferences
                                        .extensionUpdatesCount()
                                        .set(max(prefCount - 1, 0))
                                },
                                onExtensionFailed = { ext ->
                                    extensionManager.setInstallationResult(ext.pkgName, false)
                                },
                                onProgress = { completed, total ->
                                    notifier.showProgressNotification(completed, total)
                                },
                            )
                    }
                job?.join()
            }
        } finally {
            activeInstalls.forEach { extensionManager.cleanUpInstallation(it) }
            activeInstalls.clear()
            val hasChain =
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    WorkManager.getInstance(context).getWorkInfosByTag(TAG).get().any {
                        it.state == WorkInfo.State.BLOCKED
                    }
                }
            if (!hasChain) {
                extensionManager.emitToInstaller("Finished", (InstallStep.Installed to null))
            }
            if (instance?.get() == this) {
                instance = null
            }
            if (!hasChain) {
                context.notificationManager.cancel(Notifications.ID_EXTENSION_PROGRESS)
            }
        }

        if (showUpdatedNotification && batchResult.succeeded.isNotEmpty()) {
            notifier.showUpdatedNotification(batchResult.succeeded, preferences.hideNotificationContent())
        }
        if (reRunUpdateCheck || batchResult.succeeded.size != list.size) {
            ExtensionUpdateJob.runJobAgain(context, NetworkType.CONNECTED, false)
        }

        return Result.success()
    }

    internal data class BatchInstallResult(
        val succeeded: List<ExtensionManager.ExtensionInfo>,
        val failed: List<ExtensionManager.ExtensionInfo>,
    )

    companion object {
        private const val TAG = "ExtensionInstaller"

        /**
         * Key that defines what should be updated.
         */
        const val KEY_EXTENSION = "extension"
        const val KEY_SHOW_UPDATED = "show_updated"

        private var instance: WeakReference<ExtensionInstallerJob>? = null

        internal suspend fun runBatchInstalls(
            extensions: List<ExtensionManager.ExtensionInfo>,
            activeInstalls: MutableList<String>,
            isStopped: () -> Boolean,
            installExtension: suspend (ExtensionManager.ExtensionInfo) -> Flow<ExtensionIntallInfo>,
            onExtensionInstalled: (ExtensionManager.ExtensionInfo) -> Unit,
            onExtensionFailed: (ExtensionManager.ExtensionInfo) -> Unit,
            onProgress: (completed: Int, total: Int) -> Unit,
            perExtensionTimeoutMs: Long = 10 * 60_000L,
        ): BatchInstallResult {
            val succeeded = mutableListOf<ExtensionManager.ExtensionInfo>()
            val failed = mutableListOf<ExtensionManager.ExtensionInfo>()
            var processedCount = 0

            for (extension in extensions) {
                if (isStopped()) {
                    break
                }

                var terminalStep: InstallStep? = null
                try {
                    val completed = withTimeoutOrNull(perExtensionTimeoutMs) {
                        installExtension(extension).collect { info ->
                            if (terminalStep == null && info.first.isCompleted()) {
                                terminalStep = info.first
                            }
                        }
                        true
                    }
                    if (completed == null && terminalStep == null) {
                        Timber.w("Extension batch item timed out: ${extension.pkgName}")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Failed to update extension ${extension.pkgName}")
                    terminalStep = InstallStep.Error
                    onExtensionFailed(extension)
                }

                activeInstalls.remove(extension.pkgName)
                processedCount++
                if (terminalStep == InstallStep.Installed) {
                    succeeded.add(extension)
                    onExtensionInstalled(extension)
                } else {
                    failed.add(extension)
                    if (terminalStep == null) {
                        onExtensionFailed(extension)
                    }
                }
                onProgress(processedCount, extensions.size)
            }

            return BatchInstallResult(succeeded = succeeded, failed = failed)
        }

        fun start(
            context: Context,
            extensions: List<Extension.Available>,
            showUpdatedExtension: Int = -1,
        ) {
            startJob(context, extensions.map(ExtensionManager::ExtensionInfo), showUpdatedExtension)
        }

        fun startJob(
            context: Context,
            info: List<ExtensionManager.ExtensionInfo>,
            showUpdatedExtension: Int = -1,
        ) {
            if (info.isEmpty()) return
            // chunked to satisfy input limits
            val requests =
                info.chunked(32).map {
                    OneTimeWorkRequestBuilder<ExtensionInstallerJob>()
                        .addTag(TAG)
                        .setInputData(
                            workDataOf(
                                KEY_EXTENSION to Json.encodeToString(it.toTypedArray()),
                                KEY_SHOW_UPDATED to showUpdatedExtension,
                            ),
                        ).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        .build()
                }
            var workContinuation =
                WorkManager
                    .getInstance(context)
                    .beginUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, requests.first())
            for (i in 1 until requests.size) {
                workContinuation = workContinuation.then(requests[i])
            }
            workContinuation.enqueue()
        }

        fun activeInstalls(): List<String>? = instance?.get()?.activeInstalls?.toList()

        fun removeActiveInstall(pkgName: String) = instance?.get()?.activeInstalls?.remove(pkgName)

        fun stop(context: Context) {
            instance?.get()?.job?.cancel()
            WorkManager.getInstance(context).cancelAllWorkByTag(TAG)
        }

        fun isRunning(context: Context) = WorkManager.getInstance(context).jobIsRunning(TAG)
    }
}

