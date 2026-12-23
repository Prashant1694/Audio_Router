package com.audiorouter.chat

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.audiorouter.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sends waiting messages (and collects new ones) once there is a network again, even if the
 * app was closed meanwhile. Android runs it when a connection is available, with growing
 * pauses between tries.
 */
class OutboxJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = Graph.appScope.launch {
            val done = withTimeoutOrNull(RUN_LIMIT_MS) { runCatching { Graph.chats.syncNow() }.getOrDefault(false) } ?: false
            val left = withContext(Dispatchers.IO) { Graph.chats.db.outboxCount() }
            jobFinished(params, !done && left > 0)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true // try again later
    }

    companion object {
        private const val JOB_ID = 4201
        private const val RUN_LIMIT_MS = 60_000L

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, OutboxJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(5_000)
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(job) }
        }
    }
}
