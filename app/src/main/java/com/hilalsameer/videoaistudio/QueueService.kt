package com.hilalsameer.videoaistudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.hilalsameer.videoaistudio.media.JobQueueRepository
import com.hilalsameer.videoaistudio.media.JobQueueStore
import com.hilalsameer.videoaistudio.media.MediaCommands
import com.hilalsameer.videoaistudio.media.MediaEngine
import com.hilalsameer.videoaistudio.media.QueueJob
import com.hilalsameer.videoaistudio.media.QueueJobState
import com.hilalsameer.videoaistudio.media.QueueOp
import com.hilalsameer.videoaistudio.media.exportsDir
import com.hilalsameer.videoaistudio.media.prepareInputFile
import com.hilalsameer.videoaistudio.media.queueArgsFor
import com.hilalsameer.videoaistudio.media.queueOutputName
import com.hilalsameer.videoaistudio.media.validateExport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Foreground service draining the processing queue
 * (0.13.0, TD-039), modelled on SubtitleService (TD-031):
 * foreground service, partial wake lock, live progress in
 * a notification, and a cancel that registers the instant
 * it is pressed.
 *
 * The persisted queue (JobQueueRepository) is the source
 * of truth; this service only works it, oldest WAITING job
 * first, one at a time, and republishes a snapshot after
 * every change for the Queue screen to show. A job runs
 * the same pure [MediaCommands] builders as the single-
 * file tools, its output lands in the exports directory,
 * and publishing (Studio gallery / Downloads) plus the
 * Projects registration happen only when the owner
 * presses Save on the Queue screen — the standing
 * manual-save rule (TD-018/TD-022).
 *
 * Cancelling the current job marks it CANCELLED and the
 * drain moves on to the next job; stopping the queue
 * cancels the current job and leaves the rest WAITING.
 * A job one bad file cannot kill the drain: its failure
 * is recorded on the job itself and the next job runs.
 *
 * Fully offline: no network traffic (the app declares no
 * INTERNET permission at all).
 */
class QueueService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val cancelCurrentFlag = AtomicBoolean(false)
    private val stopFlag = AtomicBoolean(false)
    private val engine = MediaEngine()
    private var lastNotifMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.m8_notif_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_CURRENT -> {
                cancelCurrentFlag.set(true)
                engine.cancel()
            }
            ACTION_STOP_QUEUE -> {
                stopFlag.set(true)
                cancelCurrentFlag.set(true)
                engine.cancel()
            }
            ACTION_REFRESH -> publish()
            ACTION_DRAIN -> {
                publish()
                if (job?.isActive == true) return START_NOT_STICKY
                if (JobQueueRepository.load(this).nextWaiting() == null) {
                    return START_NOT_STICKY
                }
                stopFlag.set(false)
                cancelCurrentFlag.set(false)
                startForeground(
                    NOTIF_ID,
                    buildNotification(getString(R.string.m8_notif_running), null)
                )
                acquireWakeLock()
                job = scope.launch { drain() }
            }
        }
        return START_NOT_STICKY
    }

    private fun publish() {
        jobsState.value = JobQueueRepository.load(this).all()
    }

    private fun mutate(change: (JobQueueStore) -> Unit) {
        val store = JobQueueRepository.update(this, change)
        jobsState.value = store.all()
    }

    private suspend fun drain() {
        var doneCount = 0
        var failedCount = 0
        try {
            // A previous process may have died mid-job: a
            // RUNNING entry was never finished, so it goes
            // back to WAITING and runs again from the start.
            mutate { it.requeueRunning() }
            val total = JobQueueRepository.load(this).all()
                .count { it.state == QueueJobState.WAITING }
            var position = 0
            while (!stopFlag.get()) {
                val next = JobQueueRepository.load(this).nextWaiting() ?: break
                position++
                cancelCurrentFlag.set(false)
                mutate { it.markRunning(next.id) }
                runningJobId.value = next.id
                progress.value = 0f
                val outcome = runOne(next, position, total)
                when (outcome) {
                    Outcome.DONE -> doneCount++
                    Outcome.FAILED -> failedCount++
                    Outcome.CANCELLED -> { }
                }
                runningJobId.value = null
                progress.value = 0f
            }
        } catch (e: Exception) {
            // The drain itself must not die silently with an
            // unrecorded state: whatever the store holds is
            // the truth the Queue screen will show.
            publish()
        } finally {
            runningJobId.value = null
            progress.value = 0f
            releaseWakeLock()
            if (doneCount + failedCount > 0) {
                postFinalNotification(
                    getString(R.string.m8_notif_done, doneCount, failedCount)
                )
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private enum class Outcome { DONE, FAILED, CANCELLED }

    private suspend fun runOne(queueJob: QueueJob, position: Int, total: Int): Outcome {
        val outFile: File
        try {
            val input = withContext(Dispatchers.IO) {
                prepareInputFile(
                    this@QueueService, Uri.parse(queueJob.uri), queueJob.name
                )
            }
            if (queueJob.op == QueueOp.TRIM) {
                val err = MediaCommands.trimRangeError(
                    queueJob.startSec, queueJob.endSec, queueJob.durationMs / 1000.0
                )
                if (err != null) {
                    mutate { it.markFailed(queueJob.id, err) }
                    return Outcome.FAILED
                }
            }
            outFile = File(exportsDir(this), queueOutputName(queueJob))
            val onProgress: (Long) -> Unit = { ms ->
                val base = if (queueJob.op == QueueOp.TRIM &&
                    queueJob.endSec > queueJob.startSec
                ) {
                    (ms / 1000.0 / (queueJob.endSec - queueJob.startSec))
                        .toFloat().coerceIn(0f, 1f)
                } else if (queueJob.durationMs > 0) {
                    (ms.toFloat() / queueJob.durationMs).coerceIn(0f, 1f)
                } else 0f
                progress.value = base
                val pct = (base * 100).roundToInt()
                updateNotification(
                    getString(R.string.m8_notif_progress, position, total, pct), pct
                )
            }
            // EXTRACT runs the TD-045 rescue ladder, exactly as
            // the single-file tool does.
            val result = if (queueJob.op == QueueOp.EXTRACT) {
                engine.runExtractAudio(
                    input.absolutePath, outFile.absolutePath,
                    queueJob.mp3, queueJob.bitrateKbps, onProgress
                )
            } else {
                engine.run(
                    queueArgsFor(queueJob, input.absolutePath, outFile.absolutePath),
                    onProgress
                )
            }
            return when {
                result.cancelled || cancelCurrentFlag.get() -> {
                    mutate { it.markCancelled(queueJob.id) }
                    Outcome.CANCELLED
                }
                result.success -> {
                    val report = withContext(Dispatchers.IO) { validateExport(outFile) }
                    if (report.valid) {
                        mutate { it.markDone(queueJob.id, outFile.absolutePath) }
                        Outcome.DONE
                    } else {
                        mutate {
                            it.markFailed(queueJob.id, "output failed validation")
                        }
                        Outcome.FAILED
                    }
                }
                else -> {
                    mutate {
                        it.markFailed(
                            queueJob.id, MediaCommands.errorExcerpt(result.output)
                        )
                    }
                    Outcome.FAILED
                }
            }
        } catch (e: Exception) {
            if (cancelCurrentFlag.get()) {
                mutate { it.markCancelled(queueJob.id) }
                return Outcome.CANCELLED
            }
            mutate { it.markFailed(queueJob.id, e.message ?: "error") }
            return Outcome.FAILED
        }
    }

    private fun buildNotification(text: String, progressPct: Int?): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, QueueService::class.java).setAction(ACTION_CANCEL_CURRENT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.tool_queue))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.m2_cancel), cancelIntent
            )
        if (progressPct != null) {
            b.setProgress(100, progressPct, false)
        }
        return b.build()
    }

    private fun updateNotification(text: String, progressPct: Int?) {
        val now = System.currentTimeMillis()
        if (now - lastNotifMs < 1000L) return
        lastNotifMs = now
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text, progressPct))
    }

    private fun postFinalNotification(text: String) {
        val openIntent = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.tool_queue))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(DONE_NOTIF_ID, n)
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: run {
            val pm = getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videoaistudio:queue").also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
        }
        wl.acquire(WAKELOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) { }
        wakeLock = null
    }

    override fun onDestroy() {
        stopFlag.set(true)
        cancelCurrentFlag.set(true)
        engine.cancel()
        job?.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "queue"
        private const val NOTIF_ID = 71
        private const val DONE_NOTIF_ID = 72
        private const val WAKELOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L
        private const val ACTION_DRAIN = "com.hilalsameer.videoaistudio.QUEUE_DRAIN"
        private const val ACTION_CANCEL_CURRENT =
            "com.hilalsameer.videoaistudio.QUEUE_CANCEL_CURRENT"
        private const val ACTION_STOP_QUEUE =
            "com.hilalsameer.videoaistudio.QUEUE_STOP_QUEUE"
        private const val ACTION_REFRESH = "com.hilalsameer.videoaistudio.QUEUE_REFRESH"

        /** Live snapshot of the queue, republished by the
         *  service after every change it makes. */
        val jobsState = MutableStateFlow<List<QueueJob>>(emptyList())
        val runningJobId = MutableStateFlow<String?>(null)
        val progress = MutableStateFlow(0f)

        fun startDrain(context: Context) {
            val intent = Intent(context, QueueService::class.java).apply {
                action = ACTION_DRAIN
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancelCurrent(context: Context) {
            val intent = Intent(context, QueueService::class.java)
                .setAction(ACTION_CANCEL_CURRENT)
            context.startService(intent)
        }

        fun stopQueue(context: Context) {
            val intent = Intent(context, QueueService::class.java)
                .setAction(ACTION_STOP_QUEUE)
            context.startService(intent)
        }

        fun refresh(context: Context) {
            val intent = Intent(context, QueueService::class.java)
                .setAction(ACTION_REFRESH)
            context.startService(intent)
        }
    }
}
