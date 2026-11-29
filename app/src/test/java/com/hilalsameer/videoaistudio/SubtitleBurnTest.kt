package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.AsrSegment
import com.hilalsameer.videoaistudio.media.BurnColour
import com.hilalsameer.videoaistudio.media.BurnStyle
import com.hilalsameer.videoaistudio.media.MediaCommands
import com.hilalsameer.videoaistudio.media.SrtParser
import com.hilalsameer.videoaistudio.media.SubtitleFormat
import com.hilalsameer.videoaistudio.media.cueAt
import com.hilalsameer.videoaistudio.media.escapeFilterPath
import com.hilalsameer.videoaistudio.media.subtitlesFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TD-031: the burn style mapping, the filtergraph escaping,
 * the burn command's argument order, the preview's cue
 * lookup, and the Arabic SRT round-trip the burn snapshot
 * depends on (buildSrt out, SrtParser back).
 */
class SubtitleBurnTest {

    @Test
    fun forceStyle_mediumWhiteBottomNoBox_isTheProvenSandboxString() {
        // This exact string rendered the white/bottom frames of
        // the sandbox proof (vas-host-test/mt110/PROOF.md).
        assertEquals(
            "FontName=Noto Naskh Arabic,FontSize=19,PrimaryColour=&HFFFFFF," +
                "BorderStyle=1,Outline=1.5,Shadow=1,Alignment=2,MarginV=25",
            BurnStyle().forceStyle()
        )
    }

    @Test
    fun forceStyle_largeGoldLowerThirdBox_isTheProvenSandboxString() {
        assertEquals(
            "FontName=Noto Naskh Arabic,FontSize=24,PrimaryColour=&H2FC5FF," +
                "BorderStyle=3,BackColour=&H80000000,Alignment=2,MarginV=80",
            BurnStyle(sizeStep = 2, colour = BurnColour.GOLD, lowerThird = true, box = true)
                .forceStyle()
        )
    }

    @Test
    fun forceStyle_smallYellow() {
        val s = BurnStyle(sizeStep = 0, colour = BurnColour.YELLOW).forceStyle()
        assertTrue(s.contains("FontSize=15"))
        assertTrue(s.contains("PrimaryColour=&H00FFFF"))
        assertTrue(s.contains("MarginV=25"))
    }

    @Test
    fun escapeFilterPath_escapesColonQuoteBackslash() {
        assertEquals("a\\:b", escapeFilterPath("a:b"))
        assertEquals("a\\'b", escapeFilterPath("a'b"))
        assertEquals("a\\\\b", escapeFilterPath("a\\b"))
        assertEquals("/data/cache/burn_subs.srt", escapeFilterPath("/data/cache/burn_subs.srt"))
    }

    @Test
    fun subtitlesFilter_quotesAllThreeValues() {
        val f = subtitlesFilter("/c/burn_subs.srt", "/f/fonts", BurnStyle())
        assertTrue(f.startsWith("subtitles='/c/burn_subs.srt'"))
        assertTrue(f.contains(":fontsdir='/f/fonts'"))
        assertTrue(f.contains(":force_style='FontName=Noto Naskh Arabic"))
    }

    @Test
    fun burnCommand_shapeAndOrder() {
        val args = MediaCommands.burnSubtitles(
            "/in.mp4", "/out.mp4", "/c/s.srt", "/f/fonts", BurnStyle()
        )
        assertEquals("-i", args[1])
        assertEquals("/in.mp4", args[2])
        // The filter must come AFTER the input (the compress
        // fix of 2026-11-25: an option inserted before the
        // input path becomes the input).
        val vfIdx = args.indexOf("-vf")
        assertTrue(vfIdx > 2)
        assertTrue(args[vfIdx + 1].startsWith("subtitles='"))
        assertEquals("libx264", args[args.indexOf("-codec:v") + 1])
        assertEquals("aac", args[args.indexOf("-codec:a") + 1])
        assertEquals("/out.mp4", args.last())
    }

    @Test
    fun cueAt_boundaries() {
        val segs = listOf(
            AsrSegment(1.0, 4.5, "one"),
            AsrSegment(5.0, 8.5, "two")
        )
        assertNull(cueAt(segs, 0.5))
        assertEquals("one", cueAt(segs, 1.0)?.text)
        assertEquals("one", cueAt(segs, 4.499)?.text)
        assertNull(cueAt(segs, 4.5))
        assertEquals("two", cueAt(segs, 5.0)?.text)
        assertNull(cueAt(segs, 8.5))
        assertNull(cueAt(emptyList(), 3.0))
    }

    @Test
    fun arabicSrt_roundTripsThroughBuildAndParse() {
        val segs = listOf(
            AsrSegment(1.0, 4.5, "مرحبا بكم في استوديو الفيديو"),
            AsrSegment(5.0, 8.5, "هذه الترجمات تُحرق في الصورة مباشرة"),
            AsrSegment(9.0, 11.8, "الأرقام 123 تظهر والاتجاه صحيح")
        )
        val back = SrtParser.parse(SubtitleFormat.buildSrt(segs))
        assertEquals(segs.size, back.size)
        segs.forEachIndexed { i, seg ->
            assertEquals(seg.text, back[i].text)
            assertEquals(seg.startSec, back[i].startSec, 0.001)
            assertEquals(seg.endSec, back[i].endSec, 0.001)
        }
    }
}
