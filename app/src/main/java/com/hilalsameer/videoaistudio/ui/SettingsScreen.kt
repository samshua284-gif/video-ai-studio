package com.hilalsameer.videoaistudio.ui

import android.content.Context
import android.os.Build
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.hilalsameer.videoaistudio.KEY_ASR_LANG
import com.hilalsameer.videoaistudio.R
import com.hilalsameer.videoaistudio.STUDIO_PREFS
import com.hilalsameer.videoaistudio.data.formatSize
import com.hilalsameer.videoaistudio.media.DraftsRepository
import com.hilalsameer.videoaistudio.media.StorageStats
import com.hilalsameer.videoaistudio.media.exportsDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The real Settings screen (0.14.1, TD-041) — it replaces
 * the milestone stub («تُبنى هذه الأداة في المرحلة ٩») the
 * dashboard's Settings entry used to land on. Every row
 * wires to something real, and nothing else is shown:
 *
 *  - About: the version the package manager reports for
 *    this very install.
 *  - Speech language: the same STUDIO_PREFS / KEY_ASR_LANG
 *    value the transcription tool opens with and the
 *    subtitles auto-sync reads (SubtitleService) — writing
 *    it here changes what those tools read, because it is
 *    literally the same stored value, not a copy.
 *  - Storage: measured sizes of the stores the app owns —
 *    the exports directory, the model files decoded onto
 *    the device, and the work drafts — plus a working
 *    clear-exports action (confirmed first). Copies the
 *    owner saved to the Studio gallery or Downloads live
 *    outside the exports directory and are never touched.
 *
 * Deliberately absent (TD-041): the correction memories
 * (working data the correction stations manage in place),
 * the current-video session value, the Projects and queue
 * stores (managed on their own screens), and the cache
 * (transient, OS-managed). No decorative toggles.
 */

/** The picker's values — the same set TranscribeTool offers
 *  (ASR_LANGS there), with the same labels. */
private val SETTINGS_SPEECH_LANGS = listOf(
    "" to "تلقائي",
    "ar" to "العربية",
    "en" to "English",
    "hi" to "हिन्दी",
    "tr" to "Türkçe"
)

private data class SettingsSizes(val exports: Long, val models: Long, val drafts: Long)

private fun measureSettingsSizes(context: Context): SettingsSizes {
    val models = StorageStats.totalBytes(
        listOf(
            File(context.filesDir, "asr"),
            File(context.filesDir, "quicksrnet_small_x4.onnx"),
            File(context.filesDir, "gtcrn.onnx"),
            File(context.filesDir, "std.rnnn"),
            File(context.filesDir, "fonts")
        )
    )
    return SettingsSizes(
        exports = StorageStats.sizeBytes(exportsDir(context)),
        models = models,
        drafts = StorageStats.totalBytes(DraftsRepository.draftFiles(context))
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember {
        context.getSharedPreferences(STUDIO_PREFS, Context.MODE_PRIVATE)
    }
    var lang by remember {
        mutableStateOf(
            (prefs.getString(KEY_ASR_LANG, "") ?: "").takeIf { saved ->
                SETTINGS_SPEECH_LANGS.any { it.first == saved }
            } ?: ""
        )
    }
    var sizes by remember { mutableStateOf<SettingsSizes?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var cleared by remember { mutableStateOf(false) }

    fun refreshSizes() {
        scope.launch {
            sizes = withContext(Dispatchers.IO) { measureSettingsSizes(context) }
        }
    }
    LaunchedEffect(Unit) { refreshSizes() }

    val versionLabel = remember {
        try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            (info.versionName ?: "?") + " (" + code + ")"
        } catch (e: Exception) {
            "?"
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState())
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        Text(
            text = stringResource(R.string.tool_settings),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.settings_version, versionLabel),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.settings_speech_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        FlowRow(
            modifier = Modifier.padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SETTINGS_SPEECH_LANGS.forEach { (code, label) ->
                val selected = lang == code
                OutlinedButton(
                    onClick = {
                        lang = code
                        prefs.edit().putString(KEY_ASR_LANG, code).apply()
                    },
                    modifier = Modifier.padding(end = 6.dp),
                    colors = if (selected) ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ) else ButtonDefaults.outlinedButtonColors()
                ) { Text(label, maxLines = 1, softWrap = false) }
            }
        }
        Text(
            text = stringResource(R.string.settings_speech_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp)
        )

        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.settings_storage_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                val s = sizes
                SettingsSizeRow(
                    stringResource(R.string.settings_exports),
                    if (s != null) formatSize(s.exports) else "…"
                )
                SettingsSizeRow(
                    stringResource(R.string.settings_models),
                    if (s != null) formatSize(s.models) else "…"
                )
                SettingsSizeRow(
                    stringResource(R.string.settings_drafts),
                    if (s != null) formatSize(s.drafts) else "…"
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { confirmClear = true },
            enabled = sizes != null && (sizes?.exports ?: 0L) > 0L,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_clear_exports))
        }
        if (cleared) {
            Text(
                stringResource(R.string.settings_cleared),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.settings_clear_title)) },
            text = { Text(stringResource(R.string.settings_clear_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            StorageStats.clearDirectoryContents(exportsDir(context))
                        }
                        cleared = true
                        refreshSizes()
                    }
                }) { Text(stringResource(R.string.proj_delete_file)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.m2_cancel))
                }
            }
        )
    }
}

@Composable
private fun SettingsSizeRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
