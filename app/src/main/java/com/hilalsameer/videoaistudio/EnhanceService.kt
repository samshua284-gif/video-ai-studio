package com.hilalsameer.videoaistudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.hilalsameer.videoaistudio.media.MediaCommands
import com.hilalsameer.videoaistudio.media.MediaEngine
import com.hilalsameer.videoaistudio.media.SrEngine
import com.hilalsameer.videoaistudio.media.SrPlan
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
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** UI-visible state of the AI enhance job, owned by the service. */
sealed interface EnhanceJobState {
    data object Idle : EnhanceJobState
    data object Preparing : EnhanceJobState
    data class Extracting(val fraction: Float) : EnhanceJobState
    data class Enhancing(val done: Int, val total: Int) : EnhanceJobState
    data object Assembling : EnhanceJobState
    data class Done(
        val outputFile: File, val inputName: String, val frames: Int, val inputFile: File
    ) : EnhanceJobState
    data class Failed(val excerpt: String, val logTail: String) : EnhanceJobState
    data object Cancelling : EnhanceJobState
    data object Cancelled : EnhanceJobState
}

/**
 * Foreground service running the AI video enhancement
 * (0.14.0, TD-040), modelled on SubtitleService (TD-031):
 * foreground service, partial wake lock, live progress in a
 * notification, and a cancel that registers the instant it
 * is pressed — checked between frames, not just between
 * FFmpeg runs, because the neural phase is the long one.
 *
 * The pipeline is the one proven end-to-end on the host in
 * TD-040 with the very model file the APK bundles:
 *   1. extract every frame as a PNG,
 *   2. enhance each frame with [SrEngine] (QuickSRNetSmall,
 *      a genuine x4 neural network) in chunks of
 *      [SrPlan.CHUNK_FRAMES], each chunk encoded to a
 *      near-lossless segment (CRF 18) and its PNGs deleted,
 *      so disk use stays bounded however long the clip is,
 *   3. concatenate the segments (stream copy),
 *   4. mux the ORIGINAL audio back from the source.
 *
 * The screen planned the job before starting (frame count,
 * ceiling, estimate — [SrPlan]); the service re-counts the
 * extracted frames, the ground truth, and refuses honestly
 * if a variable-frame-rate source holds more frames than
 * the ceiling allows. Frame timing is rebuilt at a constant
 * rate derived from that same ground truth — extracted
 * count over source duration ([SrPlan.effectiveFps]) — so
 * a variable-frame-rate source keeps its true duration and
 * its audio stays in sync (0.14.2, TD-042; the 0.14.0/1
 * build stamped the container's declared rate and squeezed
 * VFR recordings). The frames are stamped evenly at that
 * one rate: total duration is preserved, a VFR source's
 * internal timing pattern is averaged (TD-040).
 *
 * The service produces the file in the exports directory
 * and stops there: publishing into the Studio gallery and
 * registering the Project happen only when the owner presses
 * Save (the standing manual-save rule, TD-018/TD-022).
 *
 * Fully offline: no network traffic (the app declares no
 * INTERNET permission at all).
 */
class EnhanceService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val cancelFlag = AtomicBoolean(false)
    private val engine = MediaEngine()
    private var lastNotifMs = 0L
    private var workDir: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.m7_notif_channel_sr),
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
                    state.value = EnhanceJobState.Cancelling
                    updateNotificationForce(getString(R.string.m7_notif_running))
                }
            }
            ACTION_START -> {
                if (job?.isActive == true) return START_NOT_STICKY
                val uriStr = intent.getStringExtra(EXTRA_URI) ?: return START_NOT_STICKY
                val name = intent.getStringExtra(EXTRA_NAME) ?: "video"
                val durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
                val fps = intent.getFloatExtra(EXTRA_FPS, 30f)
                val hasAudio = intent.getBooleanExtra(EXTRA_HAS_AUDIO, false)
                val width = intent.getIntExtra(EXTRA_WIDTH, 0)
                val height = intent.getIntExtra(EXTRA_HEIGHT, 0)
                if (width <= 0 || height <= 0) return START_NOT_STICKY
                cancelFlag.set(false)
                startForeground(
                    NOTIF_ID,
                    buildNotification(getString(R.string.m7_notif_running), null)
                )
                acquireWakeLock()
                job = scope.launch {
                    runEnhance(
                        Uri.parse(uriStr), name, durationMs, fps, hasAudio, width, height
                    )
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runEnhance(
        uri: Uri, name: String, durationMs: Long, fps: Float,
        hasAudio: Boolean, width: Int, height: Int
    ) {
        try {
            state.value = EnhanceJobState.Preparing
            val input = withContext(Dispatchers.IO) {
                prepareInputFile(this@EnhanceService, uri, name)
            }
            if (cancelFlag.get()) {
                finish(EnhanceJobState.Cancelled)
                return
            }
            val work = File(cacheDir, "sr_job").apply {
                deleteRecursively()
                mkdirs()
            }
            workDir = work
            val framesDir = File(work, "frames").apply { mkdirs() }

            // Step 1: frames out.
            state.value = EnhanceJobState.Extracting(0f)
            val extract = engine.run(
                MediaCommands.extractFrames(
                    input.absolutePath, File(framesDir, "f%05d.png").absolutePath
                )
            ) { ms ->
                val frac = if (durationMs > 0) {
                    (ms.toFloat() / durationMs).coerceIn(0f, 1f)
                } else 0f
                state.value = EnhanceJobState.Extracting(frac)
                val pct = (frac * 100).roundToInt()
                updateNotification(getString(R.string.m7_notif_progress, pct), pct)
            }
            if (extract.cancelled || cancelFlag.get()) {
                finish(EnhanceJobState.Cancelled)
                return
            }
            if (!extract.success) {
                finish(
                    EnhanceJobState.Failed(
                        MediaCommands.errorExcerpt(extract.output),
                        extract.output.takeLast(600)
                    )
                )
                return
            }
            val frameFiles = withContext(Dispatchers.IO) {
                framesDir.listFiles { f -> f.name.endsWith(".png") }
                    ?.sortedBy { it.name } ?: emptyList()
            }
            if (frameFiles.isEmpty()) {
                finish(EnhanceJobState.Failed("no frames extracted", ""))
                return
            }
            // The extracted count is the ground truth: a VFR
            // source can hold more frames than the duration x
            // fps plan the screen showed. Over the ceiling the
            // job refuses here, before the expensive phase.
            val maxFrames = SrPlan.maxFramesFor(width, height)
            if (frameFiles.size > maxFrames) {
                finish(
                    EnhanceJobState.Failed(
                        getString(R.string.m7_refused_budget, frameFiles.size, maxFrames),
                        ""
                    )
                )
                return
            }
            // The stamp rate comes from the extracted truth
            // (count over source duration), NOT the declared
            // rate the screen passed: a VFR source's declared
            // rate runs ahead of its true average and would
            // squeeze the output shorter (TD-042). The
            // declared rate survives only as the fallback
            // for when the truth is unavailable.
            val stampFps = SrPlan.effectiveFps(frameFiles.size, durationMs, fps)

            // Step 2: enhance chunk by chunk; each chunk is
            // encoded to a segment and its enhanced PNGs are
            // deleted before the next chunk starts.
            val sr = withContext(Dispatchers.IO) {
                SrEngine(SrEngine.ensureModelFile(applicationContext))
            }
            val segments = ArrayList<File>()
            var done = 0
            var failed: EnhanceJobState.Failed? = null
            try {
                chunkLoop@ for (chunkStart in frameFiles.indices step SrPlan.CHUNK_FRAMES) {
                    val chunk = frameFiles.subList(
                        chunkStart,
                        minOf(chunkStart + SrPlan.CHUNK_FRAMES, frameFiles.size)
                    )
                    val chunkDir = File(work, "chunk").apply { mkdirs() }
                    for ((j, frameFile) in chunk.withIndex()) {
                        if (cancelFlag.get()) break@chunkLoop
                        val enhanced = withContext(Dispatchers.IO) {
                            val bmp = BitmapFactory.decodeFile(frameFile.absolutePath)
                                ?: throw IllegalStateException("frame decode failed")
                            try {
                                sr.enhance(bmp)
                            } finally {
                                bmp.recycle()
                            }
                        }
                        withContext(Dispatchers.IO) {
                            val frameName = "e" + j.toString().padStart(5, '0') + ".png"
                            FileOutputStream(File(chunkDir, frameName)).use { out ->
                                enhanced.compress(Bitmap.CompressFormat.PNG, 100, out)
                            }
                            enhanced.recycle()
                        }
                        done++
                        state.value = EnhanceJobState.Enhancing(done, frameFiles.size)
                        val pct = done * 100 / frameFiles.size
                        updateNotification(
                            getString(R.string.m7_phase_enhance, done, frameFiles.size), pct
                        )
                    }
                    if (cancelFlag.get()) break@chunkLoop
                    val seg = File(
                        work, "seg" + segments.size.toString().padStart(3, '0') + ".mp4"
                    )
                    val enc = engine.run(
                        MediaCommands.encodeSrSegment(
                            File(chunkDir, "e%05d.png").absolutePath,
                            stampFps, seg.absolutePath
                        )
                    ) { }
                    withContext(Dispatchers.IO) { chunkDir.deleteRecursively() }
                    if (enc.cancelled || cancelFlag.get()) break@chunkLoop
                    if (!enc.success) {
                        failed = EnhanceJobState.Failed(
                            MediaCommands.errorExcerpt(enc.output),
                            enc.output.takeLast(600)
                        )
                        break@chunkLoop
                    }
                    segments.add(seg)
                }
            } finally {
                withContext(Dispatchers.IO) { sr.close() }
            }
            if (cancelFlag.get()) {
                finish(EnhanceJobState.Cancelled)
                return
            }
            if (failed != null) {
                finish(failed)
                return
            }

            // Steps 3-4: join, then the original audio back.
            state.value = EnhanceJobState.Assembling
            updateNotificationForce(getString(R.string.m7_phase_assemble))
            val listFile = File(work, "concat.txt")
            withContext(Dispatchers.IO) {
                listFile.writeText(
                    segments.joinToString("\n") { "file '${it.name}'" } + "\n"
                )
            }
            val videoOnly = File(work, "video_only.mp4")
            val concat = engine.run(
                MediaCommands.concatSegments(listFile.absolutePath, videoOnly.absolutePath)
            ) { }
            if (concat.cancelled || cancelFlag.get()) {
                finish(EnhanceJobState.Cancelled)
                return
            }
            if (!concat.success) {
                finish(
                    EnhanceJobState.Failed(
                        MediaCommands.errorExcerpt(concat.output),
                        concat.output.takeLast(600)
                    )
                )
                return
            }
            val base = name.substringBeforeLast('.', name)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val outFile = File(exportsDir(this), base + "_ai_enhanced.mp4")
            val mux = engine.run(
                MediaCommands.muxSrAudio(
                    videoOnly.absolutePath, input.absolutePath,
                    outFile.absolutePath, hasAudio
                )
            ) { }
            when {
                mux.cancelled || cancelFlag.get() ->
                    finish(EnhanceJobState.Cancelled)
                mux.success ->
                    finish(EnhanceJobState.Done(outFile, name, frameFiles.size, input))
                else -> finish(
                    EnhanceJobState.Failed(
                        MediaCommands.errorExcerpt(mux.output),
                        mux.output.takeLast(600)
                    )
                )
            }
        } catch (e: Exception) {
            if (cancelFlag.get()) {
                finish(EnhanceJobState.Cancelled)
            } else {
                finish(EnhanceJobState.Failed(e.message ?: "error", e.message ?: "error"))
            }
        }
    }

    private fun finish(terminal: EnhanceJobState) {
        state.value = terminal
        releaseWakeLock()
        workDir?.let { dir ->
            Thread { dir.deleteRecursively() }.start()
        }
        workDir = null
        when (terminal) {
            is EnhanceJobState.Done -> postFinalNotification(
                getString(R.string.m7_notif_done),
                android.R.drawable.stat_sys_download_done
            )
            is EnhanceJobState.Failed -> postFinalNotification(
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
            Intent(this, EnhanceService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.tool_enhance))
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
            .setContentTitle(getString(R.string.tool_enhance))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(DONE_NOTIF_ID, n)
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: run {
            val pm = getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videoaistudio:sr").also {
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
        private const val CHANNEL_ID = "ai_enhance"
        private const val NOTIF_ID = 91
        private const val DONE_NOTIF_ID = 92
        private const val WAKELOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L
        private const val ACTION_START = "com.hilalsameer.videoaistudio.SR_START"
        private const val ACTION_CANCEL = "com.hilalsameer.videoaistudio.SR_CANCEL"
        private const val EXTRA_URI = "uri"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_DURATION_MS = "durationMs"
        private const val EXTRA_FPS = "fps"
        private const val EXTRA_HAS_AUDIO = "hasAudio"
        private const val EXTRA_WIDTH = "width"
        private const val EXTRA_HEIGHT = "height"

        /** The one job state both the service and the screen read. */
        val state = MutableStateFlow<EnhanceJobState>(EnhanceJobState.Idle)

        fun start(
            context: Context, uri: String, name: String, durationMs: Long,
            fps: Float, hasAudio: Boolean, width: Int, height: Int
        ) {
            val intent = Intent(context, EnhanceService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_NAME, name)
                putExtra(EXTRA_DURATION_MS, durationMs)
                putExtra(EXTRA_FPS, fps)
                putExtra(EXTRA_HAS_AUDIO, hasAudio)
                putExtra(EXTRA_WIDTH, width)
                putExtra(EXTRA_HEIGHT, height)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, EnhanceService::class.java).setAction(ACTION_CANCEL)
            context.startService(intent)
        }
    }
}
