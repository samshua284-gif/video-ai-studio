package com.hilalsameer.videoaistudio.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.hilalsameer.videoaistudio.KEY_ASR_LANG
import com.hilalsameer.videoaistudio.R
import com.hilalsameer.videoaistudio.STUDIO_PREFS
import com.hilalsameer.videoaistudio.StudioState
import com.hilalsameer.videoaistudio.TranscribeJobState
import com.hilalsameer.videoaistudio.TranscribeService
import com.hilalsameer.videoaistudio.TranslateJobState
import com.hilalsameer.videoaistudio.TranslateService
import com.hilalsameer.videoaistudio.data.VideoInfo
import com.hilalsameer.videoaistudio.data.inspectVideo
import com.hilalsameer.videoaistudio.media.AsrSegment
import com.hilalsameer.videoaistudio.media.CorrectionMemory
import com.hilalsameer.videoaistudio.media.DraftsRepository
import com.hilalsameer.videoaistudio.media.MtLanguages
import com.hilalsameer.videoaistudio.media.ProjectKind
import com.hilalsameer.videoaistudio.media.ProjectsRepository
import com.hilalsameer.videoaistudio.media.SrtParser
import com.hilalsameer.videoaistudio.media.StationNav
import com.hilalsameer.videoaistudio.media.SubtitleFormat
import com.hilalsameer.videoaistudio.media.SubtitleMerge
import com.hilalsameer.videoaistudio.media.exportsDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One part in the TD-009 merge list, in the owner's pick order. */
private data class MergePart(
    val name: String,
    val segments: List<AsrSegment>,
    var durationText: String
)

private fun parseDurationSec(text: String): Double? {
    val t = text.trim()
    if (t.isEmpty()) return null
    return if (t.contains(':')) {
        val bits = t.split(':')
        if (bits.size != 2) return null
        val m = bits[0].trim().toDoubleOrNull() ?: return null
        val s = bits[1].trim().toDoubleOrNull() ?: return null
        val total = m * 60 + s
        if (total > 0) total else null
    } else {
        t.toDoubleOrNull()?.takeIf { it > 0 }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TranslateToolScreen(state: StudioState, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val asrJob by TranscribeService.state.collectAsState()
    val job by TranslateService.state.collectAsState()

    val studioPrefs = remember {
        context.getSharedPreferences(STUDIO_PREFS, Context.MODE_PRIVATE)
    }
    var srcLang by remember {
        val asr = studioPrefs.getString(KEY_ASR_LANG, "") ?: ""
        mutableStateOf(if (MtLanguages.codes.containsKey(asr)) asr else "en")
    }
    var tgtLang by remember { mutableStateOf(if (srcLang == "ar") "en" else "ar") }

    // The working source: latest transcription, an imported SRT,
    // or merged parts — whichever the owner picked last.
    var sourceSegments by remember { mutableStateOf<List<AsrSegment>?>(null) }
    var sourceName by remember { mutableStateOf("") }
    var sourceNote by remember { mutableStateOf("") }
    // 0.10.1 (TD-026): whether the working source is the latest
    // transcription — then its media is the transcription's
    // input, and the translation draft (and the correction
    // station's hear-the-cue) may know it. An imported or
    // merged SRT has no media.
    var sourceFromAsr by remember { mutableStateOf(false) }
    // 0.11.3 (TD-034): the exact Done instance the working
    // source was adopted from, so a NEWER Done arriving in
    // TranscribeService.state is recognised as a different
    // transcription, not the same one re-emitted.
    var adoptedAsr by remember { mutableStateOf<TranscribeJobState.Done?>(null) }
    // 0.10.1 (TD-026): the translation correction station's
    // session state, mirroring the transcription station's.
    var correcting by remember { mutableStateOf(false) }
    var memoryForSession by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // The media of a restored draft, re-inspected at restore
    // time for the station's preview.
    var restoredMediaInfo by remember { mutableStateOf<VideoInfo?>(null) }

    // 0.10.2 (TD-027): while the correction station is
    // open, the system back exits the STATION to this
    // screen. The station is a branch of this destination,
    // not a destination of its own, so without this handler
    // the system back pops the whole tool to the dashboard.
    BackHandler(enabled = correcting) {
        correcting = StationNav.exit(correcting)
    }
    val mergeParts = remember { mutableStateListOf<MergePart>() }
    var importError by remember { mutableStateOf(false) }

    var editedText by remember { mutableStateOf("") }
    var pendingExport by remember { mutableStateOf<File?>(null) }

    val doneState = job as? TranslateJobState.Done
    LaunchedEffect(doneState) {
        if (doneState != null) editedText = SubtitleFormat.buildTxt(doneState.segments)
    }
    val lastAsr = asrJob as? TranscribeJobState.Done
    // 0.11.3 (TD-034): while the working source IS the latest
    // transcription, it follows the latest transcription. The
    // holder is TranscribeService.state, a StateFlow the
    // service replaces at every finish (a fresh job at
    // TranscribeService.kt's finish(Done), a correction save
    // via applyCorrectedSegments, a draft restore via
    // restoreFromDraft) — but until this fix the adopt below
    // ran only while NO source was set, so the tool pinned
    // the Done it first composed over (in the owner's report
    // an older, draft-restored result) and a transcription
    // finished afterwards never replaced it. Now a new Done
    // re-adopts when the current source is that adopted
    // transcription; a source the owner picked himself (an
    // imported SRT, merged parts) is never overridden.
    LaunchedEffect(lastAsr) {
        if (lastAsr != null && lastAsr.segments.isNotEmpty() &&
            (sourceSegments == null || (sourceFromAsr && adoptedAsr !== lastAsr))
        ) {
            sourceSegments = lastAsr.segments
            sourceName = lastAsr.inputName
            sourceNote = "asr"
            sourceFromAsr = true
            adoptedAsr = lastAsr
        }
    }

    // 0.10.1 (TD-026): the translation work draft comes back,
    // exactly as in transcription — opening the tool idle over
    // a saved draft restores it as the Done state, with its
    // own language pair, and re-inspects its media for the
    // correction station's preview when it is still readable.
    LaunchedEffect(Unit) {
        if (TranslateService.state.value is TranslateJobState.Idle) {
            val draft = withContext(Dispatchers.IO) {
                DraftsRepository.loadTranslation(context)
            }
            if (draft != null &&
                TranslateService.state.value is TranslateJobState.Idle
            ) {
                TranslateService.restoreFromDraft(draft)
                srcLang = draft.srcLang
                tgtLang = draft.tgtLang
                val uriStr = draft.mediaUri
                if (!uriStr.isNullOrEmpty()) {
                    val info = withContext(Dispatchers.IO) {
                        try {
                            inspectVideo(context, Uri.parse(uriStr))
                        } catch (e: Exception) {
                            null
                        }
                    }
                    if (info != null) restoredMediaInfo = info
                }
            }
        }
    }

    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun readSrt(uri: Uri, onOk: (String, List<AsrSegment>) -> Unit) {
        scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                try {
                    val name = context.contentResolver.query(
                        uri, null, null, null, null
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (ni >= 0) c.getString(ni) else null
                        } else {
                            null
                        }
                    } ?: "subtitles.srt"
                    val text = context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    } ?: ""
                    name to SrtParser.parse(text)
                } catch (e: Exception) {
                    null
                }
            }
            if (parsed == null || parsed.second.isEmpty()) {
                importError = true
            } else {
                importError = false
                onOk(parsed.first, parsed.second)
            }
        }
    }

    var pickerMode by remember { mutableStateOf(0) } // 0 = source, 1 = merge part
    val srtPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            readSrt(uri) { name, segs ->
                if (pickerMode == 1) {
                    mergeParts.add(MergePart(name, segs, ""))
                } else {
                    sourceSegments = segs
                    sourceName = name
                    sourceNote = "file"
                    sourceFromAsr = false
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
                    // 0.9.0 (TD-016): the copy finished — the work
                    // joins Projects under the picked document.
                    // 0.9.4 (TD-022): with the service auto-save
                    // removed, this manual export is the ONLY
                    // registration point for a translation — an
                    // unexported translation registers nothing.
                    ProjectsRepository.register(
                        context, ProjectKind.TRANSLATION, file.name,
                        dest.toString(), sourceName
                    )
                } catch (e: Exception) { }
            }
        }
    }

    fun harvestMemory() {
        val d = doneState ?: return
        val pairs = CorrectionMemory.harvest(d.source, d.segments, editedText)
        if (pairs.isNotEmpty()) {
            val prefs = context.getSharedPreferences(
                TranslateService.MEMORY_PREFS, Context.MODE_PRIVATE
            )
            prefs.edit().apply {
                pairs.forEach { (k, v) -> putString(k, v) }
                apply()
            }
        }
    }

    fun export(name: String, content: String) {
        harvestMemory()
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                File(exportsDir(context), name).apply {
                    writeText(content, Charsets.UTF_8)
                }
            }
            pendingExport = f
            saveLauncher.launch(f.name)
        }
    }

    fun startJob() {
        val segs = sourceSegments ?: return
        // TD-026: tell the service where this source was heard
        // from, when it was heard from anywhere — the finished
        // job's work draft carries it to the correction
        // station. An imported or merged SRT passes null.
        TranslateService.sourceMediaUri =
            if (sourceFromAsr) state.currentUri?.toString() else null
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        TranslateService.start(
            context,
            SubtitleFormat.buildSrt(segs),
            sourceName.ifEmpty { "subtitles" },
            state.currentInfo?.title,
            srcLang, tgtLang
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState())
    ) {
        // 0.10.1 (TD-026): while the translation correction
        // station is open it owns the screen, exactly as the
        // transcription station does. It receives the Done
        // result's source and translated segments, the job's
        // language pair and the translation-memory snapshot;
        // its save makes the corrected cues the result and
        // refreshes the work draft.
        // 0.10.2 (TD-027): the decision is taken FIRST,
        // before this tool's own header is composed — until
        // 0.10.1 the header, with its dashboard-bound back
        // button, sat live above the station, so the first
        // back on screen left the tool entirely. Now the
        // station is the only thing composed while it is
        // open, and every exit (save, the station's back,
        // the system back above) is the StationNav exit:
        // back to this screen and its result.
        if (StationNav.screen(correcting, doneState != null) ==
            StationNav.Screen.STATION
        ) {
            val ds = doneState!!
            TranslationCorrectionScreen(
                info = if (sourceFromAsr) state.currentInfo else restoredMediaInfo,
                source = ds.source,
                segments = ds.segments,
                srcLang = ds.srcLang,
                tgtLang = ds.tgtLang,
                memory = memoryForSession,
                onSave = { corrected, pairs ->
                    if (pairs.isNotEmpty()) {
                        val prefs = context.getSharedPreferences(
                            TranslateService.MEMORY_PREFS, Context.MODE_PRIVATE
                        )
                        prefs.edit().apply {
                            pairs.forEach { (k, v) -> putString(k, v) }
                            apply()
                        }
                    }
                    TranslateService.applyCorrectedSegments(context, corrected)
                    correcting = StationNav.exit(correcting)
                },
                onCancel = { correcting = StationNav.exit(correcting) }
            )
            return@Column
        }

        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        Text(
            text = stringResource(R.string.tool_translate),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(12.dp))

        HowToCard(
            steps = listOf(
                stringResource(R.string.m5_howto_1),
                stringResource(R.string.m5_howto_2),
                stringResource(R.string.m5_howto_3),
                stringResource(R.string.m5_howto_4),
                stringResource(R.string.m5_howto_5)
            )
        )
        Spacer(Modifier.height(12.dp))

        // ---- Source selection ----
        if (lastAsr != null && lastAsr.segments.isNotEmpty()) {
            TextButton(onClick = {
                sourceSegments = lastAsr.segments
                sourceName = lastAsr.inputName
                sourceNote = "asr"
                sourceFromAsr = true
                adoptedAsr = lastAsr
            }) {
                // 0.11.3 (TD-034): the choice names the file
                // it will take and counts its lines as lines
                // — until now it showed a bare count labelled
                // "parts", so the owner could not see WHICH
                // transcription was the latest.
                Text(
                    stringResource(
                        R.string.m5_source_last, lastAsr.inputName, lastAsr.segments.size
                    )
                )
            }
        }
        OutlinedButton(
            onClick = { pickerMode = 0; srtPicker.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.m5_import_srt)) }
        if (sourceSegments != null) {
            // 0.11.3 (TD-034): the chosen source states its
            // identity plainly before the job starts — file
            // name, line count, part count — as the Subtitles
            // tool already did (m6_source_info). A plain
            // transcription or an imported SRT is one part;
            // a merged source counts its merge parts.
            Text(
                stringResource(
                    R.string.m5_source_identity, sourceName, sourceSegments!!.size,
                    if (sourceNote == "merged") mergeParts.size else 1
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (importError) {
            Text(
                stringResource(R.string.m5_err_empty),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        // ---- Merge (TD-009) ----
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.m5_merge_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        mergeParts.forEachIndexed { i, part ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        stringResource(R.string.m5_merge_part, i + 1, part.name, part.segments.size),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = part.durationText,
                        onValueChange = { v ->
                            mergeParts[i] = part.copy(durationText = v)
                        },
                        label = { Text(stringResource(R.string.m5_merge_duration_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    )
                }
            }
        }
        Row(modifier = Modifier.padding(top = 8.dp)) {
            OutlinedButton(onClick = { pickerMode = 1; srtPicker.launch(arrayOf("*/*")) }) {
                Text(stringResource(R.string.m5_merge_add))
            }
            val durations = mergeParts.map { parseDurationSec(it.durationText) }
            Button(
                onClick = {
                    val merged = SubtitleMerge.merge(
                        mergeParts.map { it.segments },
                        durations.map { it!! }
                    )
                    sourceSegments = merged
                    sourceName = mergeParts.firstOrNull()?.name ?: "merged"
                    sourceNote = "merged"
                    sourceFromAsr = false
                },
                enabled = mergeParts.size >= 2 && durations.all { it != null },
                modifier = Modifier.padding(start = 8.dp)
            ) { Text(stringResource(R.string.m5_merge_do)) }
        }
        if (sourceNote == "merged" && sourceSegments != null) {
            Text(
                stringResource(R.string.m5_merge_done, sourceSegments!!.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        // ---- Languages ----
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.m5_src_lang),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        // 0.10.5 (TD-030): FlowRow — in a plain Row the Türkçe
        // chip was crushed into a tall pill with its label
        // stacked letter-by-letter; chips now keep their
        // natural width and wrap, and labels can never stack.
        FlowRow(
            modifier = Modifier.padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MtLanguages.codes.keys.forEach { code ->
                OutlinedButton(
                    onClick = { srcLang = code },
                    modifier = Modifier.padding(end = 6.dp),
                    colors = if (srcLang == code) ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ) else ButtonDefaults.outlinedButtonColors()
                ) { Text(langLabel(code), maxLines = 1, softWrap = false) }
            }
        }
        Text(
            stringResource(R.string.m5_tgt_lang),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp)
        )
        // 0.10.5 (TD-030): FlowRow — same fix as the source row
        // above; chips keep their natural width and wrap, and
        // labels can never stack.
        FlowRow(
            modifier = Modifier.padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MtLanguages.codes.keys.forEach { code ->
                OutlinedButton(
                    onClick = { tgtLang = code },
                    modifier = Modifier.padding(end = 6.dp),
                    colors = if (tgtLang == code) ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ) else ButtonDefaults.outlinedButtonColors()
                ) { Text(langLabel(code), maxLines = 1, softWrap = false) }
            }
        }

        // ---- Job control + states ----
        Spacer(Modifier.height(20.dp))
        when (val j = job) {
            is TranslateJobState.Idle, is TranslateJobState.Done,
            is TranslateJobState.Failed, is TranslateJobState.Cancelled -> {
                when {
                    sourceSegments == null -> Text(stringResource(R.string.m5_no_source))
                    srcLang == tgtLang -> Text(
                        stringResource(R.string.m5_same_lang),
                        color = MaterialTheme.colorScheme.error
                    )
                    else -> Button(
                        onClick = { startJob() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.m5_start)) }
                }
            }
            is TranslateJobState.LoadingModel -> {
                // TD-019: real per-file progress — the load phase
                // is where the owner actually waits, and in 0.9.0
                // it showed him nothing but a spinner.
                val frac = if (j.filesTotal > 0) {
                    j.filesDone.toFloat() / j.filesTotal
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { frac }, modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.m5_loading_model),
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(
                    stringResource(
                        R.string.m5_loading_progress, j.filesDone, j.filesTotal
                    ) + (j.currentFile?.let { " — $it" } ?: ""),
                    modifier = Modifier.padding(top = 4.dp)
                )
                TextButton(onClick = { TranslateService.cancel(context) }) {
                    Text(stringResource(R.string.m2_cancel))
                }
            }
            is TranslateJobState.Translating -> {
                val frac = if (j.total > 0) j.done.toFloat() / j.total else 0f
                val pct = if (j.total > 0) j.done * 100 / j.total else 0
                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.m5_translating, j.done, j.total, pct),
                    modifier = Modifier.padding(top = 8.dp)
                )
                TextButton(onClick = { TranslateService.cancel(context) }) {
                    Text(stringResource(R.string.m2_cancel))
                }
            }
            is TranslateJobState.Cancelling -> {
                Row {
                    CircularProgressIndicator()
                    Text("  " + stringResource(R.string.m4_cancelling))
                }
            }
        }

        when (val j = job) {
            is TranslateJobState.Done -> {
                Spacer(Modifier.height(16.dp))
                if (TranslateService.restoredFromDraft) {
                    // TD-026: a restored result says so, as in
                    // transcription — earlier work come back,
                    // not a job that just ran.
                    Text(
                        stringResource(R.string.m5d_restored),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (j.numberFlags.isNotEmpty()) {
                    Text(
                        stringResource(
                            R.string.m5_flags, j.numberFlags.size,
                            j.numberFlags.joinToString(", ") { (it + 1).toString() }
                        ),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (j.passedSegments > 0) {
                    // TD-020: pass-throughs are stated, never
                    // left for the owner to discover by reading.
                    Text(
                        stringResource(
                            R.string.m5_passed_warning,
                            j.passedSegments, j.segments.size
                        ),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Text(
                    stringResource(R.string.m5_memory_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                // 0.10.1 (TD-026): the translation correction
                // station — source and translation side by
                // side, the offline translator inside the
                // corrector as the owner ordered. The memory
                // snapshot is read at the door.
                Button(
                    onClick = {
                        memoryForSession = context.getSharedPreferences(
                            TranslateService.MEMORY_PREFS, Context.MODE_PRIVATE
                        ).all.mapNotNull { (k, v) ->
                            (v as? String)?.let { k to it }
                        }.toMap()
                        correcting = true
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.m5c_open)) }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    label = { Text(stringResource(R.string.m4_result)) }
                )
                Spacer(Modifier.height(10.dp))
                val base = SubtitleFormat.exportBaseName(
                    j.inputName, state.currentInfo?.title
                ) + "_" + tgtLang
                Button(
                    onClick = { export(base + "_transcript.txt", editedText) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.m5_export_txt)) }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        export(base + "_subtitles.srt", SubtitleFormat.buildSrt(j.segments))
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.m5_export_srt)) }
                // 0.9.4 (TD-022): saving is manual-only — these
                // two export buttons are the ONLY save path, and
                // each completed export registers the work in
                // Projects (see saveLauncher above). The 0.5.4-era
                // auto-save note that stood here is gone with the
                // auto-save itself.
            }
            is TranslateJobState.Failed -> {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.m2_failed), color = MaterialTheme.colorScheme.error)
                Text(
                    j.message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
            is TranslateJobState.Cancelled -> {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.m2_cancelled))
            }
            else -> { }
        }
    }
}

private fun langLabel(code: String): String = when (code) {
    "ar" -> "العربية"
    "en" -> "English"
    "hi" -> "हिन्दी"
    "tr" -> "Türkçe"
    else -> code
}
