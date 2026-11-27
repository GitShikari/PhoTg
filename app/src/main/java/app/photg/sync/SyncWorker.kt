package app.photg.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.photg.data.Prefs
import java.util.concurrent.TimeUnit

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        try { setForeground(foregroundInfo("Starting sync…")) } catch (_: Exception) { }
        val res = SyncEngine.run(applicationContext, inputData.getBoolean(KEY_REINDEX, false)) { msg ->
            runCatching { setForegroundAsync(foregroundInfo(msg)) }
        }
        // Re-arm the "new media" observer so auto-sync keeps working.
        if (inputData.getBoolean(KEY_OBSERVER, false)) SyncScheduler.armObserver(applicationContext)
        return if (res.isSuccess) Result.success() else Result.retry()
    }

    override suspend fun getForegroundInfo() = foregroundInfo("Syncing…")

    private fun foregroundInfo(text: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sync", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("PhoTg sync")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(42, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val CHANNEL = "sync"
        const val KEY_REINDEX = "reindex"
        const val KEY_OBSERVER = "observer"
    }
}

object SyncScheduler {
    private const val PERIODIC = "photg-periodic"
    private const val OBSERVER = "photg-observer"
    private const val NOW = "photg-now"

    private fun constraints(ctx: Context, manual: Boolean = false) = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .setRequiresCharging(!manual && Prefs.get(ctx).requireCharging)
        .build()

    /** Applies the user's settings: periodic sync + optional new-media observer. */
    fun apply(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (Prefs.get(ctx).chatId.value == 0L) {
            wm.cancelUniqueWork(PERIODIC); wm.cancelUniqueWork(OBSERVER); return
        }
        wm.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints(ctx))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .build(),
        )
        if (Prefs.get(ctx).autoSync) armObserver(ctx, ExistingWorkPolicy.REPLACE)
        else wm.cancelUniqueWork(OBSERVER)
    }

    /** One-shot job that fires when new photos/videos appear in MediaStore. */
    fun armObserver(ctx: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        if (!Prefs.get(ctx).autoSync || Prefs.get(ctx).chatId.value == 0L) return
        val c = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresCharging(Prefs.get(ctx).requireCharging)
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            OBSERVER, policy,
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(c)
                .setInputData(workDataOf(SyncWorker.KEY_OBSERVER to true))
                .build(),
        )
    }

    /** User-initiated sync; ignores the charging requirement. */
    fun syncNow(ctx: Context, reindex: Boolean = false) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            NOW, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints(ctx, manual = true))
                .setInputData(workDataOf(SyncWorker.KEY_REINDEX to reindex))
                .build(),
        )
    }

    fun cancelAll(ctx: Context) = WorkManager.getInstance(ctx).cancelAllWork()
}
