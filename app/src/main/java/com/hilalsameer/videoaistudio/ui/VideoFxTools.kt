package com.hilalsameer.videoaistudio.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hilalsameer.videoaistudio.EnhanceJobState
import com.hilalsameer.videoaistudio.EnhanceService
import com.hilalsameer.videoaistudio.R
import com.hilalsameer.videoaistudio.StudioState
import com.hilalsameer.videoaistudio.UpscaleJobState
import com.hilalsameer.videoaistudio.UpscaleService
import com.hilalsameer.videoaistudio.data.VideoInfo
import com.hilalsameer.videoaistudio.data.formatDuration
import com.hilalsameer.videoaistudio.data.formatSize
import com.hilalsameer.videoaistudio.data.inspectVideo
import com.hilalsameer.videoaistudio.media.ProjectKind
import com.hilalsameer.videoaistudio.media.ProjectsRepository
import com.hilalsameer.videoaistudio.media.SrPlan
import com.hilalsameer.videoaistudio.media.Upscale4kPlan
import com.hilalsameer.videoaistudio.media.ValidationReport
import com.hilalsameer.videoaistudio.media.saveVideoToGallery
import com.hilalsameer.videoaistudio.media.validateExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil

/**
 * The two Milestone-7 screens (0.14.0, TD-040): «الترقية إلى
 * 4K» and «تحسين الفيديو بالذكاء الاصطناعي». Both follow the
 * house shape of the service tools: import (the shared
 * current video), an honest plan card that says exactly what
 * will happen BEFORE anything starts, the foreground
 * service's live state, and a result card whose Save — and
 * only Save — publishes to the Studio gallery and registers
 * the Project (TD-018 manual-save rule).
 *
 * The honesty lines are part of the tools, not decoration:
 * the 4K card says dimensions grow and detail is not
 * invented; the AI card names its network, shows the frame
 * count and the time estimate, and refuses beyond the
 * measured ceiling instead of starting a job that cannot
 * finish sanely.
 */

/** The import block both screens share (MediaToolScreen's shape). */
@Composable
private fun FxImportBlock(state: StudioState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) { }
            state.currentUri = uri
            scope.launch {
                val info = withContext(Dispatchers.IO) {
                    try { inspectVideo(context, uri) } catch (e: Exception) { null }
                }
                if (info != null) state.currentInfo = info
            }
        }
    }
    val request = androidx.activity.result.PickVisualMediaRequest(
        ActivityResultContracts.PickVisualMedia.VideoOnly
    )
    val info = state.currentInfo
    if (state.currentUri == null || info == null) {
        Text(
            text = stringResource(R.string.m2_need_import),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { picker.launch(request) },
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) {
            Text(
                stringResource(R.string.import_video),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    } else {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    stringResource(R.string.m2_input_file),
                    style = MaterialTheme.typography.labelMedium
                )
                Text(
                    info.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    "${formatDuration(info.durationMs)} · ${formatSize(info.sizeBytes)} · " +
                        "${info.displayWidth}×${info.displayHeight}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        TextButton(onClick = { picker.launch(request) }) {
            Text(stringResource(R.string.m2_change_video))
        }
    }
}

/**
 * The result card both services' outputs share: the export
 * validation rows (the MediaToolScreen set), the
 * before/after preview (0.14.1, TD-041: the MediaTools
 * pattern — CompareTabs over the shipped ComparePlayer,
 * reused exactly as it ships, switching between the
 * service's prepared input file and the output), and the
 * Save that publishes to the Studio gallery + Projects.
 */
@Composable
private fun FxResultCard(file: File, kind: ProjectKind, sourceName: String, inputFile: File?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember(file) { mutableStateOf<ValidationReport?>(null) }
    var savedToStudio by remember(file) { mutableStateOf(false) }
    var previewProcessed by remember(file) { mutableStateOf(true) }
    var comparePlaySignal by remember(file) { mutableStateOf(0) }
    LaunchedEffect(file) {
        report = withContext(Dispatchers.IO) { validateExport(file) }
    }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { dest: Uri? ->
        if (dest != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(dest)?.use { out ->
                        file.inputStream().use { it.copyTo(out, 1 shl 16) }
                    }
                    ProjectsRepository.register(
                        context, kind, file.name, dest.toString(), sourceName
                    )
                } catch (e: Exception) { }
            }
        }
    }
    fun saveExport() {
        scope.launch {
            val uri = withContext(Dispatchers.IO) { saveVideoToGallery(context, file) }
            if (uri != null) {
                savedToStudio = true
                withContext(Dispatchers.IO) {
                    ProjectsRepository.register(
                        context, kind, file.name, uri.toString(), sourceName
                    )
                }
            } else {
                saveLauncher.launch(file.name)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            val rep = report
            Text(
                stringResource(if (rep?.valid == true) R.string.m2_done else R.string.m2_invalid),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (rep?.valid == true) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error
            )
            if (rep != null) {
                Spacer(Modifier.height(8.dp))
                FxResultRow(stringResource(R.string.meta_file_name), rep.fileName)
                FxResultRow(stringResource(R.string.m2_result_size), formatSize(rep.sizeBytes))
                FxResultRow(
                    stringResource(R.string.m2_result_duration), formatDuration(rep.durationMs)
                )
                FxResultRow(
                    stringResource(R.string.m2_result_tracks), rep.trackCount.toString()
                )
                FxResultRow(
                    stringResource(R.string.m2_result_path), file.absolutePath
                )
            }
            if (inputFile != null && inputFile.exists()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.m3_compare),
                    style = MaterialTheme.typography.titleSmall
                )
                CompareTabs(previewProcessed) { sel ->
                    previewProcessed = sel; comparePlaySignal++
                }
                Spacer(Modifier.height(8.dp))
                ComparePlayer(
                    file = if (previewProcessed) file else inputFile,
                    playSignal = comparePlaySignal
                )
            }
            Spacer(Modifier.height(10.dp))
            Button(onClick = { saveExport() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.m2_save_studio))
            }
            if (savedToStudio) {
                Text(
                    stringResource(R.string.m2_saved_studio),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun FxResultRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1.6f))
    }
}

@Composable
private fun FxFailedCard(excerpt: String, logTail: String) {
    Spacer(Modifier.height(16.dp))
    Text(stringResource(R.string.m2_failed), color = MaterialTheme.colorScheme.error)
    Text(
        excerpt,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(vertical = 6.dp)
    )
    if (logTail.isNotEmpty()) {
        Text(logTail, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun UpscaleScreen(state: StudioState, onBack: () -> Unit) {
    val context = LocalContext.current
    val job by UpscaleService.state.collectAsState()
    val info: VideoInfo? = state.currentInfo
    val target = info?.let { Upscale4kPlan.targetFor(it.displayWidth, it.displayHeight) }
    val running = job is UpscaleJobState.Preparing || job is UpscaleJobState.Running ||
        job is UpscaleJobState.Cancelling

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState())
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        Text(
            text = stringResource(R.string.tool_4k),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(12.dp))
        FxImportBlock(state)
        if (info == null || state.currentUri == null) return@Column

        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.m7_hint_4k),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        if (target == null) {
            Text(
                text = stringResource(
                    R.string.m7_already_4k, info.displayWidth, info.displayHeight
                ),
                style = MaterialTheme.typography.bodyLarge
            )
        } else {
            Text(
                text = stringResource(R.string.m7_target, target.first, target.second),
                style = MaterialTheme.typography.bodyLarge
            )
            Spacer(Modifier.height(16.dp))
            if (!running) {
                GoldButton(text = stringResource(R.string.m7_run_upscale), onClick = {
                    UpscaleService.start(
                        context, state.currentUri.toString(), info.name,
                        info.durationMs, target.first, target.second
                    )
                })
            }
        }

        when (val j = job) {
            is UpscaleJobState.Preparing -> {
                Spacer(Modifier.height(16.dp))
                Row {
                    CircularProgressIndicator()
                    Text("  " + stringResource(R.string.m2_preparing))
                }
            }
            is UpscaleJobState.Running -> {
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(progress = { j.fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.m2_running, (j.fraction * 100).toInt()),
                    modifier = Modifier.padding(top = 8.dp)
                )
                TextButton(onClick = { UpscaleService.cancel(context) }) {
                    Text(stringResource(R.string.m2_cancel))
                }
            }
            is UpscaleJobState.Cancelling -> {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.m2_cancelled))
            }
            is UpscaleJobState.Done -> FxResultCard(
                j.outputFile, ProjectKind.UPSCALED, j.inputName, j.inputFile
            )
            is UpscaleJobState.Failed -> FxFailedCard(j.excerpt, j.logTail)
            is UpscaleJobState.Cancelled -> {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.m2_cancelled))
            }
            UpscaleJobState.Idle -> { }
        }
    }
}

@Composable
fun EnhanceScreen(state: StudioState, onBack: () -> Unit) {
    val context = LocalContext.current
    val job by EnhanceService.state.collectAsState()
    val info: VideoInfo? = state.currentInfo
    val plan = info?.let {
        SrPlan.plan(it.displayWidth, it.displayHeight, it.durationMs, it.fps)
    }
    val running = job is EnhanceJobState.Preparing || job is EnhanceJobState.Extracting ||
        job is EnhanceJobState.Enhancing || job is EnhanceJobState.Assembling ||
        job is EnhanceJobState.Cancelling

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState())
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        Text(
            text = stringResource(R.string.tool_enhance),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(12.dp))
        FxImportBlock(state)
        if (info == null || state.currentUri == null) return@Column

        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.m7_hint_sr),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        when (val p = plan) {
            is SrPlan.Result.Ok -> {
                Text(
                    text = stringResource(R.string.m7_plan_frames, p.plan.frames),
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = stringResource(
                        R.string.m7_plan_output, p.plan.outWidth, p.plan.outHeight
                    ),
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = stringResource(
                        R.string.m7_plan_estimate,
                        ceil(p.plan.estSeconds / 60.0).toInt().coerceAtLeast(1)
                    ),
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(Modifier.height(16.dp))
                if (!running) {
                    GoldButton(text = stringResource(R.string.m7_run_enhance), onClick = {
                        EnhanceService.start(
                            context, state.currentUri.toString(), info.name,
                            info.durationMs, info.fps ?: 30f,
                            info.audioMime != null,
                            info.displayWidth, info.displayHeight
                        )
                    })
                }
            }
            is SrPlan.Result.Refused -> {
                Text(
                    text = when (p.reason) {
                        SrPlan.Refusal.TOO_BIG -> stringResource(R.string.m7_refused_big)
                        SrPlan.Refusal.TOO_LONG -> stringResource(
                            R.string.m7_refused_long, SrPlan.MAX_DURATION_SEC.toInt()
                        )
                        SrPlan.Refusal.OVER_BUDGET -> stringResource(
                            R.string.m7_refused_budget, p.frames, p.maxFrames
                        )
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error
                )
            }
            null -> { }
        }

        when (val j = job) {
            is EnhanceJobState.Preparing -> {
                Spacer(Modifier.height(16.dp))
                Row {
                    CircularProgressIndicator()
                    Text("  " + stringResource(R.string.m2_preparing))
                }
            }
            is EnhanceJobState.Extracting -> {
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(progress = { j.fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.m7_phase_extract),
                    modifier = Modifier.padding(top = 8.dp)
                )
                TextButton(onClick = { EnhanceService.cancel(context) }) {
                    Text(stringResource(R.string.m2_cancel))
                }
            }
            is EnhanceJobState.Enhancing -> {
                Spacer(Modifier.height(16.dp))
                val frac = if (j.total > 0) j.done.toFloat() / j.total else 0f
                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.m7_phase_enhance, j.done, j.total),
                    modifier = Modifier.padding(top = 8.dp)
                )
                TextButton(onClick = { EnhanceService.cancel(context) }) {
                    Text(stringResource(R.string.m2_cancel))
                }
            }
            is EnhanceJobState.Assembling -> {
                Spacer(Modifier.height(16.dp))
                Row {
                    CircularProgressIndicator()
                    Text("  " + stringResource(R.string.m7_phase_assemble))
                }
                TextButton(onClick = { EnhanceService.cancel(context) }) {
                    Text(stringResource(R.string.m2_cancel))
                }
            }
            is EnhanceJobState.Cancelling -> {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.m2_cancelled))
            }
            is EnhanceJobState.Done -> FxResultCard(
                j.outputFile, ProjectKind.AI_ENHANCED, j.inputName, j.inputFile
            )
            is EnhanceJobState.Failed -> FxFailedCard(j.excerpt, j.logTail)
            is EnhanceJobState.Cancelled -> {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.m2_cancelled))
            }
            EnhanceJobState.Idle -> { }
        }
    }
}
