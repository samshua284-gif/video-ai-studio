package com.hilalsameer.videoaistudio.media

/**
 * Seek-bar arithmetic (0.11.1, TD-032): the fraction ↔
 * milliseconds conversions every preview seek bar in the
 * app shares, extracted pure so the clamping is host-tested
 * exactly as it ships (mt111). A preview's position label
 * and its slider thumb must never disagree, and a drag must
 * never be able to aim outside the media: both directions
 * clamp, an unknown or empty duration reads as zero, and
 * the seek target never exceeds what an Int-based player
 * API (VideoView/MediaPlayer seekTo) can accept.
 */
object SeekMath {

    /** Playback position as a 0f..1f fraction of the
     *  duration; 0f when the duration is unknown or empty,
     *  and clamped when a player reports past the end. */
    fun fraction(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L || positionMs <= 0L) return 0f
        if (positionMs >= durationMs) return 1f
        return (positionMs.toDouble() / durationMs.toDouble()).toFloat()
    }

    /** The millisecond target of a slider fraction: the
     *  fraction clamps to 0f..1f, an unknown duration seeks
     *  nowhere (0), and the result fits an Int. */
    fun targetMs(fraction: Float, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        val f = fraction.coerceIn(0f, 1f)
        val ms = (f.toDouble() * durationMs.toDouble()).toLong()
        return ms.coerceIn(0L, minOf(durationMs, Int.MAX_VALUE.toLong())).toInt()
    }
}
