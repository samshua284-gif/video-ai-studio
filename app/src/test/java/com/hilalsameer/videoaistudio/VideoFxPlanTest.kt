package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.SrPlan
import com.hilalsameer.videoaistudio.media.Upscale4kPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host tests for the Milestone-7 plans (0.14.0, TD-040): the
 * 4K fit geometry and the AI-enhance frame plan, including
 * the tile-partition invariant the frame enhancer relies on
 * (kept ranges tile the output axis exactly — a gap would
 * leave black bands, an overlap would double-write seams).
 */
class VideoFxPlanTest {

    // ---------- Upscale4kPlan ----------

    @Test
    fun hdScalesToFullBox() {
        assertEquals(3840 to 2160, Upscale4kPlan.targetFor(1920, 1080))
        assertEquals(3840 to 2160, Upscale4kPlan.targetFor(1280, 720))
        assertEquals(3840 to 2160, Upscale4kPlan.targetFor(640, 360))
    }

    @Test
    fun portraitFitsByHeight() {
        val t = Upscale4kPlan.targetFor(720, 1280)!!
        assertEquals(2160, t.second)
        assertTrue(t.first in 1214..1218)
        assertTrue(t.first % 2 == 0)
    }

    @Test
    fun alreadyFittingIsNull() {
        assertNull(Upscale4kPlan.targetFor(3840, 2160))
        assertNull(Upscale4kPlan.targetFor(4000, 2000))
        assertNull(Upscale4kPlan.targetFor(3840, 1000))
        assertNull(Upscale4kPlan.targetFor(0, 720))
        assertNull(Upscale4kPlan.targetFor(1280, -5))
    }

    @Test
    fun targetsAreEvenAndInsideBox() {
        for ((w, h) in listOf(1000 to 563, 854 to 480, 333 to 999, 1919 to 1079)) {
            val t = Upscale4kPlan.targetFor(w, h)!!
            assertTrue("$w x $h -> $t", t.first % 2 == 0 && t.second % 2 == 0)
            assertTrue(t.first <= 3840 && t.second <= 2160)
            assertTrue(t.first > w && t.second > h)
        }
    }

    // ---------- SrPlan tiles ----------

    @Test
    fun tileStartsCoverTheAxis() {
        assertEquals(listOf(0), SrPlan.tileStarts(100))
        assertEquals(listOf(0), SrPlan.tileStarts(128))
        assertEquals(listOf(0, 120, 192), SrPlan.tileStarts(320))
        assertEquals(listOf(0, 52), SrPlan.tileStarts(180))
        assertEquals(listOf(0, 120, 240, 360, 480, 512), SrPlan.tileStarts(640))
    }

    @Test
    fun keepRangesPartitionTheOutputAxis() {
        for (length in listOf(64, 100, 128, 129, 180, 249, 320, 360, 640, 854)) {
            val starts = SrPlan.tileStarts(length)
            var cursor = 0
            for (i in starts.indices) {
                val r = SrPlan.keepRange(i, starts, length)
                assertEquals("length $length tile $i starts at cursor", cursor, r.first)
                assertTrue("length $length tile $i non-empty", r.last >= r.first)
                cursor = r.last + 1
            }
            assertEquals("length $length fully covered", length * SrPlan.SCALE, cursor)
        }
    }

    // ---------- SrPlan budget & plan ----------

    @Test
    fun maxFramesFollowTheBudget() {
        assertEquals(108, SrPlan.maxFramesFor(640, 360))
        assertEquals(434, SrPlan.maxFramesFor(320, 180))
        assertEquals(900, SrPlan.maxFramesFor(100, 100))
        assertEquals(0, SrPlan.maxFramesFor(0, 100))
    }

    @Test
    fun planAcceptsAShortClip() {
        val r = SrPlan.plan(640, 360, 4000, 24f)
        val ok = r as SrPlan.Result.Ok
        assertEquals(96, ok.plan.frames)
        assertEquals(2560, ok.plan.outWidth)
        assertEquals(1440, ok.plan.outHeight)
        assertEquals(18, ok.plan.tilesPerFrame)
    }

    @Test
    fun planEstimateUsesThePhoneRate() {
        val r = SrPlan.plan(320, 180, 3000, 24f) as SrPlan.Result.Ok
        assertEquals(72, r.plan.frames)
        // 72 frames x 0.0576 MP x 20 s per MP-frame = 82.9 s.
        assertTrue(r.plan.estSeconds in 82.0..84.0)
    }

    @Test
    fun planRefusesTooBig() {
        val r = SrPlan.plan(1280, 720, 3000, 24f)
        assertEquals(SrPlan.Refusal.TOO_BIG, (r as SrPlan.Result.Refused).reason)
        // Exactly at the pixel ceiling is allowed.
        assertTrue(SrPlan.plan(854, 480, 1000, 24f) is SrPlan.Result.Ok)
    }

    @Test
    fun planRefusesTooLong() {
        val r = SrPlan.plan(320, 180, 121_000, 30f)
        assertEquals(SrPlan.Refusal.TOO_LONG, (r as SrPlan.Result.Refused).reason)
    }

    @Test
    fun planRefusesOverBudget() {
        val r = SrPlan.plan(640, 360, 5000, 30f) as SrPlan.Result.Refused
        assertEquals(SrPlan.Refusal.OVER_BUDGET, r.reason)
        assertEquals(150, r.frames)
        assertEquals(108, r.maxFrames)
    }

    @Test
    fun planFallsBackTo30Fps() {
        val r = SrPlan.plan(320, 180, 2000, null) as SrPlan.Result.Ok
        assertEquals(60, r.plan.frames)
    }
}
