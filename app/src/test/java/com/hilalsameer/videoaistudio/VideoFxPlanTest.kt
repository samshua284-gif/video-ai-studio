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
        // TD-041 budget: 100 MP-frames (was 25 in TD-040).
        assertEquals(434, SrPlan.maxFramesFor(640, 360))
        assertEquals(434, SrPlan.maxFramesFor(360, 640))
        assertEquals(243, SrPlan.maxFramesFor(854, 480))
        assertEquals(900, SrPlan.maxFramesFor(320, 180))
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
        // Two-term TD-041 model: 72 x (0.621 + 0.0576 x 9.140)
        // = 82.6 s — the small-frame estimate the TD-040
        // measurement supports, kept by the fitted model.
        assertTrue(r.plan.estSeconds in 82.0..83.5)
    }

    @Test
    fun planAdmitsTheOwnersClip() {
        // The 0.14.0 field refusal (TD-041): 360x640, 8 s,
        // 263 frames = 60.6 MP-frames — refused by the old
        // 25 MP-frame budget at a 108-frame cap. Admitted
        // now, with the estimate the new model gives it:
        // 263 x (0.621 + 0.2304 x 9.140) = 717 s.
        val r = SrPlan.plan(360, 640, 8000, 32.875f)
        val ok = r as SrPlan.Result.Ok
        assertEquals(263, ok.plan.frames)
        assertEquals(1440, ok.plan.outWidth)
        assertEquals(2560, ok.plan.outHeight)
        assertEquals(18, ok.plan.tilesPerFrame)
        assertTrue(ok.plan.estSeconds in 710.0..725.0)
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
        // The clearly-beyond case: the largest admitted
        // frame for the longest admitted duration at
        // 30 fps — 3,600 frames against a 243-frame budget.
        val r = SrPlan.plan(854, 480, 120_000, 30f) as SrPlan.Result.Refused
        assertEquals(SrPlan.Refusal.OVER_BUDGET, r.reason)
        assertEquals(3600, r.frames)
        assertEquals(243, r.maxFrames)
    }

    @Test
    fun planFallsBackTo30Fps() {
        val r = SrPlan.plan(320, 180, 2000, null) as SrPlan.Result.Ok
        assertEquals(60, r.plan.frames)
    }

    // ---------- SrPlan effective (stamp) rate, TD-042 ----------

    @Test
    fun effectiveFpsUsesTheTrueAverageForVfr() {
        // The owner's clip: 263 frames over 8.0 s, declared
        // 44 fps. Stamping at the derivation (32.875) keeps
        // 8.0 s; stamping at the declaration gave 5.98 s.
        assertEquals(32.875, SrPlan.effectiveFps(263, 8000, 44f), 0.0001)
    }

    @Test
    fun effectiveFpsHandsTheDeclaredRateBackForCfr() {
        assertEquals(30.0, SrPlan.effectiveFps(90, 3000, 30f), 0.0001)
        assertEquals(24.0, SrPlan.effectiveFps(96, 4000, 24f), 0.0001)
    }

    @Test
    fun effectiveFpsSingleFrameKeepsItsDuration() {
        // One frame shown for the whole clip: the honest
        // stamp is 1 / 8 s, not the declared capture rate.
        assertEquals(0.125, SrPlan.effectiveFps(1, 8000, 44f), 0.0001)
    }

    @Test
    fun effectiveFpsFallsBackWhenTheTruthIsMissing() {
        // Unknown duration -> declared rate.
        assertEquals(44.0, SrPlan.effectiveFps(263, 0, 44f), 0.0001)
        // No frames counted -> declared rate.
        assertEquals(24.0, SrPlan.effectiveFps(0, 8000, 24f), 0.0001)
        // Nothing known at all -> the plan's 30 fps fallback.
        assertEquals(30.0, SrPlan.effectiveFps(0, 0, null), 0.0001)
        assertEquals(30.0, SrPlan.effectiveFps(10, 0, null), 0.0001)
        assertEquals(30.0, SrPlan.effectiveFps(0, 8000, 0f), 0.0001)
    }

    @Test
    fun effectiveFpsRejectsAnUnbelievableDerivation() {
        // 263 frames in a reported 10 ms would mean
        // 26,300 fps: the duration is a metadata glitch, so
        // the declared rate is the safer stamp.
        assertEquals(44.0, SrPlan.effectiveFps(263, 10, 44f), 0.0001)
    }
}
