package com.audiorouter.chat

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.audiorouter.Graph
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sends waiting messages (and collects new ones) once there is a network again, even if the
 * app was closed meanwhile. Android runs it when a connection is available, with growing
 * pauses between tries. Videos have a job of their own: it starts with the video and keeps the
 * app running until it's done, also after you leave the app.
 */
class OutboxJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.jobId
        val job = Graph.appScope.launch(start = CoroutineStart.LAZY) {
            val done = if (id == MESSAGES) syncMessages() else moveVideos()
            ensureActive() // (Stopped by Android? Then it runs again anyway.)
            val again = synchronized(running) {
                running.remove(id)
                onceMore.remove(id)
            }
            jobFinished(params, again || !done)
        }
        synchronized(running) {
            running[id] = job
            onceMore.remove(id)
        }
        job.start()
        return true
    }

    /** True if nothing needs another try. */
    private suspend fun syncMessages(): Boolean =
        withTimeoutOrNull(MESSAGES_LIMIT_MS) { runCatching { Graph.chats.syncNow() }.getOrDefault(false) } ?: false

    private suspend fun moveVideos(): Boolean = withTimeoutOrNull(VIDEOS_LIMIT_MS) { Graph.chats.videos.finish() } ?: false

    override fun onStopJob(params: JobParameters): Boolean {
        synchronized(running) { running.remove(params.jobId) }?.cancel()
        return true // try again later
    }

    companion object {
        private const val MESSAGES = 4201
        private const val VIDEOS = 4202
        private const val VIDEOS_ON_WIFI = 4203
        private const val MESSAGES_LIMIT_MS = 60_000L
        /** Android stops a job after 10 minutes. */
        private const val VIDEOS_LIMIT_MS = 9 * 60_000L

        /** The jobs at work right now, by id. (Also the lock for both of these.) */
        private val running = HashMap<Int, Job>()
        /** Those that have to run once more: something failed that they may have been past already. */
        private val onceMore = HashSet<Int>()

        fun schedule(context: Context) = schedule(context, MESSAGES) {
            setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            setMinimumLatency(5_000)
        }

        /** [onWifi]: only on a connection that doesn't cost anything. [now]: without waiting out the pause after a failed try. */
        fun scheduleVideos(context: Context, onWifi: Boolean = false, now: Boolean = false) =
            schedule(context, if (onWifi) VIDEOS_ON_WIFI else VIDEOS, now) {
                setRequiredNetworkType(if (onWifi) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            }

        private fun schedule(context: Context, id: Int, now: Boolean = false, conditions: JobInfo.Builder.() -> Unit) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            synchronized(running) {
                if (id in running) {
                    if (!now) onceMore += id
                    return
                }
            }
            if (!now && scheduler.getPendingJob(id) != null) return
            val job = JobInfo.Builder(id, ComponentName(context, OutboxJob::class.java))
                .apply(conditions)
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(job) }
        }
    }
}
