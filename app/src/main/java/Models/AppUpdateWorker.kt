package Models

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.matinvpn.MainActivity
import com.example.matinvpn.R
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Performs periodic release checks when the app UI is not running. */
class AppUpdateWorker : JobService() {
    @Volatile
    private var runningJob: Future<*>? = null

    override fun onStartJob(parameters: JobParameters): Boolean {
        runningJob = executor.submit {
            var retry = false
            try {
                if (!AppUpdateRepository.isCheckDue(this)) return@submit
                val update = AppUpdateRepository.checkLatest(this)
                if (update != null && !AppUpdateRepository.notificationSent(this, update.version)) {
                    if (showUpdateNotification(update)) {
                        AppUpdateRepository.markNotificationSent(this, update.version)
                    }
                }
            } catch (error: Exception) {
                TelemetryReportRepository.recordError(this, error)
                Log.e("APP_UPDATE", "Background GitHub update check failed", error)
                retry = true
            } finally {
                jobFinished(parameters, retry)
            }
        }
        return true
    }

    private fun showUpdateNotification(update: RequiredAppUpdate): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "بروزرسانی MATIN VPN",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "اعلان نسخه‌های جدید و اجباری MATIN VPN"
                }
            )
        }

        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            UPDATE_NOTIFICATION_ID,
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("بروزرسانی MATIN VPN موجود است")
            .setContentText("برای ادامهٔ اتصال، نسخهٔ ${update.version} را نصب کنید.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "نسخهٔ ${update.version} منتشر شده است. اگر بروزرسانی نکنید، اتصال به سرورها غیرفعال می‌شود."
                )
            )
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        return try {
            manager.notify(UPDATE_NOTIFICATION_ID, notification)
            true
        } catch (error: SecurityException) {
            Log.w("APP_UPDATE", "Notification permission is unavailable", error)
            false
        }
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        runningJob?.cancel(true)
        runningJob = null
        return true
    }

    override fun onDestroy() {
        runningJob?.cancel(true)
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 5308
        private const val UPDATE_NOTIFICATION_ID = 5308
        private const val CHANNEL_ID = "matin_app_updates"
        private const val RECHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private val executor = Executors.newSingleThreadExecutor()

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: run {
                Log.e("APP_UPDATE", "JobScheduler is unavailable")
                return
            }
            val request = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, AppUpdateWorker::class.java)
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(RECHECK_INTERVAL_MS)
                .build()
            val result = scheduler.schedule(request)
            if (result != JobScheduler.RESULT_SUCCESS) {
                Log.e("APP_UPDATE", "Could not schedule periodic update check")
            }
        }
    }
}
