package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.BuildConfig
import android.content.Context
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import timber.log.Timber

/**
 * Manages Google Sign-In and Firebase authentication for history sync.
 */
class GoogleAuthManager(private val context: Context) {

    companion object {
        private const val RC_SIGN_IN = 9001
    }

    private val firebaseAuth: FirebaseAuth? by lazy {
        try {
            if (BuildConfig.IS_PREVIEW) null else FirebaseAuth.getInstance()
        } catch (e: Exception) {
            Timber.w(e, "FirebaseAuth is unavailable")
            null
        }
    }

    private val googleSignInClient: GoogleSignInClient by lazy {
        check(!BuildConfig.IS_PREVIEW) { "Account sign-in is disabled in Preview" }
        val gsoBuilder = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()

        val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (resId != 0) {
            val webClientId = context.getString(resId)
            gsoBuilder.requestIdToken(webClientId)
        } else {
            Timber.e("default_web_client_id resource not found; configure google-services.json to enable Google Sign-In.")
            throw IllegalStateException("Google Sign-In is not configured (missing default_web_client_id)")
        }

        GoogleSignIn.getClient(context, gsoBuilder.build())
    }

    /**
     * Returns the current Firebase user, or null if not signed in.
     */
    fun getCurrentUser(): FirebaseUser? = try {
        firebaseAuth?.currentUser
    } catch (e: Exception) {
        Timber.w(e, "Failed to get current FirebaseUser")
        null
    }

    /**
     * Returns the Google Sign-In account, or null if not signed in.
     */
    fun getGoogleAccount(): GoogleSignInAccount? =
        try {
            if (BuildConfig.IS_PREVIEW) null else GoogleSignIn.getLastSignedInAccount(context)
        } catch (e: Exception) {
            null
        }

    /**
     * Checks if the user is signed in via Google.
     */
    fun isSignedIn(): Boolean = getCurrentUser() != null

    /**
     * Gets the user ID for Firestore. Returns null if not signed in.
     */
    fun getUserId(): String? = getCurrentUser()?.uid

    /**
     * Signs in with a Google account and links to Firebase Auth.
     * @return Result with the FirebaseUser on success, or exception on failure.
     */
    suspend fun signInWithGoogle(account: GoogleSignInAccount): Result<FirebaseUser> {
        return try {
            val auth = firebaseAuth ?: return Result.failure(IllegalStateException("FirebaseAuth is unavailable"))
            val credential = GoogleAuthProvider.getCredential(account.idToken, null)
            val authResult = auth.signInWithCredential(credential).await()
            val user = authResult.user
            if (user != null) {
                Timber.d("Google sign-in successful: ${user.uid}")
                Result.success(user)
            } else {
                Timber.e("Google sign-in failed: user is null")
                Result.failure(Exception("Sign-in failed: user is null"))
            }
        } catch (e: Exception) {
            Timber.e(e, "Google sign-in failed")
            Result.failure(e)
        }
    }

    /**
     * Signs out from both Google and Firebase.
     */
    suspend fun signOut() {
        try {
            googleSignInClient.signOut().await()
        } catch (e: Exception) {
            Timber.e(e, "Google sign-out failed")
        }
        try {
            firebaseAuth?.signOut()
            Timber.d("Sign-out successful")
        } catch (e: Exception) {
            Timber.e(e, "Firebase sign-out failed")
        }
    }

    /**
     * Returns the Google Sign-In client intent for launching the sign-in flow.
     */
    fun getSignInIntent() = googleSignInClient.signInIntent

    /**
     * Returns the sign-in request code.
     */
    fun getSignInRequestCode() = RC_SIGN_IN

    /**
     * Returns a user-friendly display name for the signed-in user.
     */
    fun getDisplayName(): String? = getCurrentUser()?.displayName
        ?: getCurrentUser()?.email
        ?: getGoogleAccount()?.displayName
        ?: getGoogleAccount()?.email

    /**
     * Returns the user's profile photo URL, or null.
     */
    fun getPhotoUrl(): String? = getCurrentUser()?.photoUrl?.toString()
        ?: getGoogleAccount()?.photoUrl?.toString()
}
