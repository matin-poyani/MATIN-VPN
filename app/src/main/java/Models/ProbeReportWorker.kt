package Models

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.example.matinvpn.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Periodically tests a small candidate set and uploads reports when sharing is enabled. */
class ProbeReportWorker : JobService() {
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var runningJob: Future<*>? = null

    override fun onStartJob(parameters: JobParameters): Boolean {
        runningJob = executor.submit {
            var retry = false
            try {
                if (!ProbeReportRepository.sharingEnabled(this) ||
                    BuildConfig.VPN_REPORT_API_URL.isBlank()
                ) {
                    return@submit
                }

                runBlocking(Dispatchers.IO) {
                    var servers = SubscriptionManager.fetchServers(
                        BuildConfig.VPN_VERIFIED_SUBSCRIPTION_URL
                    )
                    if (servers.isEmpty()) {
                        servers = SubscriptionManager.fetchServers(BuildConfig.VPN_SUBSCRIPTION_URL)
                    }
                    val candidates = servers
                        .distinctBy { SubscriptionManager.configIdentity(it.configLink) }
                        .filter { XrayConfigBuilder.endpoint(it.configLink) != null }
                        .take(4)
                    if (candidates.isEmpty()) {
                        retry = true
                        return@runBlocking
                    }

                    for (server in candidates) {
                        if (Thread.currentThread().isInterrupted) {
                            retry = true
                            return@runBlocking
                        }
                        XrayDiagnostics.testConfig(this@ProbeReportWorker, server.configLink, "background")
                    }
                    retry = !ProbeReportRepository.uploadPending(
                        this@ProbeReportWorker,
                        BuildConfig.VPN_REPORT_API_URL
                    )
                }
            } catch (error: Exception) {
                Log.w("VPN_REPORT", "Background report scan failed cause=${error.javaClass.simpleName}")
                retry = true
            } finally {
                jobFinished(parameters, retry)
            }
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        runningJob?.cancel(true)
        runningJob = null
        return true
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 5307
        private const val SIX_HOURS_MS = 6 * 60 * 60 * 1000L

        fun schedule(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!enabled) {
                scheduler.cancel(JOB_ID)
                return
            }

            val request = JobInfo.Builder(JOB_ID, ComponentName(context, ProbeReportWorker::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(SIX_HOURS_MS)
                .build()
            scheduler.schedule(request)
        }
    }
}
