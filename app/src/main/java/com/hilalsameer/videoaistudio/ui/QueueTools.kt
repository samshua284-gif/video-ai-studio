package com.hilalsameer.videoaistudio.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hilalsameer.videoaistudio.QueueService
import com.hilalsameer.videoaistudio.R
import com.hilalsameer.videoaistudio.data.formatSize
import com.hilalsameer.videoaistudio.data.inspectVideo
import com.hilalsameer.videoaistudio.media.JobQueueRepository
import com.hilalsameer.videoaistudio.media.MediaCommands
import com.hilalsameer.videoaistudio.media.ProjectsRepository
import com.hilalsameer.videoaistudio.media.QueueJob
import com.hilalsameer.videoaistudio.media.QueueJobState
import com.hilalsameer.videoaistudio.media.QueueOp
import com.hilalsameer.videoaistudio.media.queueProjectKind
import com.hilalsameer.videoaistudio.media.saveToDownloads
import com.hilalsameer.videoaistudio.media.saveVideoToGallery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * The M8 screens (0.13.0, TD-039): Batch and Queue, the two
 * faces of the one queue engine. Batch applies one of the
 * M2 operations to several picked videos — each video
 * becomes one job in the persisted queue — and the Queue
 * screen is the work order itself: watch it drain in
 * order, cancel the current job, clear the waiting ones,
 * and Save each finished output (the standing manual-save
 * rule: video to the Studio gallery, audio to Downloads,
 * Projects registration on the same press).
 */

private fun opTitleRes(op: QueueOp): Int = when (op) {
    QueueOp.COMPRESS -> R.string.tool_compress
    QueueOp.TRIM -> R.string.tool_trim
    QueueOp.EXTRACT -> R.string.tool_mp3
}

private fun stateRes(state: QueueJobState): Int = when (state) {
    QueueJobState.WAITING -> R.string.m8_state_waiting
    QueueJobState.RUNNING -> R.string.m8_state_running
    QueueJobState.DONE -> R.string.m8_state_done
    QueueJobState.FAILED -> R.string.m8_state_failed
    QueueJobState.CANCELLED -> R.string.m8_state_cancelled
}

@Composable
private fun QueueRadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 4.dp)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
fun BatchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var op by remember { mutableStateOf(QueueOp.COMPRESS) }
    var quality by remember { mutableStateOf(1) }
    var startText by remember { mutableStateOf("0") }
    var endText by remember { mutableStateOf("") }
    var mp3 by remember { mutableStateOf(true) }
    var bitrate by remember { mutableStateOf(192) }
    var rangeError by remember { mutableStateOf(false) }
    var addedCount by remember { mutableStateOf(-1) }
    var addFailed by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        adding = true
        scope.launch {
            var added = 0
            var failed = 0
            val now = System.currentTimeMillis()
            for (uri in uris) {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: Exception) { }
                val info = withContext(Dispatchers.IO) {
                    try { inspectVideo(context, uri) } catch (e: Exception) { null }
                }
                if (info == null) {
                    failed++
                    continue
                }
                val durationSec = info.durationMs / 1000.0
                var startSec = 0.0
                var endSec = durationSec
                var enqueueFailed: String? = null
                if (op == QueueOp.TRIM) {
                    startSec = startText.toDoubleOrNull() ?: -1.0
                    endSec = if (endText.isBlank()) durationSec
                    else endText.toDoubleOrNull() ?: durationSec
                    enqueueFailed = MediaCommands.trimRangeError(
                        startSec, endSec, durationSec
                    )
                }
                val job = QueueJob(
                    id = UUID.randomUUID().toString(),
                    op = op,
                    uri = uri.toString(),
                    name = info.name,
                    durationMs = info.durationMs,
                    sourceHeight = info.displayHeight,
                    quality = quality,
                    startSec = startSec,
                    endSec = endSec,
                    mp3 = mp3,
                    bitrateKbps = bitrate,
                    state = if (enqueueFailed != null) QueueJobState.FAILED
                    else QueueJobState.WAITING,
                    errorExcerpt = enqueueFailed ?: "",
                    createdAt = now
                )
                withContext(Dispatchers.IO) {
                    JobQueueRepository.update(context) { it.add(job) }
                }
                added++
            }
            adding = false
            addedCount = added
            addFailed = failed > 0
            if (added > 0) QueueService.startDrain(context)
        }
    }
    val pickRequest = androidx.activity.result.PickVisualMediaRequest(
        ActivityResultContracts.PickVisualMedia.VideoOnly
    )

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp)
            .verticalScroll(rememberScrollState())
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        Text(
            text = stringResource(R.string.tool_batch),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.m8_batch_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))

        Text(stringResource(R.string.m8_operation), style = MaterialTheme.typography.titleSmall)
        QueueOp.entries.forEach { o ->
            QueueRadioRow(stringResource(opTitleRes(o)), op == o) { op = o }
        }
        Spacer(Modifier.height(12.dp))

        when (op) {
            QueueOp.COMPRESS -> {
                Text(stringResource(R.string.m2_quality), style = MaterialTheme.typography.titleSmall)
                QueueRadioRow(stringResource(R.string.m2_quality_high), quality == 0) { quality = 0 }
                QueueRadioRow(stringResource(R.string.m2_quality_balanced), quality == 1) { quality = 1 }
                QueueRadioRow(stringResource(R.string.m2_quality_small), quality == 2) { quality = 2 }
            }
            QueueOp.TRIM -> {
                Text(
                    stringResource(R.string.m8_trim_batch_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it; rangeError = false },
                    label = { Text(stringResource(R.string.m2_trim_start)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = endText,
                    onValueChange = { endText = it; rangeError = false },
                    label = { Text(stringResource(R.string.m2_trim_end)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                if (rangeError) {
                    Text(
                        stringResource(R.string.m2_range_error),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
            QueueOp.EXTRACT -> {
                Text(stringResource(R.string.m2_format), style = MaterialTheme.typography.titleSmall)
                QueueRadioRow("MP3", mp3) { mp3 = true }
                QueueRadioRow("WAV", !mp3) { mp3 = false }
                if (mp3) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.m2_bitrate), style = MaterialTheme.typography.titleSmall)
                    listOf(64, 96, 128, 192, 320).forEach { b ->
                        QueueRadioRow("$b kbps", bitrate == b) { bitrate = b }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        GoldButton(
            text = stringResource(R.string.m8_pick_videos),
            enabled = !adding,
            onClick = {
                if (op == QueueOp.TRIM) {
                    val s = startText.toDoubleOrNull()
                    val e = if (endText.isBlank()) null else endText.toDoubleOrNull()
                    if (s == null || s < 0.0 || (endText.isNotBlank() && (e == null || e <= s))) {
                        rangeError = true
                        return@GoldButton
                    }
                }
                addedCount = -1
                addFailed = false
                picker.launch(pickRequest)
            }
        )
        if (addedCount >= 0) {
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.m8_added, addedCount),
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (addFailed) {
            Text(
                stringResource(R.string.m8_add_failed),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Composable
fun QueueScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var localJobs by remember { mutableStateOf<List<QueueJob>>(emptyList()) }
    val serviceJobs by QueueService.jobsState.collectAsState()
    val runningId by QueueService.runningJobId.collectAsState()
    val progress by QueueService.progress.collectAsState()
    var savedNote by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        localJobs = withContext(Dispatchers.IO) {
            JobQueueRepository.load(context).all()
        }
        QueueService.refresh(context)
    }
    // The service snapshot wins while it is the one working;
    // both read the same persisted queue.
    val jobs = if (serviceJobs.isNotEmpty() || runningId != null) serviceJobs else localJobs

    fun reload() {
        scope.launch {
            localJobs = withContext(Dispatchers.IO) {
                JobQueueRepository.load(context).all()
            }
        }
    }

    // Document-picker fallback for a Save whose direct
    // publish returned null (pre-API-29 devices), mirroring
    // the single-file tools: the copy finishing is what
    // registers the Project.
    var pendingSaveJob by remember { mutableStateOf<QueueJob?>(null) }
    val docSaveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { dest: Uri? ->
        val job = pendingSaveJob
        pendingSaveJob = null
        if (dest != null && job != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val file = File(job.outputPath)
                    context.contentResolver.openOutputStream(dest)?.use { out ->
                        file.inputStream().use { it.copyTo(out, 1 shl 16) }
                    }
                    ProjectsRepository.register(
                        context, queueProjectKind(job.op), file.name,
                        dest.toString(), job.name
                    )
                    JobQueueRepository.update(context) {
                        it.markSaved(job.id, dest.toString())
                    }
                } catch (e: Exception) { }
            }
            savedNote = File(job.outputPath).name
            QueueService.refresh(context)
            reload()
        }
    }

    fun saveJob(job: QueueJob) {
        val file = File(job.outputPath)
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                if (job.op == QueueOp.EXTRACT) saveToDownloads(context, file)
                else saveVideoToGallery(context, file)
            }
            if (uri != null) {
                withContext(Dispatchers.IO) {
                    ProjectsRepository.register(
                        context, queueProjectKind(job.op), file.name,
                        uri.toString(), job.name
                    )
                    JobQueueRepository.update(context) {
                        it.markSaved(job.id, uri.toString())
                    }
                }
                savedNote = file.name
                QueueService.refresh(context)
                reload()
            } else {
                pendingSaveJob = job
                docSaveLauncher.launch(file.name)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        Text(
            text = stringResource(R.string.tool_queue),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(12.dp))

        val anyWaiting = jobs.any { it.state == QueueJobState.WAITING }
        Row {
            if (runningId != null) {
                TextButton(onClick = { QueueService.cancelCurrent(context) }) {
                    Text(stringResource(R.string.m8_cancel_current))
                }
                TextButton(onClick = { QueueService.stopQueue(context) }) {
                    Text(stringResource(R.string.m8_stop_queue))
                }
            } else if (anyWaiting) {
                TextButton(onClick = { QueueService.startDrain(context) }) {
                    Text(stringResource(R.string.m8_start_queue))
                }
            }
            if (anyWaiting) {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            JobQueueRepository.update(context) { it.clearWaiting() }
                        }
                        QueueService.refresh(context)
                        reload()
                    }
                }) {
                    Text(stringResource(R.string.m8_clear_waiting))
                }
            }
        }
        if (runningId != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            )
        }
        savedNote?.let {
            Text(
                stringResource(R.string.m8_saved_note, it),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }

        if (jobs.isEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.m8_queue_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@Column
        }
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(jobs, key = { it.id }) { job ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            job.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            stringResource(opTitleRes(job.op)) + " · " +
                                stringResource(stateRes(job.state)),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (job.state == QueueJobState.FAILED)
                                MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (job.state == QueueJobState.DONE) {
                            val f = File(job.outputPath)
                            Text(
                                f.name + " · " + formatSize(f.length()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (job.state == QueueJobState.FAILED && job.errorExcerpt.isNotEmpty()) {
                            Text(
                                job.errorExcerpt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Row {
                            if (job.state == QueueJobState.DONE && job.savedLocator.isEmpty()) {
                                TextButton(onClick = { saveJob(job) }) {
                                    Text(
                                        stringResource(
                                            if (job.op == QueueOp.EXTRACT) R.string.m2_save
                                            else R.string.m2_save_studio
                                        )
                                    )
                                }
                            }
                            if (job.state == QueueJobState.DONE && job.savedLocator.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.m8_saved),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 12.dp)
                                )
                            }
                            if (job.state != QueueJobState.RUNNING) {
                                TextButton(onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            JobQueueRepository.update(context) {
                                                it.remove(job.id)
                                            }
                                        }
                                        QueueService.refresh(context)
                                        reload()
                                    }
                                }) {
                                    Text(stringResource(R.string.m8_remove))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
