package com.hilalsameer.videoaistudio.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.hilalsameer.videoaistudio.R
import com.hilalsameer.videoaistudio.StudioState
import com.hilalsameer.videoaistudio.SubtitleJobState
import com.hilalsameer.videoaistudio.SubtitleService
import com.hilalsameer.videoaistudio.TranscribeJobState
import com.hilalsameer.videoaistudio.TranscribeService
import com.hilalsameer.videoaistudio.TranslateJobState
import com.hilalsameer.videoaistudio.TranslateService
import com.hilalsameer.videoaistudio.data.VideoInfo
import com.hilalsameer.videoaistudio.data.formatDuration
import com.hilalsameer.videoaistudio.data.formatSize
import com.hilalsameer.videoaistudio.data.inspectVideo
import com.hilalsameer.videoaistudio.media.AsrSegment
import com.hilalsameer.videoaistudio.media.AutoSync
import com.hilalsameer.videoaistudio.media.BurnColour
import com.hilalsameer.videoaistudio.media.BurnStyle
import com.hilalsameer.videoaistudio.media.DraftsRepository
import com.hilalsameer.videoaistudio.media.SubtitlesDraft
import com.hilalsameer.videoaistudio.media.ProjectEntry
import com.hilalsameer.videoaistudio.media.ProjectKind
import com.hilalsameer.videoaistudio.media.ProjectsRepository
import com.hilalsameer.videoaistudio.media.SrtParser
import com.hilalsameer.videoaistudio.media.SubtitleFormat
import com.hilalsameer.videoaistudio.media.ValidationReport
import com.hilalsameer.videoaistudio.media.cueAt
import com.hilalsameer.videoaistudio.media.saveVideoToGallery
import com.hilalsameer.videoaistudio.media.validateExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Subtitles tool (0.11.0, TD-031) — dashboard slot 6,
 * Milestone 6 completed for real: pick a video, pick
 * subtitles (the latest transcription, the latest
 * translation, a saved Project, or an imported SRT file),
 * edit cue TEXT on a working copy, preview the cues over the
 * video, choose a minimal style, and burn the subtitles into
 * the picture with the libass engine the app already ships.
 *
 * Timing is never edited here: the correction stations own
 * timing nudges (TD-028), and duplicating them would give one
 * cue two masters. The source SRT is never overwritten —
 * edits live in this screen's working copy, the burn reads a
 * snapshot written to the cache, and the burned video is
 * saved only when the owner presses Save (the standing
 * manual-save rule).
 *
 * 0.11.1 (TD-032): the working session is a work draft
 * ([DraftsRepository], the TD-026 pattern) — video, source,
 * cue edits and style survive leaving the tool and the app
 * closing, and the previews gained the shared seek bar.
 */
@Composable
fun SubtitlesToolScreen(state: StudioState, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val job by SubtitleService.state.collectAsState()
    val asrJob by TranscribeService.state.collectAsState()
    val mtJob by TranslateService.state.collectAsState()

    // The working copy of the chosen subtitles.
    val cues = remember { mutableStateListOf<AsrSegment>() }
    var sourceName by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf(false) }
    var showProjects by remember { mutableStateOf(false) }
    var projects by remember { mutableStateOf<List<ProjectEntry>>(emptyList()) }

    // 0.11.1 (TD-032): the session's provenance, kept with
    // the working copy so the work draft can describe — and
    // restore — exactly what he was doing.
    var sourceKind by remember { mutableStateOf("") }
    var sourceLocator by remember { mutableStateOf<String?>(null) }
    var draftVideoGone by remember { mutableStateOf(false) }
    var restoreDone by remember { mutableStateOf(false) }

    // Style (TD-031): size step, colour, position, box.
    var sizeStep by remember { mutableIntStateOf(1) }
    var colour by remember { mutableStateOf(BurnColour.WHITE) }
    var lowerThird by remember { mutableStateOf(false) }
    var box by remember { mutableStateOf(false) }
    val style = BurnStyle(sizeStep, colour, lowerThird, box)

    // 0.11.4 (TD-035): the auto-sync toggle — persisted in
    // the work draft with the style, default off. Off, the
    // burn is the pre-0.11.4 behaviour unchanged.
    var autoSync by remember { mutableStateOf(false) }

    var savedToStudio by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<File?>(null) }
    var resultReport by remember { mutableStateOf<ValidationReport?>(null) }
    var resultPlaySignal by remember { mutableIntStateOf(0) }

    val doneJob = job as? SubtitleJobState.Done
    LaunchedEffect(doneJob) {
        resultReport = null
        if (doneJob != null) {
            // 0.11.4 (TD-035): a burn whose auto-sync applied
            // hands the corrected cues back — they become the
            // working copy, so the preview overlay and the
            // work draft carry the corrected timings and a
            // later re-burn re-measures ≈0 instead of
            // compounding the shift.
            val sync = doneJob.sync
            if (sync != null && sync.applied &&
                sync.shifted.isNotEmpty() && sync.shifted != cues.toList()
            ) {
                cues.clear()
                cues.addAll(sync.shifted)
            }
            resultReport = withContext(Dispatchers.IO) {
                validateExport(doneJob.outputFile)
            }
        }
    }
    LaunchedEffect(showProjects) {
        if (showProjects) {
            projects = withContext(Dispatchers.IO) {
                ProjectsRepository.load(context).filter {
                    it.kind == ProjectKind.TRANSCRIPT || it.kind == ProjectKind.TRANSLATION
                }
            }
        }
    }

    // 0.11.1 (TD-032): the work draft comes back — the
    // correction stations' pattern (TD-026) applied to this
    // tool, whose 0.11.0 session lived in screen state only
    // and vanished with the screen. Entering the tool
    // restores the video, the source, the cue list WITH his
    // text edits and the style. A draft whose video can no
    // longer be read keeps its cues and style and says so
    // on screen (the re-import path is the picker below);
    // nothing crashes and the burn re-enables the moment a
    // readable video and the cues meet again.
    LaunchedEffect(Unit) {
        val draft = withContext(Dispatchers.IO) {
            DraftsRepository.loadSubtitles(context)
        }
        if (draft != null) {
            val dUri = draft.videoUri
            if (!dUri.isNullOrEmpty() && dUri != state.currentUri?.toString()) {
                val uri = Uri.parse(dUri)
                val info = withContext(Dispatchers.IO) {
                    try { inspectVideo(context, uri) } catch (e: Exception) { null }
                }
                if (info != null) {
                    state.currentUri = uri
                    state.currentInfo = info
                } else {
                    draftVideoGone = true
                }
            }
            if (draft.segments.isNotEmpty()) {
                cues.clear()
                cues.addAll(draft.segments)
                sourceName = draft.sourceName
                sourceKind = draft.sourceKind
                sourceLocator = draft.sourceLocator
            }
            sizeStep = draft.sizeStep
            colour = try {
                BurnColour.valueOf(draft.colour)
            } catch (e: Exception) {
                BurnColour.WHITE
            }
            lowerThird = draft.lowerThird
            box = draft.box
            autoSync = draft.autoSync
        }
        restoreDone = true
    }

    // …and the draft is kept. Any change to the working
    // copy, its provenance, the style or the video re-saves
    // it, debounced — a cue edit is a stream of keystrokes,
    // not a save per letter. An emptied working copy saves
    // nothing here; the draft's endings belong to the
    // explicit clears (a different video chosen with work
    // loaded, a burn completed and saved).
    val cuesSnapshot = cues.toList()
    LaunchedEffect(
        cuesSnapshot, sourceName, sourceKind,
        sizeStep, colour, lowerThird, box, autoSync, state.currentUri
    ) {
        if (!restoreDone || cuesSnapshot.isEmpty()) return@LaunchedEffect
        delay(600)
        val infoNow = state.currentInfo
        withContext(Dispatchers.IO) {
            DraftsRepository.saveSubtitles(
                context,
                SubtitlesDraft(
                    segments = cuesSnapshot,
                    videoUri = state.currentUri?.toString(),
                    videoName = infoNow?.name ?: "",
                    videoDurationMs = infoNow?.durationMs ?: 0L,
                    sourceKind = sourceKind,
                    sourceName = sourceName,
                    sourceLocator = sourceLocator,
                    sizeStep = sizeStep,
                    colour = colour.name,
                    lowerThird = lowerThird,
                    box = box,
                    savedAt = System.currentTimeMillis(),
                    autoSync = autoSync
                )
            )
        }
    }

    fun loadSource(
        name: String,
        segments: List<AsrSegment>,
        kind: String,
        locator: String? = null
    ) {
        cues.clear()
        cues.addAll(segments)
        sourceName = name
        sourceKind = kind
        sourceLocator = locator
        importError = false
        savedToStudio = false
        restoreDone = true
    }

    // Gallery (photo) picker, videos only — the same import
    // path as the other tools.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) { }
            // 0.11.1 (TD-032): a DIFFERENT video chosen while
            // subtitle work is loaded starts a genuinely new
            // job — the old draft's lifetime ends here rather
            // than gluing one film's lines onto another film.
            if (cues.isNotEmpty() &&
                uri.toString() != state.currentUri?.toString()
            ) {
                cues.clear()
                sourceName = ""
                sourceKind = ""
                sourceLocator = null
                scope.launch(Dispatchers.IO) {
                    DraftsRepository.clearSubtitles(context)
                }
            }
            draftVideoGone = false
            state.currentUri = uri
            scope.launch {
                val info = withContext(Dispatchers.IO) {
                    try { inspectVideo(context, uri) } catch (e: Exception) { null }
                }
                if (info != null) state.currentInfo = info
            }
        }
    }
    val videoPickerRequest = androidx.activity.result.PickVisualMediaRequest(
        ActivityResultContracts.PickVisualMedia.VideoOnly
    )

    fun readSrtBytes(
        read: () -> String?,
        name: String,
        kind: String,
        locator: String? = null
    ) {
        scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                try {
                    read()?.let { SrtParser.parse(it) }
                } catch (e: Exception) {
                    null
                }
            }
            if (parsed.isNullOrEmpty()) {
                importError = true
            } else {
                loadSource(name, parsed, kind, locator)
            }
        }
    }

    val srtPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val name = try {
                context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (ni >= 0) c.getString(ni) else null
                    } else {
                        null
                    }
                }
            } catch (e: Exception) {
                null
            } ?: "subtitles.srt"
            scope.launch {
                val bytes = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openInputStream(uri)?.use {
                            it.readBytes()
                        }
                    } catch (e: Exception) {
                        null
                    }
                }
                if (bytes == null) {
                    importError = true
                    return@launch
                }
                val parsed = withContext(Dispatchers.IO) {
                    try {
                        SrtParser.parse(bytes.toString(Charsets.UTF_8))
                    } catch (e: Exception) {
                        null
                    }
                }
                if (parsed.isNullOrEmpty()) {
                    importError = true
                } else {
                    // 0.11.1 (TD-032): the imported source is
                    // copied into the app, so it survives with
                    // the draft even if the picked document
                    // later vanishes.
                    withContext(Dispatchers.IO) {
                        DraftsRepository.copyImportedSrt(context, bytes)
                    }
                    loadSource(name, parsed, "imported")
                }
            }
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { dest: Uri? ->
        val file = pendingExport
        pendingExport = null
        if (dest != null && file != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(dest)?.use { out ->
                        file.inputStream().use { it.copyTo(out, 1 shl 16) }
                    }
                    ProjectsRepository.register(
                        context, ProjectKind.SUBTITLED, file.name,
                        dest.toString(), state.currentInfo?.name ?: ""
                    )
                    // 0.11.1 (TD-032): a burn that is saved
                    // ends the draft's lifetime.
                    DraftsRepository.clearSubtitles(context)
                } catch (e: Exception) { }
            }
        }
    }

    fun saveExport(file: File) {
        scope.launch {
            val uri = withContext(Dispatchers.IO) { saveVideoToGallery(context, file) }
            if (uri != null) {
                savedToStudio = true
                withContext(Dispatchers.IO) {
                    ProjectsRepository.register(
                        context, ProjectKind.SUBTITLED, file.name,
                        uri.toString(), state.currentInfo?.name ?: ""
                    )
                    // 0.11.1 (TD-032): a burn that is saved
                    // ends the draft's lifetime.
                    DraftsRepository.clearSubtitles(context)
                }
            } else {
                pendingExport = file
                saveLauncher.launch(file.name)
            }
        }
    }

    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun startBurn() {
        val uri = state.currentUri ?: return
        val info = state.currentInfo ?: return
        if (cues.isEmpty()) return
        savedToStudio = false
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val snapshot = cues.toList()
        val burnStyle = style
        val syncOn = autoSync
        scope.launch {
            val srtFile = withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "burn").apply { mkdirs() }
                File(dir, "burn_subs.srt").apply {
                    writeText(SubtitleFormat.buildSrt(snapshot), Charsets.UTF_8)
                }
            }
            SubtitleService.start(
                context, uri.toString(), info.name, info.durationMs,
                srtFile.absolutePath, burnStyle, syncOn
            )
        }
    }

    val info = state.currentInfo
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)
    ) {
        item {
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(
                text = stringResource(R.string.tool_subtitles),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }

        if (state.currentUri == null || info == null) {
            item {
                Text(
                    text = stringResource(R.string.m2_need_import),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { picker.launch(videoPickerRequest) },
                    modifier = Modifier.fillMaxWidth().height(64.dp)
                ) {
                    Text(
                        stringResource(R.string.import_video),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            return@LazyColumn
        }

        item {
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
                        "${formatDuration(info.durationMs)} · ${formatSize(info.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            TextButton(onClick = { picker.launch(videoPickerRequest) }) {
                Text(stringResource(R.string.m2_change_video))
            }
        }

        // ---- Subtitle source ----
        item {
            Text(
                stringResource(R.string.m6_source_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            val asrDone = asrJob as? TranscribeJobState.Done
            val mtDone = mtJob as? TranslateJobState.Done
            OutlinedButton(
                onClick = {
                    if (asrDone != null) {
                        loadSource(asrDone.inputName, asrDone.segments, "transcription")
                    }
                },
                enabled = asrDone != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.m6_source_latest_transcription)) }
            OutlinedButton(
                onClick = {
                    if (mtDone != null) {
                        loadSource(mtDone.inputName, mtDone.segments, "translation")
                    }
                },
                enabled = mtDone != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.m6_source_latest_translation)) }
            OutlinedButton(
                onClick = { showProjects = !showProjects },
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.m6_source_projects)) }
            OutlinedButton(
                onClick = { srtPicker.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.m6_source_import)) }
            if (showProjects) {
                if (projects.isEmpty()) {
                    Text(
                        stringResource(R.string.m6_no_projects),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                } else {
                    projects.forEach { entry ->
                        TextButton(
                            onClick = {
                                showProjects = false
                                readSrtBytes({
                                    val loc = entry.locator
                                    when {
                                        loc.startsWith("/") ->
                                            File(loc).readText(Charsets.UTF_8)
                                        else -> context.contentResolver
                                            .openInputStream(Uri.parse(loc))?.use {
                                                it.readBytes().toString(Charsets.UTF_8)
                                            }
                                    }
                                }, entry.title, "project", entry.locator)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(entry.title) }
                    }
                }
            }
            if (draftVideoGone) {
                Text(
                    stringResource(R.string.m6_draft_video_gone),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            if (importError) {
                Text(
                    stringResource(R.string.m6_import_error),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            Text(
                text = if (cues.isEmpty()) {
                    stringResource(R.string.m6_source_none)
                } else {
                    stringResource(R.string.m6_source_info, sourceName, cues.size)
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        // ---- Soft preview ----
        item {
            SubtitlePreview(info = info, cues = cues, style = style)
            Text(
                stringResource(R.string.m6_preview_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        // ---- Style ----
        item {
            Text(
                stringResource(R.string.m6_style_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(stringResource(R.string.m6_size), style = MaterialTheme.typography.titleSmall)
            SubRadioRow(stringResource(R.string.m6_size_small), sizeStep == 0) { sizeStep = 0 }
            SubRadioRow(stringResource(R.string.m6_size_medium), sizeStep == 1) { sizeStep = 1 }
            SubRadioRow(stringResource(R.string.m6_size_large), sizeStep == 2) { sizeStep = 2 }
            Text(stringResource(R.string.m6_colour), style = MaterialTheme.typography.titleSmall)
            SubRadioRow(stringResource(R.string.m6_colour_white), colour == BurnColour.WHITE) {
                colour = BurnColour.WHITE
            }
            SubRadioRow(stringResource(R.string.m6_colour_gold), colour == BurnColour.GOLD) {
                colour = BurnColour.GOLD
            }
            SubRadioRow(stringResource(R.string.m6_colour_yellow), colour == BurnColour.YELLOW) {
                colour = BurnColour.YELLOW
            }
            Text(stringResource(R.string.m6_position), style = MaterialTheme.typography.titleSmall)
            SubRadioRow(stringResource(R.string.m6_pos_bottom), !lowerThird) { lowerThird = false }
            SubRadioRow(stringResource(R.string.m6_pos_third), lowerThird) { lowerThird = true }
            Text(stringResource(R.string.m6_box), style = MaterialTheme.typography.titleSmall)
            SubRadioRow(stringResource(R.string.m6_box_on), box) { box = true }
            SubRadioRow(stringResource(R.string.m6_box_off), !box) { box = false }
        }

        // ---- Auto-sync (0.11.4, TD-035) ----
        item {
            Text(
                stringResource(R.string.m6_sync_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            SubRadioRow(stringResource(R.string.m6_sync_on), autoSync) { autoSync = true }
            SubRadioRow(stringResource(R.string.m6_sync_off), !autoSync) { autoSync = false }
        }

        // ---- Burn + result ----
        item {
            when (val j = job) {
                is SubtitleJobState.Preparing -> {
                    Row {
                        CircularProgressIndicator()
                        Text("  " + stringResource(R.string.m2_preparing))
                    }
                }
                is SubtitleJobState.SyncListening -> {
                    if (j.total > 0) {
                        LinearProgressIndicator(
                            progress = { j.done.toFloat() / j.total },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        stringResource(R.string.m6_sync_listening),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    TextButton(onClick = { SubtitleService.cancel(context) }) {
                        Text(stringResource(R.string.m2_cancel))
                    }
                }
                is SubtitleJobState.Running -> {
                    LinearProgressIndicator(
                        progress = { j.fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        stringResource(R.string.m6_burning, (j.fraction * 100).toInt()),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    TextButton(onClick = { SubtitleService.cancel(context) }) {
                        Text(stringResource(R.string.m2_cancel))
                    }
                }
                is SubtitleJobState.Cancelling -> {
                    Text(stringResource(R.string.m6_cancelling))
                }
                else -> {
                    GoldButton(
                        text = stringResource(R.string.m6_burn),
                        onClick = { startBurn() },
                        enabled = cues.isNotEmpty()
                    )
                }
            }

            when (val j = job) {
                is SubtitleJobState.Done -> {
                    Spacer(Modifier.height(16.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            val report = resultReport
                            Text(
                                stringResource(
                                    when {
                                        report == null -> R.string.m6_done
                                        report.valid -> R.string.m2_done
                                        else -> R.string.m2_invalid
                                    }
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            // 0.11.4 (TD-035): the sync outcome
                            // in words — the measured correction
                            // or the honest failure — the same
                            // truth the final notification carries.
                            val sync = j.sync
                            if (sync != null) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = if (sync.applied) {
                                        stringResource(
                                            R.string.m6_sync_applied,
                                            AutoSync.formatShift(sync.shiftMs)
                                        )
                                    } else {
                                        stringResource(R.string.m6_sync_failed)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (report != null) {
                                Spacer(Modifier.height(8.dp))
                                SubResultRow(
                                    stringResource(R.string.meta_file_name), report.fileName
                                )
                                SubResultRow(
                                    stringResource(R.string.m2_result_size),
                                    formatSize(report.sizeBytes)
                                )
                                SubResultRow(
                                    stringResource(R.string.m2_result_duration),
                                    formatDuration(report.durationMs)
                                )
                                SubResultRow(
                                    stringResource(R.string.m2_result_tracks),
                                    report.trackCount.toString()
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            ComparePlayer(file = j.outputFile, playSignal = resultPlaySignal)
                            TextButton(onClick = { resultPlaySignal++ }) {
                                Text(stringResource(R.string.m4_preview_play))
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = { saveExport(j.outputFile) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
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
                is SubtitleJobState.Failed -> {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.m6_failed),
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        j.excerpt,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                    Text(j.logTail, style = MaterialTheme.typography.bodySmall)
                }
                is SubtitleJobState.Cancelled -> {
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.m2_cancelled))
                }
                else -> { }
            }
        }

        // ---- Cue text editing (text only — timing lives in
        // the correction stations, TD-028) ----
        if (cues.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.m6_cues_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            itemsIndexed(cues, key = { idx, _ -> idx }) { idx, cue ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            "${idx + 1} · ${SubtitleFormat.srtTimestamp(cue.startSec)} --> " +
                                SubtitleFormat.srtTimestamp(cue.endSec),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = cue.text,
                            onValueChange = { cues[idx] = cue.copy(text = it) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubRadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 2.dp)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun SubResultRow(label: String, value: String) {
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

/**
 * Soft preview: the video with the current cue drawn as a
 * Compose overlay in the chosen style. No re-encode — the
 * burned video is the final word (the note under the preview
 * says so). The player binding follows the 0.10.4 lesson: the
 * AndroidView update block rebinds a replaced input fully.
 */
@Composable
private fun SubtitlePreview(info: VideoInfo, cues: List<AsrSegment>, style: BurnStyle) {
    val uri = info.uri
    var videoView by remember(uri) { mutableStateOf<VideoView?>(null) }
    var playing by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }
    var positionMs by remember(uri) { mutableIntStateOf(0) }

    fun bindListeners(vv: VideoView) {
        vv.setOnErrorListener { _, _, _ ->
            failed = true
            playing = false
            true
        }
        vv.setOnCompletionListener {
            playing = false
            positionMs = 0
            try { vv.seekTo(0) } catch (e: Exception) { }
        }
    }

    LaunchedEffect(playing) {
        while (playing) {
            positionMs = try {
                videoView?.currentPosition ?: 0
            } catch (e: Exception) {
                0
            }
            delay(250)
        }
    }

    DisposableEffect(uri) {
        onDispose {
            try { videoView?.stopPlayback() } catch (e: Exception) { }
            videoView = null
        }
    }

    // 0.11.2 (TD-033): the mini seek bar lives inside the
    // film — shared auto-hide controls, toggled by a tap on
    // the picture — and the screen stays awake while the
    // preview plays.
    val controls = rememberAutoHideControls(uri)
    KeepScreenOnWhile(playing)

    val cue = cueAt(cues, positionMs / 1000.0)
    val cueColour = when (style.colour) {
        BurnColour.WHITE -> Color.White
        BurnColour.GOLD -> StudioTokens.Gold
        BurnColour.YELLOW -> Color(0xFFFFFF00)
    }
    val cueSize = when (style.sizeStep) {
        0 -> 15.sp
        2 -> 24.sp
        else -> 19.sp
    }

    Column {
        Box(
            modifier = Modifier.fillMaxWidth().height(220.dp).background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).also { vv ->
                        videoView = vv
                        vv.tag = uri
                        bindListeners(vv)
                        vv.setVideoURI(uri)
                    }
                },
                update = { vv ->
                    videoView = vv
                    if (vv.tag != uri) {
                        vv.tag = uri
                        try { vv.stopPlayback() } catch (e: Exception) { }
                        bindListeners(vv)
                        vv.setVideoURI(uri)
                        playing = false
                        positionMs = 0
                        failed = false
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            // The tap layer: a tap on the film toggles the
            // mini seek bar (0.11.2, TD-033).
            Box(
                modifier = Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { controls.onTap() }
            )
            if (cue != null) {
                Text(
                    text = cue.text,
                    color = cueColour,
                    fontSize = cueSize,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = 16.dp, end = 16.dp,
                            // 0.11.2: while the mini bar is
                            // visible the cue rides above it,
                            // so the two never collide; the
                            // lower-third placement already
                            // clears it.
                            bottom = when {
                                style.lowerThird -> 62.dp
                                controls.visible -> 46.dp
                                else -> 14.dp
                            }
                        )
                        .then(
                            if (style.box) {
                                Modifier
                                    .background(
                                        Color.Black.copy(alpha = 0.55f),
                                        RoundedCornerShape(6.dp)
                                    )
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            } else {
                                Modifier
                            }
                        )
                )
            }
            if (controls.visible) {
                // The mini seek bar inside the film's foot.
                // Its seek writes positionMs itself, so the
                // cue overlay — which reads positionMs —
                // shows the cue of the NEW position at once,
                // playing or paused (the 0.11.1 contract).
                InFilmSeekBar(
                    positionMs = positionMs.toLong(),
                    durationMs = info.durationMs,
                    onSeek = { target ->
                        try { videoView?.seekTo(target) } catch (e: Exception) { }
                        positionMs = target
                        controls.onInteract()
                    },
                    onDrag = { controls.onInteract() },
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }
        if (failed) {
            Text(
                stringResource(R.string.m4_preview_failed),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp)
            )
        } else {
            Row(modifier = Modifier.padding(top = 8.dp)) {
                Button(
                    onClick = {
                        val vv = videoView ?: return@Button
                        try {
                            if (playing) {
                                vv.pause()
                                playing = false
                            } else {
                                vv.start()
                                playing = true
                            }
                        } catch (e: Exception) {
                            failed = true
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (playing) R.string.m4_preview_pause
                            else R.string.m4_preview_play
                        )
                    )
                }
                OutlinedButton(
                    onClick = {
                        try {
                            videoView?.pause()
                            videoView?.seekTo(0)
                        } catch (e: Exception) { }
                        playing = false
                        positionMs = 0
                    },
                    modifier = Modifier.padding(start = 8.dp)
                ) {
                    Text(stringResource(R.string.m4_preview_stop))
                }
            }
        }
    }
}
