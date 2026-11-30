package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.AsrSegment
import com.hilalsameer.videoaistudio.media.SubtitlesDraft
import com.hilalsameer.videoaistudio.media.WorkDrafts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * TD-032 twin of the mt111 host harness: the Subtitles
 * work-draft round trip. A restored session must be the
 * session he left — cue texts byte-exact (edits included),
 * timings bit-identical, style and source descriptor
 * intact — and a broken or foreign draft file must read
 * as no draft at all.
 */
class SubtitlesDraftTest {

    private val segs = listOf(
        AsrSegment(0.0, 2.5, "TRAPPED BETWEEN WORDS", listOf(0.2 to 2.3)),
        AsrSegment(2.5, 5.125, "سطر معدّل بيده: \"أهلاً\" 🎬", emptyList()),
        AsrSegment(5.125, 8.300000000000001, "troisième ligne\nsur deux", listOf(5.4 to 8.0))
    )

    private fun draft() = SubtitlesDraft(
        segments = segs,
        videoUri = "content://media/external/video/media/219629",
        videoName = "219629.mp4",
        videoDurationMs = 481_000L,
        sourceKind = "imported",
        sourceName = "TRAPPED BETWEEN WORDS - SHORT FILM_subtitles.srt",
        sourceLocator = null,
        sizeStep = 2,
        colour = "WHITE",
        lowerThird = false,
        box = false,
        savedAt = 1796014800000L
    )

    @Test
    fun subtitlesDraftRoundTripsExactly() {
        val d = draft()
        val back = WorkDrafts.decodeSubtitles(WorkDrafts.encodeSubtitles(d))
        assertEquals(d, back)
        assertEquals(
            WorkDrafts.timingFingerprint(segs),
            WorkDrafts.timingFingerprint(back!!.segments)
        )
    }

    @Test
    fun projectSourceKeepsItsLocator() {
        val d = draft().copy(
            sourceKind = "project",
            sourceLocator = "content://media/external/file/77",
            colour = "GOLD",
            lowerThird = true,
            box = true,
            sizeStep = 0
        )
        val back = WorkDrafts.decodeSubtitles(WorkDrafts.encodeSubtitles(d))
        assertEquals(d, back)
    }

    @Test
    fun foreignOrBrokenDraftReadsAsNoDraft() {
        assertNull(WorkDrafts.decodeSubtitles(""))
        assertNull(WorkDrafts.decodeSubtitles("not json"))
        assertNull(WorkDrafts.decodeSubtitles("{\"tool\":\"transcription\"}"))
        assertNull(
            WorkDrafts.decodeSubtitles(
                WorkDrafts.encodeSubtitles(draft()).dropLast(12)
            )
        )
    }
}
