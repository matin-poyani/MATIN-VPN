package Models

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.example.matinvpn.BuildConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Sends queued anonymous telemetry on a network-capable background job. */
class TelemetryReportWorker : JobService() {
    private val executor = Executors.newSingleThreadExecutor()
    private val runningJobs = ConcurrentHashMap<Int, Future<*>>()

    override fun onStartJob(parameters: JobParameters): Boolean {
        runningJobs[parameters.jobId] = executor.submit {
            var retry = false
            try {
                if (BuildConfig.VPN_REPORT_API_URL.isNotBlank()) {
                    retry = !TelemetryReportRepository.uploadPending(
                        this,
                        BuildConfig.VPN_REPORT_API_URL
                    )
                }
            } catch (error: Exception) {
                Log.w("APP_TELEMETRY", "Background upload failed: ${error.javaClass.simpleName}")
                retry = true
            } finally {
                runningJobs.remove(parameters.jobId)
                jobFinished(parameters, retry)
            }
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        runningJobs.remove(parameters.jobId)?.cancel(true)
        return true
    }

    override fun onDestroy() {
        runningJobs.values.forEach { it.cancel(true) }
        runningJobs.clear()
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val IMMEDIATE_JOB_ID = 5310
        private const val PERIODIC_JOB_ID = 5311
        private const val SIX_HOURS_MS = 6 * 60 * 60 * 1000L

        /** Schedules one prompt upload and a periodic retry, or cancels both when disabled. */
        fun schedule(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            scheduler.cancel(IMMEDIATE_JOB_ID)
            scheduler.cancel(PERIODIC_JOB_ID)
            if (!enabled || BuildConfig.VPN_REPORT_API_URL.isBlank()) return

            val component = ComponentName(context, TelemetryReportWorker::class.java)
            scheduler.schedule(
                JobInfo.Builder(IMMEDIATE_JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setOverrideDeadline(10_000)
                    .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build()
            )
            scheduler.schedule(
                JobInfo.Builder(PERIODIC_JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(SIX_HOURS_MS)
                    .build()
            )
        }
    }
}
