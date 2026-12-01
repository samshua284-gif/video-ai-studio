package com.hilalsameer.videoaistudio.media

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure planning math for the two Milestone-7 video tools
 * (0.14.0, TD-040): the 4K fit geometry and the AI-enhance
 * frame plan. No Android dependencies, so the whole plan is
 * host-testable exactly as it ships (the house discipline).
 *
 * Both plans exist so the tools can tell the truth BEFORE
 * starting: the 4K tool says the exact output size (or that
 * the source already fits the 4K box and there is nothing
 * honest to do), and the AI tool shows the frame count, the
 * output size and a time estimate, and refuses — up front,
 * with the reason — beyond the ceiling measured in TD-040
 * and re-derived in TD-041 (0.14.1).
 */

/** 4K upscale fit: scale to fit INSIDE the 3840x2160 box. */
object Upscale4kPlan {

    const val BOX_W = 3840
    const val BOX_H = 2160

    /**
     * The even-dimension target the source scales to, or null
     * when the source already fits inside the box (scale
     * factor <= 1): an "upscale" there would change nothing,
     * and the tool says so instead of faking work. Aspect is
     * preserved by construction — one scale factor for both
     * axes, taken from the limiting dimension, never a crop.
     * Targets are rounded to even numbers because libx264
     * with yuv420p requires them.
     */
    fun targetFor(width: Int, height: Int): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        val scale = min(BOX_W.toDouble() / width, BOX_H.toDouble() / height)
        if (scale <= 1.0) return null
        val tw = evenRound(width * scale).coerceAtMost(BOX_W - BOX_W % 2)
        val th = evenRound(height * scale).coerceAtMost(BOX_H - BOX_H % 2)
        return tw to th
    }

    /** Nearest even number, at least 2. */
    private fun evenRound(v: Double): Int {
        val e = (v / 2.0).roundToInt() * 2
        return if (e < 2) 2 else e
    }
}

/**
 * AI-enhance frame plan for QuickSRNetSmall (TD-040): a
 * fixed-shape x4 super-resolution network (128x128 RGB in,
 * 512x512 out) applied to every frame in overlapping tiles.
 */
object SrPlan {

    const val TILE = 128
    const val STRIDE = 120

    /** LR pixels dropped at each internal seam (x4 = 16 out px). */
    const val DROP = 4
    const val SCALE = 4

    /** Frames enhanced per reassembly segment (bounds disk use). */
    const val CHUNK_FRAMES = 24

    /** Input ceiling: at most 854x480 per frame... */
    const val MAX_INPUT_PIXELS = 854 * 480

    /** ...at most 120 seconds of video... */
    const val MAX_DURATION_SEC = 120.0

    /**
     * ...and at most 100 input megapixel-frames in total.
     * TD-040 shipped 25, which the owner's first real clip
     * (360x640, 8 s, 263 frames = 60.6 MP-frames) hit at a
     * 108-frame cap — the refusal mechanics were right, the
     * budget was not. TD-041 re-measured the full pipeline
     * at exactly 360x640 (1.136 s/frame, 4.93 s per
     * MP-frame on the host) and re-derived the budget from
     * the estimate model below: at 100 MP-frames the worst
     * admitted job estimates at ~25 minutes on the phone
     * planning rate — tens of minutes, not hours — while
     * the owner's case is admitted with headroom.
     */
    const val BUDGET_MP_FRAMES = 100.0

    /** Absolute frame cap, whatever the size. */
    const val MAX_FRAMES = 900

    /**
     * Planning rates for the upfront estimate: a two-term
     * model fitted to the two full-pipeline host
     * measurements — TD-040 at 320x180 (0.478 s/frame) and
     * TD-041 at 360x640 (1.136 s/frame) give a fixed
     * 0.259 s/frame plus 3.81 s per input megapixel-frame
     * on the host; a mid-range phone is planned at ~2.4x
     * that (TD-040's factor). The numbers are an estimate
     * and the UI labels them as one.
     */
    const val PHONE_FIXED_MS_PER_FRAME = 621.0
    const val PHONE_MS_PER_MP_FRAME = 9_140.0

    /** Tile start positions along one axis of [length] pixels. */
    fun tileStarts(length: Int): List<Int> {
        if (length <= TILE) return listOf(0)
        val starts = ArrayList<Int>()
        var s = 0
        while (s + TILE < length) {
            starts.add(s)
            s += STRIDE
        }
        if (starts.last() != length - TILE) starts.add(length - TILE)
        return starts
    }

    /**
     * The OUTPUT-pixel range tile [index] of [starts] owns along
     * one axis of [length] LR pixels: an internal seam hands its
     * DROP-wide border to the NEXT tile, whose kept range begins
     * DROP*SCALE past its own start — so the kept ranges of all
     * tiles partition the output axis exactly: no gaps, no
     * overlaps, no double-written pixels, even when the final
     * start sits closer than STRIDE to its predecessor (the
     * axis length is not a stride multiple). The range within
     * the tile's own output is this range shifted by
     * -starts[index]*SCALE.
     */
    fun keepRange(index: Int, starts: List<Int>, length: Int): IntRange {
        val from = starts[index] * SCALE + if (index > 0) DROP * SCALE else 0
        val toExclusive = if (index < starts.size - 1) {
            starts[index + 1] * SCALE + DROP * SCALE
        } else {
            length * SCALE
        }
        return from until toExclusive
    }

    /** Why a plan was refused; the UI maps each to its line. */
    enum class Refusal { TOO_BIG, TOO_LONG, OVER_BUDGET }

    sealed interface Result {
        data class Ok(val plan: Plan) : Result
        data class Refused(val reason: Refusal, val frames: Int, val maxFrames: Int) : Result
    }

    data class Plan(
        val frames: Int,
        val outWidth: Int,
        val outHeight: Int,
        val estSeconds: Double,
        val tilesPerFrame: Int
    )

    /**
     * The highest rate a derived stamp may take; a
     * derivation above it means the reported duration is
     * not believable (a metadata glitch), so the declared
     * rate is the safer stamp.
     */
    const val MAX_EFFECTIVE_FPS = 240.0

    /**
     * The rate the reassembled frames must be stamped at so
     * the output keeps the source's TRUE duration (0.14.2,
     * TD-042): the extracted frame count — the ground truth
     * the service counted on disk — over the source
     * duration. The 0.14.0/0.14.1 pipeline stamped the
     * container's DECLARED rate instead (VideoInfo.fps: the
     * capture / track-header rate), so a variable-frame-rate
     * phone recording whose declared rate ran ahead of its
     * true average came out squeezed: the owner's clip held
     * 263 frames over 8.0 s (true average 32.875 fps) but
     * was stamped at the declared ~44 fps, giving
     * 263 / 44 = 5.98 s — the reported "two seconds cut",
     * with the mux's -shortest then truncating the audio
     * to match. For a constant-rate source the derivation
     * hands the declared rate straight back (90 frames /
     * 3.0 s = 30), so CFR behaviour is unchanged. When the
     * truth is unavailable (no frames counted, unknown
     * duration, or an unbelievable derivation), the
     * declared rate stamps, itself falling back to 30 —
     * the same fallback the plan uses. Note the frames are
     * still stamped EVENLY at this one rate: a VFR source's
     * total duration and audio sync are preserved, its
     * internal timing pattern is averaged, as TD-040
     * recorded.
     */
    fun effectiveFps(frameCount: Int, durationMs: Long, declaredFps: Float?): Double {
        if (frameCount > 0 && durationMs > 0) {
            val derived = frameCount * 1000.0 / durationMs
            if (derived > 0.0 && derived <= MAX_EFFECTIVE_FPS) return derived
        }
        val declared = (declaredFps ?: 0f).takeIf { it > 0f }?.toDouble()
        return declared ?: 30.0
    }

    /** The frame budget for one input size, in frames. */
    fun maxFramesFor(width: Int, height: Int): Int {
        val px = width.toLong() * height.toLong()
        if (px <= 0) return 0
        val byBudget = floor(BUDGET_MP_FRAMES * 1_000_000.0 / px).toInt()
        return min(byBudget, MAX_FRAMES)
    }

    /**
     * Plan one job from the inspected source. [fps] falls back
     * to 30 when the container does not declare one (the same
     * planning assumption the screen states).
     */
    fun plan(width: Int, height: Int, durationMs: Long, fps: Float?): Result {
        val px = width.toLong() * height.toLong()
        val maxF = maxFramesFor(width, height)
        val rate = (fps ?: 30f).takeIf { it > 0f } ?: 30f
        val frames = (durationMs / 1000.0 * rate).roundToInt().coerceAtLeast(0)
        if (px > MAX_INPUT_PIXELS) {
            return Result.Refused(Refusal.TOO_BIG, frames, maxF)
        }
        if (durationMs / 1000.0 > MAX_DURATION_SEC) {
            return Result.Refused(Refusal.TOO_LONG, frames, maxF)
        }
        if (frames > maxF) {
            return Result.Refused(Refusal.OVER_BUDGET, frames, maxF)
        }
        val tiles = tileStarts(width).size * tileStarts(height).size
        val est = frames * (PHONE_FIXED_MS_PER_FRAME +
            (px / 1_000_000.0) * PHONE_MS_PER_MP_FRAME) / 1000.0
        return Result.Ok(
            Plan(
                frames = frames,
                outWidth = width * SCALE,
                outHeight = height * SCALE,
                estSeconds = est,
                tilesPerFrame = tiles
            )
        )
    }
}
