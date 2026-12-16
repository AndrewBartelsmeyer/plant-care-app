package app.plantcare

import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/**
 * Gets a Google OAuth access token for the Sheets API using Google Identity Services'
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
            else deferred.completeExceptionally(SheetsException("Google sign-in was cancelled"))
        } catch (e: Exception) {
            deferred.completeExceptionally(SheetsException("Google sign-in was cancelled", e))
        }
    }

    override suspend fun accessToken(forceRefresh: Boolean): String = mutex.withLock {
        val now = System.currentTimeMillis()
        cached?.let { (token, expires) -> if (!forceRefresh && now < expires) return token }

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SHEETS_SCOPE), Scope(DRIVE_FILE_SCOPE)))
            .build()
        val result = client.authorize(request).await()
        val token = if (result.hasResolution()) {
            val deferred = CompletableDeferred<String>()
            pending = deferred
            launcher.launch(IntentSenderRequest.Builder(result.pendingIntent!!.intentSender).build())
            deferred.await()
        } else {
            result.accessToken ?: throw SheetsException("Google didn't return an access token")
        }
        // Google access tokens last an hour; refresh a bit early.
        cached = token to now + 45 * 60 * 1000
        token
    }

    companion object {
        const val SHEETS_SCOPE = "https://www.googleapis.com/auth/spreadsheets"
        /** Only files this app creates (the plant photos). */
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    }
}
