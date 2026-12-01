package com.hilalsameer.videoaistudio.media

import android.content.Context
import java.io.File

/**
 * Android side of the work drafts (0.10.1, TD-026): persists
 * the pure [WorkDrafts] models as JSON in internal storage
 * (filesDir/transcription_draft.json and
 * filesDir/translation_draft.json), mirroring
 * [ProjectsRepository]'s shape and discipline.
 *
 * THE BOUNDARY (TD-026): a draft is app-internal working
 * state, nothing more. This repository writes ONLY inside
 * filesDir — never to Downloads or MediaStore, never through
 * the export launchers, and it never calls
 * [ProjectsRepository]: no Project is registered and no file
 * the owner can see is created. Saving a work still happens
 * exclusively at his own export tap (0.7.0 / TD-022).
 *
 * Every operation is best-effort: a draft write failure must
 * never fail a job that already succeeded (the result is on
 * screen; the draft is a safety net, not the work itself),
 * and a corrupt draft file reads as no draft at all.
 */
object DraftsRepository {
    private const val TRANSCRIPTION_FILE = "transcription_draft.json"
    private const val TRANSLATION_FILE = "translation_draft.json"

    @Synchronized
    fun saveTranscription(context: Context, draft: TranscriptionDraft) {
        try {
            write(context, TRANSCRIPTION_FILE, WorkDrafts.encodeTranscription(draft))
        } catch (e: Exception) { }
    }

    @Synchronized
    fun loadTranscription(context: Context): TranscriptionDraft? {
        return try {
            val f = File(context.filesDir, TRANSCRIPTION_FILE)
            if (!f.exists()) null
            else WorkDrafts.decodeTranscription(f.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            null
        }
    }

    @Synchronized
    fun clearTranscription(context: Context) {
        try {
            File(context.filesDir, TRANSCRIPTION_FILE).delete()
        } catch (e: Exception) { }
    }

    @Synchronized
    fun saveTranslation(context: Context, draft: TranslationDraft) {
        try {
            write(context, TRANSLATION_FILE, WorkDrafts.encodeTranslation(draft))
        } catch (e: Exception) { }
    }

    @Synchronized
    fun loadTranslation(context: Context): TranslationDraft? {
        return try {
            val f = File(context.filesDir, TRANSLATION_FILE)
            if (!f.exists()) null
            else WorkDrafts.decodeTranslation(f.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            null
        }
    }

    @Synchronized
    fun clearTranslation(context: Context) {
        try {
            File(context.filesDir, TRANSLATION_FILE).delete()
        } catch (e: Exception) { }
    }

    // ---- Subtitles draft (0.11.1, TD-032) ----

    private const val SUBTITLES_FILE = "subtitles_draft.json"
    private const val SUBTITLES_IMPORT_FILE = "subtitles_import.srt"

    @Synchronized
    fun saveSubtitles(context: Context, draft: SubtitlesDraft) {
        try {
            write(context, SUBTITLES_FILE, WorkDrafts.encodeSubtitles(draft))
        } catch (e: Exception) { }
    }

    @Synchronized
    fun loadSubtitles(context: Context): SubtitlesDraft? {
        return try {
            val f = File(context.filesDir, SUBTITLES_FILE)
            if (!f.exists()) null
            else WorkDrafts.decodeSubtitles(f.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            null
        }
    }

    /** Ends the subtitles session for good: the draft and
     *  its imported-SRT copy go together. Called when the
     *  owner starts a genuinely new job (a different video
     *  chosen with work loaded) and when a burn completes
     *  AND is saved — the draft's documented lifetime. */
    @Synchronized
    fun clearSubtitles(context: Context) {
        try {
            File(context.filesDir, SUBTITLES_FILE).delete()
            File(context.filesDir, SUBTITLES_IMPORT_FILE).delete()
        } catch (e: Exception) { }
    }

    /** Copies an imported SRT's bytes into filesDir so the
     *  source survives with the draft even if the picked
     *  document later vanishes (TD-032). Best-effort, like
     *  every draft operation: the import itself never fails
     *  over its safety copy. */
    @Synchronized
    fun copyImportedSrt(context: Context, bytes: ByteArray) {
        try {
            File(context.filesDir, SUBTITLES_IMPORT_FILE).writeBytes(bytes)
        } catch (e: Exception) { }
    }

    /**
     * Every file a work draft can occupy (0.14.1, TD-041) —
     * the Settings screen measures these for its storage
     * row, so the file names stay owned here, in one place.
     */
    fun draftFiles(context: Context): List<File> = listOf(
        File(context.filesDir, TRANSCRIPTION_FILE),
        File(context.filesDir, TRANSLATION_FILE),
        File(context.filesDir, SUBTITLES_FILE),
        File(context.filesDir, SUBTITLES_IMPORT_FILE)
    )

    private fun write(context: Context, name: String, json: String) {
        val f = File(context.filesDir, name)
        val tmp = File(context.filesDir, name + ".tmp")
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.writeText(json, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
