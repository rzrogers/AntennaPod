package de.danoeh.antennapod.wearos.sync

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.wearable.Wearable
import de.danoeh.antennapod.net.sync.wearinterface.PlusWear
import de.danoeh.antennapod.wearos.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

class WatchUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        WatchUpdate.receiveAndInstall(applicationContext)
        return Result.success()
    }
}

class WatchUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val result = goAsync()
        WatchUpdate.scope.launch {
            try {
                if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    WatchUpdate.clear(app)
                    WatchUpdate.sendVersion(app)
                } else {
                    WatchUpdate.onInstallStatus(app, intent)
                }
            } finally {
                result.finish()
            }
        }
    }
}

object WatchUpdate {
    private const val TAG = "WatchUpdate"
    private const val WORK = "plus_watch_update"
    private const val PREFS = "plus_watch_update"
    private const val KEY_OFFER = "offer"
    private const val PROGRESS_STEP = 5
    private const val TRANSFER_LIMIT_MILLIS = 10 * 60_000L

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    private val _confirmation = MutableStateFlow<Intent?>(null)
    val confirmation: StateFlow<Intent?> = _confirmation

    private val _installing = MutableStateFlow(false)
    val installing: StateFlow<Boolean> = _installing

    private fun directory(context: Context): File = File(context.filesDir, "watch_update").apply { mkdirs() }

    private fun stagedFile(context: Context): File = File(directory(context), "watch.apk")

    private fun offer(context: Context): JSONObject? {
        val json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_OFFER, null) ?: return null
        return try {
            JSONObject(json)
        } catch (e: JSONException) {
            Log.w(TAG, "Ignoring malformed offer", e)
            null
        }
    }

    private fun installedBuild(context: Context): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    fun isStaged(context: Context): Boolean =
        stagedFile(context).isFile && stagedBuild(context) > installedBuild(context)

    fun stagedBuild(context: Context): Int = offer(context)?.optInt("build") ?: 0

    fun clear(context: Context) {
        directory(context).deleteRecursively()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_OFFER).apply()
        _confirmation.value = null
        _installing.value = false
    }

    fun handle(context: Context, path: String, data: ByteArray): Boolean {
        val app = context.applicationContext
        when (path) {
            PlusWear.WATCH_APP_VERSION -> scope.launch { sendVersion(app) }
            PlusWear.WATCH_APP_OFFER -> {
                clear(app)
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_OFFER, String(data, Charsets.UTF_8))
                    .apply()
                val request = OneTimeWorkRequestBuilder<WatchUpdateWorker>()
                if (Build.VERSION.SDK_INT >= 31) {
                    request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                }
                WorkManager.getInstance(app).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request.build())
            }
            PlusWear.WATCH_APP_CANCEL -> {
                WorkManager.getInstance(app).cancelUniqueWork(WORK)
                clear(app)
            }
            else -> return false
        }
        return true
    }

    suspend fun sendVersion(context: Context) {
        val version = JSONObject()
            .put("build", installedBuild(context))
            .put("code", BuildConfig.PLUS_WATCH_CODE)
        WearMessageSender.sendToPhone(context, PlusWear.WATCH_APP_VERSION, version.toString().toByteArray())
    }

    private suspend fun sendStatus(context: Context, state: String, progress: Int = 0) {
        val status = JSONObject().put("state", state).put("progress", progress)
        WearMessageSender.sendToPhone(context, PlusWear.WATCH_APP_STATUS, status.toString().toByteArray())
    }

    private suspend fun fail(context: Context) {
        clear(context)
        sendStatus(context, PlusWear.APP_STATE_FAILED)
    }

    suspend fun receiveAndInstall(context: Context) = lock.withLock {
        val offer = offer(context) ?: return@withLock
        if (WatchPlayback.active.value) {
            clear(context)
            sendStatus(context, PlusWear.APP_STATE_BUSY)
            return@withLock
        }
        WatchFiles.background?.cancel()
        val received = try {
            withContext(Dispatchers.IO) { receive(context, offer) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Getting the update failed", e)
            false
        }
        if (received) {
            install(context)
        } else {
            fail(context)
        }
    }

    private suspend fun receive(context: Context, offer: JSONObject): Boolean {
        val size = offer.optLong("size")
        val part = File(directory(context), "watch.apk.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val node = Wearable.getNodeClient(context).connectedNodes.await().let { nodes ->
            nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
        } ?: return false
        val client = Wearable.getChannelClient(context)
        val channel = client.openChannel(node.id, PlusWear.WATCH_APP_CHANNEL).await()
        val limit = scope.launch {
            delay(TRANSFER_LIMIT_MILLIS)
            client.close(channel)
        }
        try {
            client.getInputStream(channel).await().use { input ->
                FileOutputStream(part).use { out ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    var reported = -PROGRESS_STEP
                    while (total < size) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) {
                            break
                        }
                        out.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        total += count
                        val percent = (total * 100 / size).toInt()
                        if (percent >= reported + PROGRESS_STEP) {
                            reported = percent
                            sendStatus(context, PlusWear.APP_STATE_RECEIVING, percent)
                        }
                    }
                }
            }
        } finally {
            limit.cancel()
            client.close(channel)
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (part.length() != size || !hash.equals(offer.optString("sha256"), ignoreCase = true)) {
            Log.w(TAG, "The update did not arrive whole: ${part.length()} of $size bytes")
            return false
        }
        val info = context.packageManager.getPackageArchiveInfo(part.path, 0)
        if (info == null || info.packageName != context.packageName ||
            PackageInfoCompat.getLongVersionCode(info) <= installedBuild(context)
        ) {
            Log.w(TAG, "The file is not a newer version of this app")
            return false
        }
        return part.renameTo(stagedFile(context))
    }

    suspend fun install(context: Context) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            sendStatus(context, PlusWear.APP_STATE_PERMISSION)
            return
        }
        if (WatchPlayback.active.value) {
            clear(context)
            sendStatus(context, PlusWear.APP_STATE_BUSY)
            return
        }
        _confirmation.value = null
        _installing.value = true
        sendStatus(context, PlusWear.APP_STATE_INSTALLING)
        try {
            withContext(Dispatchers.IO) { commit(context) }
        } catch (e: IOException) {
            Log.w(TAG, "Could not start the installation", e)
            fail(context)
        } catch (e: RuntimeException) {
            if (e is CancellationException) {
                throw e
            }
            Log.w(TAG, "Could not start the installation", e)
            fail(context)
        }
    }

    private fun commit(context: Context) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { installer.abandonSession(it.sessionId) }
        val file = stagedFile(context)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(file.length())
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("watch.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val callback = PendingIntent.getBroadcast(
                context,
                sessionId,
                Intent(context, WatchUpdateReceiver::class.java),
                flags
            )
            session.commit(callback.intentSender)
        }
    }

    suspend fun onInstallStatus(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.d(TAG, "Install status $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                _installing.value = false
                _confirmation.value = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                sendStatus(context, PlusWear.APP_STATE_CONFIRM)
            }
            PackageInstaller.STATUS_SUCCESS -> Log.d(TAG, "Installed")
            else -> if (_installing.value || _confirmation.value != null) {
                fail(context)
            }
        }
    }
}
