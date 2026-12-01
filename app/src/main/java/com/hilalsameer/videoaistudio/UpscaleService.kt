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
import com.hilalsameer.videoaistudio.media.MediaCommands
import com.hilalsameer.videoaistudio.media.MediaEngine
import com.hilalsameer.videoaistudio.media.exportsDir
import com.hilalsameer.videoaistudio.media.prepareInputFile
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

/** UI-visible state of the 4K upscale job, owned by the service. */
sealed interface UpscaleJobState {
    data object Idle : UpscaleJobState
    data object Preparing : UpscaleJobState
    data class Running(val fraction: Float) : UpscaleJobState
    data class Done(val outputFile: File, val inputName: String, val inputFile: File) :
        UpscaleJobState
    data class Failed(val excerpt: String, val logTail: String) : UpscaleJobState
    data object Cancelling : UpscaleJobState
    data object Cancelled : UpscaleJobState
}

/**
 * Foreground service running the 4K upscale (0.14.0, TD-040),
 * modelled on SubtitleService (TD-031): an upscale is a full
 * re-encode at up to 3840x2160 and can run long, so it gets
 * the same treatment — foreground service, partial wake lock,
 * live progress in a notification, and a cancel that
 * registers the instant it is pressed.
 *
 * The target size was decided by the screen through
 * [com.hilalsameer.videoaistudio.media.Upscale4kPlan] before
 * the job started (a source that already fits the 4K box
 * never reaches this service). The service produces the file
 * in the exports directory and stops there: publishing into
 * the Studio gallery and registering the Project happen only
 * when the owner presses Save (the standing manual-save
 * rule, TD-018/TD-022).
 *
 * Fully offline: no network traffic (the app declares no
 * INTERNET permission at all).
 */
class UpscaleService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val cancelFlag = AtomicBoolean(false)
    private val engine = MediaEngine()
    private var lastNotifMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.m7_notif_channel_up),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelFlag.set(true)
                engine.cancel()
                if (job?.isActive == true) {
                    state.value = UpscaleJobState.Cancelling
                    updateNotificationForce(getString(R.string.m7_notif_running))
                }
            }
            ACTION_START -> {
                if (job?.isActive == true) return START_NOT_STICKY
                val uriStr = intent.getStringExtra(EXTRA_URI) ?: return START_NOT_STICKY
                val name = intent.getStringExtra(EXTRA_NAME) ?: "video"
                val durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
                val targetW = intent.getIntExtra(EXTRA_TARGET_W, 0)
                val targetH = intent.getIntExtra(EXTRA_TARGET_H, 0)
                if (targetW <= 0 || targetH <= 0) return START_NOT_STICKY
                cancelFlag.set(false)
                startForeground(
                    NOTIF_ID,
                    buildNotification(getString(R.string.m7_notif_running), null)
                )
                acquireWakeLock()
                job = scope.launch {
                    runUpscale(Uri.parse(uriStr), name, durationMs, targetW, targetH)
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runUpscale(
        uri: Uri, name: String, durationMs: Long, targetW: Int, targetH: Int
    ) {
        try {
            state.value = UpscaleJobState.Preparing
            val input = withContext(Dispatchers.IO) {
                prepareInputFile(this@UpscaleService, uri, name)
            }
            if (cancelFlag.get()) {
                finish(UpscaleJobState.Cancelled)
                return
            }
            val base = name.substringBeforeLast('.', name)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val outFile = File(exportsDir(this), base + "_4k.mp4")
            state.value = UpscaleJobState.Running(0f)
            val result = engine.run(
                MediaCommands.upscale4k(
                    input.absolutePath, outFile.absolutePath, targetW, targetH
                )
            ) { ms ->
                val frac = if (durationMs > 0) {
                    (ms.toFloat() / durationMs).coerceIn(0f, 1f)
                } else 0f
                state.value = UpscaleJobState.Running(frac)
                val pct = (frac * 100).roundToInt()
                updateNotification(getString(R.string.m7_notif_progress, pct), pct)
            }
            when {
                result.cancelled || cancelFlag.get() ->
                    finish(UpscaleJobState.Cancelled)
                result.success ->
                    finish(UpscaleJobState.Done(outFile, name, input))
                else -> finish(
                    UpscaleJobState.Failed(
                        MediaCommands.errorExcerpt(result.output),
                        result.output.takeLast(600)
                    )
                )
            }
        } catch (e: Exception) {
            finish(UpscaleJobState.Failed(e.message ?: "error", e.message ?: "error"))
        }
    }

    private fun finish(terminal: UpscaleJobState) {
        state.value = terminal
        releaseWakeLock()
        when (terminal) {
            is UpscaleJobState.Done -> postFinalNotification(
                getString(R.string.m7_notif_done),
                android.R.drawable.stat_sys_download_done
            )
            is UpscaleJobState.Failed -> postFinalNotification(
                getString(R.string.m7_notif_failed),
                android.R.drawable.stat_notify_error
            )
            else -> { }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(text: String, progress: Int?): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, UpscaleService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.tool_4k))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.m2_cancel), cancelIntent
            )
        if (progress != null) {
            b.setProgress(100, progress, false)
        }
        return b.build()
    }

    private fun updateNotification(text: String, progress: Int?) {
        val now = System.currentTimeMillis()
        if (now - lastNotifMs < 1000L) return
        lastNotifMs = now
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text, progress))
    }

    private fun updateNotificationForce(text: String) {
        lastNotifMs = System.currentTimeMillis()
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text, null))
    }

    private fun postFinalNotification(text: String, icon: Int) {
        val openIntent = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(getString(R.string.tool_4k))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(DONE_NOTIF_ID, n)
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: run {
            val pm = getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videoaistudio:upscale").also {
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
        cancelFlag.set(true)
        engine.cancel()
        job?.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "upscale4k"
        private const val NOTIF_ID = 81
        private const val DONE_NOTIF_ID = 82
        private const val WAKELOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L
        private const val ACTION_START = "com.hilalsameer.videoaistudio.UP4K_START"
        private const val ACTION_CANCEL = "com.hilalsameer.videoaistudio.UP4K_CANCEL"
        private const val EXTRA_URI = "uri"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_DURATION_MS = "durationMs"
        private const val EXTRA_TARGET_W = "targetW"
        private const val EXTRA_TARGET_H = "targetH"

        /** The one job state both the service and the screen read. */
        val state = MutableStateFlow<UpscaleJobState>(UpscaleJobState.Idle)

        fun start(
            context: Context, uri: String, name: String, durationMs: Long,
            targetW: Int, targetH: Int
        ) {
            val intent = Intent(context, UpscaleService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_NAME, name)
                putExtra(EXTRA_DURATION_MS, durationMs)
                putExtra(EXTRA_TARGET_W, targetW)
                putExtra(EXTRA_TARGET_H, targetH)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, UpscaleService::class.java).setAction(ACTION_CANCEL)
            context.startService(intent)
        }
    }
}
