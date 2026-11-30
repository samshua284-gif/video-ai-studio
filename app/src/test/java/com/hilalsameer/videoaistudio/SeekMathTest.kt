package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.SeekMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TD-032 twin of the mt111 host harness: the preview seek
 * bar arithmetic. A drag must never aim outside the media,
 * the label fraction and the seek target must agree, and
 * an unknown duration must read as zero rather than
 * dividing by it.
 */
class SeekMathTest {

    @Test
    fun fractionClampsAndScales() {
        assertEquals(0f, SeekMath.fraction(0L, 481_000L), 0.0001f)
        assertEquals(0.5f, SeekMath.fraction(240_500L, 481_000L), 0.0001f)
        assertEquals(1f, SeekMath.fraction(481_000L, 481_000L), 0.0001f)
        assertEquals(1f, SeekMath.fraction(500_000L, 481_000L), 0.0001f)
        assertEquals(0f, SeekMath.fraction(-5L, 481_000L), 0.0001f)
    }

    @Test
    fun fractionOfUnknownDurationIsZero() {
        assertEquals(0f, SeekMath.fraction(1_000L, 0L), 0.0001f)
        assertEquals(0f, SeekMath.fraction(1_000L, -1L), 0.0001f)
    }

    @Test
    fun targetClampsAndScales() {
        assertEquals(0, SeekMath.targetMs(0f, 481_000L))
        assertEquals(240_500, SeekMath.targetMs(0.5f, 481_000L))
        assertEquals(481_000, SeekMath.targetMs(1f, 481_000L))
        assertEquals(481_000, SeekMath.targetMs(1.4f, 481_000L))
        assertEquals(0, SeekMath.targetMs(-0.2f, 481_000L))
        assertEquals(0, SeekMath.targetMs(0.5f, 0L))
    }

    @Test
    fun fractionAndTargetRoundTrip() {
        val duration = 481_000L
        for (pos in listOf(0L, 17_000L, 123_456L, 480_999L, 481_000L)) {
            val back = SeekMath.targetMs(SeekMath.fraction(pos, duration), duration)
            assertTrue(
                "round trip $pos -> $back",
                kotlin.math.abs(pos - back.toLong()) <= 1L
            )
        }
    }
}
