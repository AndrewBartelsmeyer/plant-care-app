package app.plantcare

import android.content.Context
import android.content.SharedPreferences
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID
import java.util.concurrent.TimeUnit

/** What Settings shows about backups. */
data class BackupStatus(
    val googleOn: Boolean = false,
    val includePhotos: Boolean = true,
    /** Epoch milliseconds, or null for never. */
    val lastGoogle: Long? = null,
    val lastFile: Long? = null,
    val error: String? = null,
)

/** Remembers backup settings and runs the automatic Google backup after changes. */
class BackupManager private constructor(private val context: Context) {
    // Not included in Android's own backup: a new phone must not think it made the Google backup.
    private val prefs = context.getSharedPreferences("google_backup", Context.MODE_PRIVATE)
    val installId: String = prefs.getString(INSTALL, null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString(INSTALL, it).apply() }
    val photos = PhotoStore(context)
    val google = GoogleBackup(photos, installId)

    private val _status = MutableStateFlow(load())
    val status: StateFlow<BackupStatus> = _status.asStateFlow()

    private fun load() = BackupStatus(
        googleOn = prefs.getBoolean(ON, false),
        includePhotos = prefs.getBoolean(PHOTOS, true),
        lastGoogle = prefs.getLong(LAST_GOOGLE, 0).takeIf { it > 0 },
        lastFile = prefs.getLong(LAST_FILE, 0).takeIf { it > 0 },
        error = prefs.getString(ERROR, null),
    )

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        _status.value = load()
    }

    fun setGoogleOn(on: Boolean) {
        edit { putBoolean(ON, on); remove(ERROR) }
        if (!on) WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    fun setIncludePhotos(on: Boolean) { edit { putBoolean(PHOTOS, on) }; changed() }
    fun fileSaved() = edit { putLong(LAST_FILE, System.currentTimeMillis()) }
    fun failed(message: String) = edit { putString(ERROR, message) }

    /** Call after any change to the plants. Waits briefly so a burst of taps makes one backup. */
    fun changed() {
        if (!status.value.googleOn) return
        val work = OneTimeWorkRequestBuilder<BackupWorker>()
            .setInitialDelay(20, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, work)
    }

    suspend fun backUp(tokens: TokenProvider, takeOver: Boolean = false) {
        google.backUp(tokens, PlantDatabase.get(context).plants().all(), status.value.includePhotos, takeOver)
        edit { putLong(LAST_GOOGLE, System.currentTimeMillis()); remove(ERROR) }
    }

    companion object {
        private const val INSTALL = "install_id"
        private const val ON = "on"
        private const val PHOTOS = "photos"
        private const val LAST_GOOGLE = "last_google"
        private const val LAST_FILE = "last_file"
        private const val ERROR = "error"
        private const val WORK = "google-backup"
        @Volatile private var instance: BackupManager? = null

        fun get(context: Context): BackupManager = instance ?: synchronized(this) {
            instance ?: BackupManager(context.applicationContext).also { instance = it }
        }
    }
}

/** Backs up in the background, once there's a connection. */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manager = BackupManager.get(applicationContext)
        if (!manager.status.value.googleOn) return Result.success()
        return try {
            manager.backUp(::token)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: NeedsAttentionException) {
            manager.failed(e.message!!)
            Result.failure()
        } catch (e: Exception) {
            if (runAttemptCount < 4) Result.retry()
            else { manager.failed("The last automatic backup failed: ${e.message ?: e}"); Result.failure() }
        }
    }

    /** A token without showing anything; only works after the user has allowed access once. */
    private suspend fun token(forceRefresh: Boolean): String {
        val result = Identity.getAuthorizationClient(applicationContext).authorize(GoogleAuth.request()).await()
        return result.accessToken?.takeUnless { result.hasResolution() }
            ?: throw NeedsAttentionException("Google needs you to sign in again. Open Settings and tap Back up now.")
    }
}
