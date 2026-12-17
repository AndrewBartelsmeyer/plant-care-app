package app.plantcare

import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/**
 * Gets a Google OAuth access token for the Google backup, using Google Identity Services'
 * AuthorizationClient. The first time, Android shows an account picker + consent screen;
 * after that tokens are issued silently.
 *
 * Must be created in Activity.onCreate (it registers an activity-result launcher).
 */
class GoogleAuth(private val activity: ComponentActivity) : TokenProvider {
    private val client = Identity.getAuthorizationClient(activity)
    private var pending: CompletableDeferred<String>? = null
    private val mutex = Mutex()
    private var cached: Pair<String, Long>? = null

    private val launcher = activity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val deferred = pending ?: return@registerForActivityResult
        pending = null
        try {
            val auth = client.getAuthorizationResultFromIntent(result.data)
            val token = auth.accessToken
            if (token != null) deferred.complete(token)
            else deferred.completeExceptionally(GoogleException("Google sign-in was cancelled"))
        } catch (e: Exception) {
            deferred.completeExceptionally(GoogleException("Google sign-in was cancelled", e))
        }
    }

    override suspend fun accessToken(forceRefresh: Boolean): String = mutex.withLock {
        val now = System.currentTimeMillis()
        cached?.let { (token, expires) -> if (!forceRefresh && now < expires) return token }

        val result = try {
            client.authorize(request()).await()
        } catch (e: ApiException) {
            throw GoogleException(explain(e), e)
        }
        val token = if (result.hasResolution()) {
            val deferred = CompletableDeferred<String>()
            pending = deferred
            launcher.launch(IntentSenderRequest.Builder(result.pendingIntent!!.intentSender).build())
            deferred.await()
        } else {
            result.accessToken ?: throw GoogleException("Google didn't return an access token")
        }
        // Google access tokens last an hour; refresh a bit early.
        cached = token to now + 45 * 60 * 1000
        token
    }

    companion object {
        /** Only files this app creates. Google classes this as non-sensitive, so no app review is needed. */
        private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"

        fun request(): AuthorizationRequest = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()

        private fun explain(e: ApiException) = when (e.statusCode) {
            CommonStatusCodes.DEVELOPER_ERROR, CommonStatusCodes.INTERNAL_ERROR ->
                "Google sign-in isn't set up for this copy of the app (code ${e.statusCode}). You can still save a backup file."
            CommonStatusCodes.NETWORK_ERROR -> "Couldn't reach Google. Check your connection."
            else -> "Google sign-in failed (code ${e.statusCode})."
        }
    }
}
