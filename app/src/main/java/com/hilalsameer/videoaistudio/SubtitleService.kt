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
import com.hilalsameer.videoaistudio.media.BurnColour
import com.hilalsameer.videoaistudio.media.BurnStyle
import com.hilalsameer.videoaistudio.media.MediaCommands
import com.hilalsameer.videoaistudio.media.MediaEngine
import com.hilalsameer.videoaistudio.media.ensureBurnFontDir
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

/** UI-visible state of the subtitle burn job, owned by the service. */
sealed interface SubtitleJobState {
    data object Idle : SubtitleJobState
    data object Preparing : SubtitleJobState
    data class Running(val fraction: Float) : SubtitleJobState
    data class Done(val outputFile: File, val inputName: String) : SubtitleJobState
    data class Failed(val excerpt: String, val logTail: String) : SubtitleJobState
    data object Cancelling : SubtitleJobState
    data object Cancelled : SubtitleJobState
}

/**
 * Foreground service running the subtitle burn (0.11.0,
 * TD-031), modelled on TranscribeService (0.5.1, TD-008): a
 * burn is a full re-encode and can run long on a big film, so
 * it gets the same treatment — foreground service, partial
 * wake lock, live progress in a notification, and a cancel
 * that registers the instant it is pressed.
 *
 * The service produces the burned file in the exports
 * directory and stops there: publishing it into the Studio
 * gallery and registering the Project happen only when the
 * owner presses Save on the result card (the standing
 * manual-save rule, TD-018/TD-022).
 *
 * Fully offline: no network traffic (the app declares no
 * INTERNET permission at all).
 */
class SubtitleService : Service() {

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
            getString(R.string.m6_notif_channel),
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
                    state.value = SubtitleJobState.Cancelling
                    updateNotificationForce(getString(R.string.m6_notif_running))
                }
            }
            ACTION_START -> {
                if (job?.isActive == true) return START_NOT_STICKY
                val uriStr = intent.getStringExtra(EXTRA_URI) ?: return START_NOT_STICKY
                val name = intent.getStringExtra(EXTRA_NAME) ?: "video"
                val durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
                val srtPath = intent.getStringExtra(EXTRA_SRT_PATH) ?: return START_NOT_STICKY
                val style = BurnStyle(
                    sizeStep = intent.getIntExtra(EXTRA_SIZE, 1),
                    colour = try {
                        BurnColour.valueOf(intent.getStringExtra(EXTRA_COLOUR) ?: "WHITE")
                    } catch (e: Exception) {
                        BurnColour.WHITE
                    },
                    lowerThird = intent.getBooleanExtra(EXTRA_LOWER_THIRD, false),
                    box = intent.getBooleanExtra(EXTRA_BOX, false)
                )
                cancelFlag.set(false)
                startForeground(
                    NOTIF_ID,
                    buildNotification(getString(R.string.m6_notif_running), null)
                )
                acquireWakeLock()
                job = scope.launch {
                    runBurn(Uri.parse(uriStr), name, durationMs, srtPath, style)
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runBurn(
        uri: Uri, name: String, durationMs: Long, srtPath: String, style: BurnStyle
    ) {
        try {
            state.value = SubtitleJobState.Preparing
            val input = withContext(Dispatchers.IO) {
                prepareInputFile(this@SubtitleService, uri, name)
            }
            val fontsDir = withContext(Dispatchers.IO) {
                ensureBurnFontDir(applicationContext)
            }
            if (cancelFlag.get()) {
                finish(SubtitleJobState.Cancelled)
                return
            }
            val base = name.substringBeforeLast('.', name)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val outFile = File(exportsDir(this), base + "_subtitled.mp4")
            state.value = SubtitleJobState.Running(0f)
            val result = engine.run(
                MediaCommands.burnSubtitles(
                    input.absolutePath, outFile.absolutePath,
                    srtPath, fontsDir.absolutePath, style
                )
            ) { ms ->
                val frac = if (durationMs > 0) {
                    (ms.toFloat() / durationMs).coerceIn(0f, 1f)
                } else 0f
                state.value = SubtitleJobState.Running(frac)
                val pct = (frac * 100).roundToInt()
                updateNotification(getString(R.string.m6_notif_progress, pct), pct)
            }
            when {
                result.cancelled || cancelFlag.get() ->
                    finish(SubtitleJobState.Cancelled)
                result.success ->
                    finish(SubtitleJobState.Done(outFile, name))
                else -> finish(
                    SubtitleJobState.Failed(
                        MediaCommands.errorExcerpt(result.output),
                        result.output.takeLast(600)
                    )
                )
            }
        } catch (e: Exception) {
            finish(SubtitleJobState.Failed(e.message ?: "error", e.message ?: "error"))
        }
    }

    private fun finish(terminal: SubtitleJobState) {
        state.value = terminal
        releaseWakeLock()
        when (terminal) {
            is SubtitleJobState.Done -> postFinalNotification(
                getString(R.string.m6_notif_done),
                android.R.drawable.stat_sys_download_done
            )
            is SubtitleJobState.Failed -> postFinalNotification(
                getString(R.string.m6_notif_failed),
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
            Intent(this, SubtitleService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.tool_subtitles))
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
            .setContentTitle(getString(R.string.tool_subtitles))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(DONE_NOTIF_ID, n)
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: run {
            val pm = getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videoaistudio:subs").also {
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
        private const val CHANNEL_ID = "subtitles"
        private const val NOTIF_ID = 61
        private const val DONE_NOTIF_ID = 62
        private const val WAKELOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L
        private const val ACTION_START = "com.hilalsameer.videoaistudio.SUBS_START"
        private const val ACTION_CANCEL = "com.hilalsameer.videoaistudio.SUBS_CANCEL"
        private const val EXTRA_URI = "uri"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_DURATION_MS = "durationMs"
        private const val EXTRA_SRT_PATH = "srtPath"
        private const val EXTRA_SIZE = "sizeStep"
        private const val EXTRA_COLOUR = "colour"
        private const val EXTRA_LOWER_THIRD = "lowerThird"
        private const val EXTRA_BOX = "box"

        /** The one job state both the service and the screen read. */
        val state = MutableStateFlow<SubtitleJobState>(SubtitleJobState.Idle)

        fun start(
            context: Context, uri: String, name: String, durationMs: Long,
            srtPath: String, style: BurnStyle
        ) {
            val intent = Intent(context, SubtitleService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_NAME, name)
                putExtra(EXTRA_DURATION_MS, durationMs)
                putExtra(EXTRA_SRT_PATH, srtPath)
                putExtra(EXTRA_SIZE, style.sizeStep)
                putExtra(EXTRA_COLOUR, style.colour.name)
                putExtra(EXTRA_LOWER_THIRD, style.lowerThird)
                putExtra(EXTRA_BOX, style.box)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, SubtitleService::class.java).setAction(ACTION_CANCEL)
            context.startService(intent)
        }
    }
}
