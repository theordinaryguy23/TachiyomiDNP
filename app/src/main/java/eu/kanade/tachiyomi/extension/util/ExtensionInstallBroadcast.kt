package eu.kanade.tachiyomi.extension.util

import eu.kanade.tachiyomi.BuildConfig
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.util.ExtensionInstallBroadcast.Companion.PACKAGE_INSTALLED_ACTION
import eu.kanade.tachiyomi.extension.util.ExtensionInstallBroadcast.Companion.createAndCommitSession
import eu.kanade.tachiyomi.extension.util.ExtensionInstallBroadcast.Companion.packageInstallStep
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.activityOptionsBackgroundOptions
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import uy.kohesive.injekt.injectLazy

/**
 * Broadcast used to install extensions, that receives callbacks from package installer.
 */
class ExtensionInstallBroadcast : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (BuildConfig.IS_PREVIEW) return
        if (PACKAGE_INSTALLED_ACTION == intent.action) {
            packageInstallStep(context, intent)
            return
        }

        val downloadId = intent.extras?.getLong(ExtensionInstaller.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
        val pkgName = intent.getStringExtra(ExtensionInstaller.EXTRA_PKG_NAME)
        val uri = intent.data
        if (uri == null || (downloadId == -1L && pkgName == null)) {
            reportInstallFailure(pkgName, downloadId)
            return
        }

        val pendingResult = goAsync()
        launchIO {
            try {
                createAndCommitSession(
                    context = context,
                    uri = uri,
                    downloadId = downloadId,
                    pkgName = pkgName,
                    useActivityCallback = false,
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val INSTALL_REQUEST_CODE = 500
        const val EXTRA_SESSION_ID = "ExtensionInstaller.extra.SESSION_ID"
        const val PACKAGE_INSTALLED_ACTION =
            "eu.kanade.tachiyomi.SESSION_API_PACKAGE_INSTALLED"

        internal fun reportInstallFailure(
            pkgName: String?,
            downloadId: Long,
        ) {
            val extensionManager: ExtensionManager by injectLazy()
            if (downloadId != -1L && extensionManager.isActiveInstall(downloadId, pkgName)) {
                extensionManager.setInstallationResult(downloadId, false)
            }
        }

        internal suspend fun createAndCommitSession(
            context: Context,
            uri: Uri,
            downloadId: Long,
            pkgName: String?,
            useActivityCallback: Boolean,
        ) {
            check(!BuildConfig.IS_PREVIEW) { "Shared extension install is disabled in Preview" }
            val packageInstaller = context.packageManager.packageInstaller
            val extensionManager: ExtensionManager by injectLazy()
            if (!extensionManager.isActiveInstall(downloadId, pkgName)) return
            var sessionId: Int? = null
            try {
                withContext(Dispatchers.IO) {
                    val data = context.contentResolver.openInputStream(uri)
                        ?: UniFile.fromUri(context, uri).openInputStream()
                        ?: throw IllegalStateException("Failed to open extension APK")
                    data.use { input ->
                        val params = SessionParams(SessionParams.MODE_FULL_INSTALL)
                        if (!pkgName.isNullOrEmpty()) params.setAppPackageName(pkgName)
                        params.setInstallReason(PackageManager.INSTALL_REASON_USER)
                        // Only request an OS-authorized unattended update for existing packages
                        // installed by this app; PackageInstaller always decides whether approval is needed.
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !useActivityCallback) {
                            params.setRequireUserAction(USER_ACTION_NOT_REQUIRED)
                        }
                        val createdSessionId = packageInstaller.createSession(params)
                        sessionId = createdSessionId
                        check(extensionManager.registerInstallSession(downloadId, createdSessionId)) {
                            "Extension install operation is no longer active"
                        }
                        packageInstaller.openSession(createdSessionId).use { session ->
                            session.openWrite("package", 0, -1).use { packageInSession ->
                                input.copyTo(packageInSession)
                                session.fsync(packageInSession)
                            }

                            val callbackTarget =
                                if (useActivityCallback) {
                                    ExtensionInstallActivity::class.java
                                } else {
                                    ExtensionInstallBroadcast::class.java
                                }
                            val newIntent =
                                Intent(context, callbackTarget)
                                    .setAction(PACKAGE_INSTALLED_ACTION)
                                    .putExtra(ExtensionInstaller.EXTRA_DOWNLOAD_ID, downloadId)
                                    .putExtra(EXTRA_SESSION_ID, createdSessionId)
                                    .apply {
                                        if (pkgName != null) {
                                            putExtra(ExtensionInstaller.EXTRA_PKG_NAME, pkgName)
                                        }
                                    }

                            val mutableFlag =
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    PendingIntent.FLAG_MUTABLE
                                } else {
                                    0
                                }
                            val pendingIntent =
                                if (useActivityCallback) {
                                    PendingIntent.getActivity(
                                        context,
                                        createdSessionId,
                                        newIntent,
                                        PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
                                        activityOptionsBackgroundOptions()?.toBundle(),
                                    )
                                } else {
                                    PendingIntent.getBroadcast(
                                        context,
                                        createdSessionId,
                                        newIntent,
                                        PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
                                    )
                                }

                            currentCoroutineContext().ensureActive()
                            check(extensionManager.isActiveInstallSession(downloadId, pkgName, createdSessionId)) {
                                "Extension install operation cancelled before commit"
                            }
                            session.commit(pendingIntent.intentSender)
                        }
                    }
                }
            } catch (error: Exception) {
                Timber.e(error, "Failed to create/commit install session for pkg=$pkgName downloadId=$downloadId")
                sessionId?.let { id ->
                    try {
                        packageInstaller.abandonSession(id)
                    } catch (_: Exception) {
                    }
                }
                if (error is CancellationException) throw error
                reportInstallFailure(pkgName, downloadId)
                withContext(Dispatchers.Main) {
                    context.toast(error.message)
                }
            }
        }

        fun packageInstallStep(
            context: Context,
            intent: Intent,
        ) {
            val extras = intent.extras ?: return
            if (PACKAGE_INSTALLED_ACTION == intent.action) {
                val downloadId = extras.getLong(ExtensionInstaller.EXTRA_DOWNLOAD_ID, -1L)
                val pkgName = extras.getString(ExtensionInstaller.EXTRA_PKG_NAME)
                val sessionId = extras.getInt(EXTRA_SESSION_ID, -1)
                val extensionManager: ExtensionManager by injectLazy()
                // Ignore late or duplicated callbacks from previous attempts and process restarts.
                if (!extensionManager.isActiveInstallSession(downloadId, pkgName, sessionId)) return
                fun setResult(success: Boolean) {
                    extensionManager.reportInstallSessionResult(downloadId, sessionId, success)
                }
                when (val status = extras.getInt(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        if (!extensionManager.claimInstallConfirmation(downloadId, sessionId)) return
                        val confirmIntent =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                extras.getParcelable(Intent.EXTRA_INTENT, Intent::class.java)
                            } else {
                                @Suppress("DEPRECATION")
                                extras.getParcelable(Intent.EXTRA_INTENT)
                            }
                        if (confirmIntent == null) {
                            Timber.e("STATUS_PENDING_USER_ACTION received with null confirmIntent for pkg=$pkgName")
                            if (sessionId != -1) {
                                try {
                                    context.packageManager.packageInstaller.abandonSession(sessionId)
                                } catch (_: Exception) {
                                }
                            }
                            setResult(false)
                            return
                        }
                        try {
                            if (context is Activity) {
                                context.startActivity(confirmIntent)
                            } else {
                                context.startActivity(confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to start install confirmation activity for pkg=$pkgName")
                            if (sessionId != -1) {
                                try {
                                    context.packageManager.packageInstaller.abandonSession(sessionId)
                                } catch (_: Exception) {
                                }
                            }
                            setResult(false)
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        setResult(true)
                    }
                    PackageInstaller.STATUS_FAILURE,
                    PackageInstaller.STATUS_FAILURE_ABORTED,
                    PackageInstaller.STATUS_FAILURE_BLOCKED,
                    PackageInstaller.STATUS_FAILURE_CONFLICT,
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
                    PackageInstaller.STATUS_FAILURE_INVALID,
                    PackageInstaller.STATUS_FAILURE_STORAGE,
                    -> {
                        setResult(false)
                        if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                            if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
                                context.toast(R.string.extension_must_reinstall, Toast.LENGTH_LONG)
                            } else if (DeviceUtil.isMiui) {
                                context.toast(R.string.extensions_miui_warning, Toast.LENGTH_LONG)
                            } else if (DeviceUtil.isHyperOS) {
                                // HyperOS blocks PackageInstaller sessions for non-system apps.
                                // Prompt user to use Shizuku or disable HyperOS app verification.
                                context.toast(R.string.extensions_hyperos_warning, Toast.LENGTH_LONG)
                            } else {
                                context.toast(R.string.could_not_install_extension)
                            }
                        }
                    }
                    else -> {
                        setResult(false)
                    }
                }
            }
        }
    }
}

/**
 * Activity used to install extensions, that receives callbacks from package installer.
 * Used when we need to prompt the user to install multiple apps
 */
class ExtensionInstallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PACKAGE_INSTALLED_ACTION == intent.action) {
            packageInstallStep(this, intent)
            finish()
            return
        }

        val downloadId = intent.extras?.getLong(ExtensionInstaller.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
        val pkgName = intent.getStringExtra(ExtensionInstaller.EXTRA_PKG_NAME)
        val uri = intent.data
        if (uri == null || (downloadId == -1L && pkgName == null)) {
            ExtensionInstallBroadcast.reportInstallFailure(pkgName, downloadId)
            finish()
            return
        }

        val appContext = applicationContext
        launchIO {
            createAndCommitSession(
                context = appContext,
                uri = uri,
                downloadId = downloadId,
                pkgName = pkgName,
                useActivityCallback = true,
            )
        }
        finish()
    }
}

