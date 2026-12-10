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
import com.hilalsameer.videoaistudio.media.AsrEngine
import com.hilalsameer.videoaistudio.media.AutoSync
import com.hilalsameer.videoaistudio.media.BurnColour
import com.hilalsameer.videoaistudio.media.BurnStyle
import com.hilalsameer.videoaistudio.media.BurnTextClean
import com.hilalsameer.videoaistudio.media.MediaCommands
import com.hilalsameer.videoaistudio.media.MediaEngine
import com.hilalsameer.videoaistudio.media.SrtParser
import com.hilalsameer.videoaistudio.media.SubtitleFormat
import com.hilalsameer.videoaistudio.media.SubtitleSegmenter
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

    /** Auto-sync phase 1 (0.11.4, TD-035): the service is
     *  listening to the film — extracting its audio, loading
     *  the speech engine, decoding speech chunks. [done] and
     *  [total] are the ASR chunk counter, born with the plan
     *  exactly as in transcription (TD-022); both are 0
     *  before the plan exists (extraction, model load). */
    data class SyncListening(val done: Int, val total: Int) : SubtitleJobState
    data class Running(val fraction: Float) : SubtitleJobState

    /** [sync] is the auto-sync measurement when the toggle
     *  was on for this job (applied or honestly not), null
     *  when it was off — the off path is the pre-0.11.4
     *  behaviour unchanged. When [AutoSync.Result.applied],
     *  [AutoSync.Result.shifted] carries the corrected cues
     *  for the screen to adopt as its working copy. */
    data class Done(
        val outputFile: File,
        val inputName: String,
        val sync: AutoSync.Result? = null
    ) : SubtitleJobState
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
 * 0.11.4 (TD-035): with the owner's auto-sync toggle on, the
 * job gains a phase 1 — the film is heard with the app's own
 * ASR and the subtitle file's constant time error is
 * measured and corrected before the burn (see [AutoSync]
 * and [listenForSync]). The toggle off, the job is exactly
 * the burn it was before.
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
    private var asr: AsrEngine? = null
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
                val autoSync = intent.getBooleanExtra(EXTRA_AUTOSYNC, false)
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
                    runBurn(Uri.parse(uriStr), name, durationMs, srtPath, style, autoSync)
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runBurn(
        uri: Uri, name: String, durationMs: Long, srtPath: String,
        style: BurnStyle, autoSync: Boolean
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
            // 0.11.4 (TD-035): phase 1 of the two-phase job —
            // listen to the film and measure the subtitle
            // file's constant time error against the hearing
            // (AutoSync). With the toggle off this whole block
            // is skipped and the burn below is the pre-0.11.4
            // behaviour unchanged.
            var syncResult: AutoSync.Result? = null
            var burnSrtPath = srtPath
            if (autoSync) {
                val heard = listenForSync(input, srtPath) ?: return
                syncResult = heard
                if (heard.applied) {
                    burnSrtPath = withContext(Dispatchers.IO) {
                        val f = File(File(srtPath).parentFile, "burn_sync.srt")
                        f.writeText(
                            SubtitleFormat.buildSrt(heard.shifted), Charsets.UTF_8
                        )
                        f.absolutePath
                    }
                }
            }
            // 0.14.4 (TD-044): plain writing only on the burn
            // copy — decoration and font-undrawable characters
            // stripped, foreign-hallucination cues dropped,
            // timings untouched (BurnTextClean). Any failure
            // here falls back to the uncleaned file rather
            // than failing the burn.
            burnSrtPath = withContext(Dispatchers.IO) {
                try {
                    val parsed = SrtParser.parse(
                        File(burnSrtPath).readText(Charsets.UTF_8)
                    )
                    val cleaned = BurnTextClean.cleanCues(parsed)
                    if (cleaned.isEmpty()) {
                        burnSrtPath
                    } else {
                        val f = File(
                            File(burnSrtPath).parentFile, "burn_clean.srt"
                        )
                        f.writeText(
                            SubtitleFormat.buildSrt(cleaned), Charsets.UTF_8
                        )
                        f.absolutePath
                    }
                } catch (e: Exception) {
                    burnSrtPath
                }
            }
            val base = name.substringBeforeLast('.', name)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val outFile = File(exportsDir(this), base + "_subtitled.mp4")
            state.value = SubtitleJobState.Running(0f)
            val result = engine.run(
                MediaCommands.burnSubtitles(
                    input.absolutePath, outFile.absolutePath,
                    burnSrtPath, fontsDir.absolutePath, style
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
                    finish(SubtitleJobState.Done(outFile, name, syncResult))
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

    /**
     * Phase 1 of the auto-sync job (0.11.4, TD-035): extract
     * the film's audio, hear it with the app's existing
     * listening machinery — the same VAD + Whisper path, the
     * same [AsrEngine] and its decode-coordinator discipline,
     * no second engine — and measure the subtitle file
     * against the hearing with [AutoSync]. The speech
     * language is the Transcribe tool's stored preference,
     * automatic detection included; an unknown stored code
     * falls back to automatic, exactly as the tool itself
     * treats one (TD-029).
     *
     * Returns the measurement, or null when the job has
     * already been finished inside (cancelled, or the audio
     * extraction failed — a film whose audio cannot be
     * extracted cannot be burned either, so that failure is
     * the job's failure, not the sync's).
     */
    private suspend fun listenForSync(input: File, srtPath: String): AutoSync.Result? {
        state.value = SubtitleJobState.SyncListening(0, 0)
        updateNotificationForce(getString(R.string.m6_notif_sync))
        val wav = File(cacheDir, "sync_in.wav")
        val extract = engine.run(
            MediaCommands.extractWav16k(input.absolutePath, wav.absolutePath)
        ) { }
        if (extract.cancelled || cancelFlag.get()) {
            finish(SubtitleJobState.Cancelled)
            return null
        }
        if (!extract.success) {
            finish(
                SubtitleJobState.Failed(
                    MediaCommands.errorExcerpt(extract.output),
                    extract.output.takeLast(600)
                )
            )
            return null
        }
        val lang = getSharedPreferences(STUDIO_PREFS, MODE_PRIVATE)
            .getString(KEY_ASR_LANG, "")?.takeIf {
                it in setOf("", "ar", "en", "hi", "tr")
            } ?: ""
        val engineAsr = asr ?: AsrEngine(applicationContext).also { asr = it }
        val ready = engineAsr.prepare(lang) { cancelFlag.get() }
        if (!ready || cancelFlag.get()) {
            finish(SubtitleJobState.Cancelled)
            return null
        }
        val heard = engineAsr.transcribe(
            wav, lang,
            { done, total ->
                state.value = SubtitleJobState.SyncListening(done, total)
                acquireWakeLock()
                if (total > 0) {
                    val pct = done * 100 / total
                    updateNotification(getString(R.string.m6_notif_sync), pct)
                }
            },
            { cancelFlag.get() }
        )
        if (cancelFlag.get()) {
            finish(SubtitleJobState.Cancelled)
            return null
        }
        // The reference is built exactly as a transcription
        // result is built (TD-016 pipeline): window segments
        // resegmented into sentence cues before anything
        // downstream sees them.
        val reference = SubtitleSegmenter.resegment(heard)
        val cues = withContext(Dispatchers.IO) {
            try {
                SrtParser.parse(File(srtPath).readText(Charsets.UTF_8))
            } catch (e: Exception) {
                emptyList()
            }
        }
        return AutoSync.align(cues, reference)
    }

    private fun finish(terminal: SubtitleJobState) {
        state.value = terminal
        releaseWakeLock()
        when (terminal) {
            is SubtitleJobState.Done -> postFinalNotification(
                // 0.11.4 (TD-035): the final notification
                // mirrors the sync truth the result card
                // shows — the measured correction, the honest
                // failure, or the plain done of a sync-off job.
                when (val sync = terminal.sync) {
                    null -> getString(R.string.m6_notif_done)
                    else -> if (sync.applied) {
                        getString(
                            R.string.m6_sync_applied,
                            AutoSync.formatShift(sync.shiftMs)
                        )
                    } else {
                        getString(R.string.m6_sync_failed)
                    }
                },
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
        try { asr?.release() } catch (e: Exception) { }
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
        private const val EXTRA_AUTOSYNC = "autoSync"
        private const val EXTRA_SIZE = "sizeStep"
        private const val EXTRA_COLOUR = "colour"
        private const val EXTRA_LOWER_THIRD = "lowerThird"
        private const val EXTRA_BOX = "box"

        /** The one job state both the service and the screen read. */
        val state = MutableStateFlow<SubtitleJobState>(SubtitleJobState.Idle)

        fun start(
            context: Context, uri: String, name: String, durationMs: Long,
            srtPath: String, style: BurnStyle, autoSync: Boolean = false
        ) {
            val intent = Intent(context, SubtitleService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_NAME, name)
                putExtra(EXTRA_DURATION_MS, durationMs)
                putExtra(EXTRA_SRT_PATH, srtPath)
                putExtra(EXTRA_AUTOSYNC, autoSync)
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
