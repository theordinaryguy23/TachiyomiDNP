package eu.kanade.tachiyomi.extension

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller.Companion.EXTRA_DOWNLOAD_ID
import eu.kanade.tachiyomi.util.system.getUriSize
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import rikka.sui.Sui
import timber.log.Timber
import uy.kohesive.injekt.injectLazy
import java.io.BufferedReader
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ShizukuInstaller(
    private val context: Context,
    val finishedQueue: (ShizukuInstaller) -> Unit,
) {
    private val extensionManager: ExtensionManager by injectLazy()

    private var waitingInstall = AtomicReference<Entry>(null)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closed = AtomicBoolean(false)
    private val receivedEntry = AtomicBoolean(false)
    private val activeProcess = AtomicReference<Process?>(null)

    private val cancelReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                val downloadId = intent.getLongExtra(EXTRA_DOWNLOAD_ID, -1).takeIf { it >= 0 } ?: return
                cancelQueue(downloadId)
            }
        }

    data class Entry(
        val downloadId: Long,
        val pkgName: String,
        val uri: Uri,
    )

    private val queue = Collections.synchronizedList(mutableListOf<Entry>())

    private val shizukuDeadListener =
        Shizuku.OnBinderDeadListener {
            Timber.d("Shizuku was killed prematurely")
            finishedQueue(this)
        }

    fun isInQueue(pkgName: String): Boolean =
        synchronized(queue) { queue.any { it.pkgName == pkgName } } ||
            waitingInstall.get()?.pkgName == pkgName

    private val shizukuPermissionListener =
        object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(
                requestCode: Int,
                grantResult: Int,
            ) {
                if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        ready = true
                        checkQueue()
                    } else {
                        finishedQueue(this@ShizukuInstaller)
                    }
                    Shizuku.removeRequestPermissionResultListener(this)
                }
            }
        }

    @Volatile var ready = false

    init {
        require(Shizuku.pingBinder() && (context.isPackageInstalled(shizukuPkgName) || Sui.isSui())) {
            context.getString(R.string.ext_installer_shizuku_stopped)
        }
        Shizuku.addBinderDeadListener(shizukuDeadListener)
        ready =
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                true
            } else {
                Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
                false
            }
    }

    @Suppress("BlockingMethodInNonBlockingContext")
    fun processEntry(entry: Entry) {
        ioScope.launch {
            var sessionId: String? = null
            var success = false
            try {
                val size = context.getUriSize(entry.uri) ?: throw IllegalStateException()
                context.contentResolver.openInputStream(entry.uri)!!.use {
                    val createCommand =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            "pm install-create --user current -r -i ${context.packageName} -S $size"
                        } else {
                            "pm install-create -r -i ${context.packageName} -S $size"
                        }
                    val createResult = exec(createCommand)
                    check(createResult.resultCode == 0) { "Failed to create install session" }
                    sessionId = SESSION_ID_REGEX.find(createResult.out)?.value
                        ?: throw RuntimeException("Failed to create install session")

                    val writeResult = exec("pm install-write -S $size $sessionId base -", it)
                    if (writeResult.resultCode != 0) {
                        throw RuntimeException("Failed to write APK to session $sessionId")
                    }

                    val commitResult = exec("pm install-commit $sessionId")
                    if (commitResult.resultCode != 0) {
                        throw RuntimeException("Failed to commit install session $sessionId")
                    }

                    success = true
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to install extension ${entry.downloadId}")
            } finally {
                if (!success && sessionId != null) {
                    try {
                        // Best effort cleanup even if permission/binder/process disappeared.
                        exec("pm install-abandon $sessionId", cleanup = true)
                    } catch (e: Exception) {
                        Timber.w(e, "Could not abandon Shizuku install session")
                    }
                }
                completeEntry(entry, success)
            }
        }
    }

    /**
     * Checks the queue. The provided service will be stopped if the queue is empty.
     * Will not be run when not ready.
     *
     * @see ready
     */
    fun checkQueue() {
        if (!ready || closed.get()) return
        val next = synchronized(queue) {
            if (waitingInstall.get() != null) return
            queue.firstOrNull()?.also {
                waitingInstall.set(it)
                queue.removeAt(0)
            }
        }
        if (next != null) {
            processEntry(next)
        } else if (receivedEntry.get()) {
            // Permission may be granted synchronously before the caller enqueues its first APK.
            finishedQueue(this)
        }
    }

    private fun completeEntry(entry: Entry, succeeded: Boolean) {
        // A process from a cancelled operation cannot claim the next entry's result.
        if (waitingInstall.compareAndSet(entry, null)) {
            // Complete queue teardown before notifying the enclosing install mutex, otherwise
            // a new request could re-enter this instance while the old queue is being destroyed.
            checkQueue()
            extensionManager.setInstallationResult(entry.downloadId, succeeded)
        }
    }

    fun continueQueue(succeeded: Boolean) {
        waitingInstall.get()?.let { completeEntry(it, succeeded) }
    }

    fun addToQueue(downloadId: Long, pkgName: String, uri: Uri) {
        val added = synchronized(queue) {
            if (closed.get()) {
                false
            } else {
                receivedEntry.set(true)
                queue.add(Entry(downloadId, pkgName, uri))
            }
        }
        if (added) checkQueue() else extensionManager.setInstallationResult(downloadId, false)
    }

    private fun cancelQueue(downloadId: Long) = cancelDownload(downloadId)

    /** Cancels only the requested operation, including a process waiting on a dead binder. */
    fun cancelDownload(downloadId: Long) {
        val active = waitingInstall.get()
        if (active?.downloadId == downloadId) {
            // The enclosing ExtensionInstaller serializes all installs. Shut down the
            // process/queue rather than allowing the old command to run against a new request.
            finishedQueue(this)
            return
        }
        val removed = synchronized(queue) {
            queue.firstOrNull { it.downloadId == downloadId }?.also { queue.remove(it) }
        }
        if (removed != null) extensionManager.setInstallationResult(removed.downloadId, false)
        checkQueue()
    }

    fun cancelEntry(entry: Entry): Boolean = getActiveEntry() != entry

    fun getActiveEntry(): Entry? = waitingInstall.get()

    fun onDestroy() {
        if (!closed.compareAndSet(false, true)) return
        ready = false
        Shizuku.removeBinderDeadListener(shizukuDeadListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        try {
            activeProcess.getAndSet(null)?.destroy()
        } catch (_: Exception) {
        }
        ioScope.cancel()
        try {
            LocalBroadcastManager.getInstance(context).unregisterReceiver(cancelReceiver)
        } catch (_: Exception) {
        }
        val pending = synchronized(queue) { queue.toList().also { queue.clear() } }
        pending.forEach { extensionManager.setInstallationResult(it.downloadId, false) }
        waitingInstall.getAndSet(null)?.let { extensionManager.setInstallationResult(it.downloadId, false) }
    }

    private fun exec(
        command: String,
        stdin: InputStream? = null,
        cleanup: Boolean = false,
    ): ShellResult {
        check(cleanup || !closed.get()) { "Shizuku installer was cancelled" }
        @Suppress("DEPRECATION")
        val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
        if (!cleanup) activeProcess.set(process)
        try {
            check(cleanup || !closed.get()) { "Shizuku installer was cancelled" }
            if (stdin != null) {
                process.outputStream.use { stdin.copyTo(it) }
            }
            val output = process.inputStream.bufferedReader().use(BufferedReader::readText)
            val resultCode = process.waitFor()
            return ShellResult(resultCode, output)
        } finally {
            activeProcess.compareAndSet(process, null)
            try {
                process.destroy()
            } catch (_: Exception) {
            }
        }
    }

    private data class ShellResult(
        val resultCode: Int,
        val out: String,
    )

    companion object {
        const val shizukuPkgName = "moe.shizuku.privileged.api"
        const val downloadLink = "https://shizuku.rikka.app/download"
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 14045
        private val SESSION_ID_REGEX = Regex("(?<=\\[)[0-9]+(?=])")

        fun isShizukuRunning(): Boolean = Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }
}
