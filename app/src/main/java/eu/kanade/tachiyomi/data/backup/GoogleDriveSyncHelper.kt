package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.BuildConfig
import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Explicit Google Drive snapshot backup, not Firestore multi-device synchronization. */
object GoogleDriveSyncHelper {
    private const val DRIVE_SCOPE = "oauth2:https://www.googleapis.com/auth/drive.appdata"
    private val operationMutex = Mutex()

    private fun preferences(): PreferencesHelper = Injekt.get()

    fun isLoggedIn(context: Context): Boolean = !BuildConfig.IS_PREVIEW && preferences().googleSyncAccount().get().isNotEmpty()

    fun isAutoSyncEnabled(context: Context): Boolean = isLoggedIn(context) && preferences().googleSyncEnabled().get()

    internal fun accountKey(): String? = if (BuildConfig.IS_PREVIEW) null else preferences().googleSyncAccount().get()
        .takeIf { it.isNotBlank() }
        ?.let(::fingerprint)

    private fun fingerprint(account: String): String =
        MessageDigest.getInstance("SHA-256").digest(account.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun getGoogleSignInClient(context: Context): GoogleSignInClient {
        check(!BuildConfig.IS_PREVIEW) { "Cloud backup is disabled in Preview" }
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope("https://www.googleapis.com/auth/drive.appdata"))
            .build()
        return GoogleSignIn.getClient(context, gso)
    }

    fun handleSignInResult(context: Context, data: Intent?): String? {
        if (BuildConfig.IS_PREVIEW) return null
        val task = GoogleSignIn.getSignedInAccountFromIntent(data)
        return try {
            val account = task.getResult(ApiException::class.java)
            val email = account?.email
            if (!email.isNullOrEmpty()) {
                val prefs = preferences()
                if (prefs.googleSyncAccount().get() != email) {
                    CloudBackupJob.cancel(context)
                    prefs.googleSyncLastTime().set(0L)
                }
                prefs.googleSyncAccount().set(email)
                prefs.googleSyncEnabled().set(true)
                CloudBackupJob.setupTask(context)
                email
            } else null
        } catch (e: Exception) {
            Timber.e("Google Sign-In failed")
            null
        }
    }

    fun signOut(context: Context, onComplete: () -> Unit) {
        // Locally revoke access and cancel queued operations immediately. Never
        // reuse a queued job for a different account after account switching.
        val prefs = preferences()
        prefs.googleSyncAccount().set("")
        prefs.googleSyncEnabled().set(false)
        prefs.googleSyncLastTime().set(0L)
        CloudBackupJob.cancel(context)
        getGoogleSignInClient(context).signOut().addOnCompleteListener { onComplete() }
    }

    suspend fun getAccessToken(context: Context, forceRefresh: Boolean = false): String =
        withContext(Dispatchers.IO) {
            check(!BuildConfig.IS_PREVIEW) { "Cloud backup is disabled in Preview" }
            val email = preferences().googleSyncAccount().get()
            check(email.isNotBlank()) { "Google account not linked" }
            val account = Account(email, "com.google")
            if (forceRefresh) GoogleAuthUtil.clearToken(context, GoogleAuthUtil.getToken(context, account, DRIVE_SCOPE))
            GoogleAuthUtil.getToken(context, account, DRIVE_SCOPE)
        }

    private fun driveClient(context: Context, expectedKey: String): DriveBackupClient {
        val email = preferences().googleSyncAccount().get()
        fun checkAccount() {
            check(email.isNotBlank() && fingerprint(email) == expectedKey && preferences().googleSyncAccount().get() == email) {
                "Google account changed; restart the backup or restore"
            }
        }
        checkAccount()
        val account = Account(email, "com.google")
        val client = Injekt.get<NetworkHelper>().secureClient
        return DriveBackupClient(client, tokenProvider = { rejectedToken ->
            withContext(Dispatchers.IO) {
                checkAccount()
                if (rejectedToken != null) GoogleAuthUtil.clearToken(context, rejectedToken)
                GoogleAuthUtil.getToken(context, account, DRIVE_SCOPE).also { checkAccount() }
            }
        }, checkAccount = ::checkAccount)
    }

    internal suspend fun uploadFullSnapshot(context: Context, expectedKey: String, stage: File) =
        withContext(Dispatchers.IO) {
            operationMutex.withLock {
                check(expectedKey == accountKey()) { "Google account changed" }
                currentCoroutineContext().ensureActive()
                // Do not accept caller-selected partial backups or mutate the last
                // cloud file. Rebuild from the current database with ALL flags.
                BackupOperationGate.database.withLock {
                    currentCoroutineContext().ensureActive()
                    BackupCreator(context).createBackup(Uri.fromFile(stage), BackupConst.BACKUP_ALL, false)
                }
                currentCoroutineContext().ensureActive()
                driveClient(context, expectedKey).createCompleteSnapshot(stage)
                currentCoroutineContext().ensureActive()
                check(expectedKey == accountKey()) { "Google account changed" }
                preferences().googleSyncLastTime().set(System.currentTimeMillis())
            }
        }

    internal suspend fun downloadSnapshot(context: Context, expectedKey: String, stage: File) =
        withContext(Dispatchers.IO) {
            operationMutex.withLock {
                val drive = driveClient(context, expectedKey)
                val file = drive.findLatest() ?: throw IOException("No complete cloud backup found")
                drive.download(file, stage)
                currentCoroutineContext().ensureActive()
                check(expectedKey == accountKey()) { "Google account changed" }
                BackupFileValidator().validate(context, Uri.fromFile(stage))
            }
        }
}
