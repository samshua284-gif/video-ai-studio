package com.hilalsameer.videoaistudio.media

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Automatic subtitle synchronisation (0.11.4, TD-035): given
 * the owner's subtitle cues and a REFERENCE — the app's own
 * hearing of the film, produced by the same VAD + Whisper
 * pipeline the Transcribe tool uses ([AsrEngine.transcribe]
 * followed by [SubtitleSegmenter.resegment]) — measure the
 * one constant time difference between the two and, when the
 * evidence is strong, shift every cue by it.
 *
 * The owner asked for the correction to live INSIDE the burn
 * press: no separate tool, no numbers for him to type. The
 * design honours the house honesty rules in both directions:
 *
 *  - It corrects TIMING ONLY. A cue's text passes through
 *    byte-identical; the recognizer's hearing never rewrites
 *    the owner's words (it mishears often enough that letting
 *    it near the text would trade his words for its guesses).
 *  - It corrects ONE constant shift. A file whose error
 *    GROWS over the film (a different cut, a different frame
 *    rate) is not stretched or bent — its per-cue shifts
 *    disagree, the consensus collapses, and the outcome is
 *    the honest failure below.
 *  - It applies NOTHING unless the cues themselves agree:
 *    at least [MIN_AGREEING] cues must match the reference
 *    strongly AND land within [AGREE_TOLERANCE_SEC] of the
 *    consensus shift, and those agreeing cues must be at
 *    least [MIN_CONFIDENCE] of all cues. A different-language
 *    file, a different edit, or a film of music and silence
 *    all end at the same place: no shift, and the burn
 *    proceeds with the original timing, reported in words.
 *
 * Pure Kotlin, no Android imports — the whole measurement is
 * host-testable exactly as it ships (harness mt114, twin
 * AutoSyncTest).
 */
object AutoSync {

    /** Token-overlap (Dice) at or above which a cue and a
     *  reference segment are taken to be the same speech. */
    const val STRONG_MATCH = 0.45

    /** How far from a cue's own start a reference segment may
     *  sit and still be its candidate match, in seconds. Wide
     *  enough for a genuinely different release offset (a
     *  longer intro), narrow enough — with the order rule and
     *  the consensus — that repeated dialogue cannot build a
     *  false agreement inside it. */
    const val SEARCH_WINDOW_SEC = 30.0

    /** A matched cue AGREES with the consensus when its own
     *  shift is within this of the median shift, in seconds.
     *  The window is sized to the engine's measured timing
     *  error (mt097: proportional placement error mean
     *  0.26 s, max 0.65 s) — a real match jitters inside it,
     *  a wrong one lands anywhere. */
    const val AGREE_TOLERANCE_SEC = 0.5

    /** The least number of agreeing cues before any shift is
     *  applied: below three anchors a "consensus" is a guess. */
    const val MIN_AGREEING = 3

    /** The least share of ALL cues that must agree before
     *  any shift is applied. */
    const val MIN_CONFIDENCE = 0.6

    /** The shortest duration a shifted cue may end with, in
     *  seconds — the clamp's floor when a negative shift
     *  pushes a cue's end to (or past) zero. */
    const val MIN_DURATION_SEC = 0.1

    /**
     * The measurement's outcome. When [applied] is false,
     * [shifted] is the input list itself and nothing about
     * the burn changes. [shiftMs] is the consensus shift that
     * was (or would have been) applied: reference start minus
     * cue start, so a POSITIVE value moves cues LATER (the
     * file was early), a negative one earlier.
     */
    data class Result(
        val applied: Boolean,
        val shiftMs: Long,
        val matchedCues: Int,
        val agreeingCues: Int,
        val totalCues: Int,
        val confidence: Double,
        val shifted: List<AsrSegment>
    )

    /**
     * Normalize a line of subtitle or recognized text into
     * match tokens: case-folded, punctuation removed, Arabic
     * written forms unified (diacritics and tatweel stripped;
     * alef variants to bare alef; alef maksura to ya; ta
     * marbuta to ha; hamza-on-waw to waw, hamza-on-ya to ya —
     * the written variants one ear cannot tell apart, so the
     * comparison never hinges on them). Digits are kept:
     * numbers are strong anchors.
     */
    fun normalize(text: String): List<String> {
        val sb = StringBuilder(text.length)
        for (raw in text) {
            val ch = when (raw) {
                'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                'ى' -> 'ي'
                'ة' -> 'ه'
                'ؤ' -> 'و'
                'ئ' -> 'ي'
                else -> raw
            }
            when {
                // Arabic vowel marks (U+064B..U+0653),
                // superscript alef (U+0670), tatweel (U+0640):
                // decoration the ear never hears — dropped.
                ch in '\u064B'..'\u0653' || ch == '\u0670' || ch == '\u0640' -> { }
                ch.isLetterOrDigit() -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        return sb.toString().lowercase()
            .split(' ')
            .filter { it.isNotEmpty() }
    }

    /**
     * Dice similarity over token MULTISETS: twice the shared
     * token count over the two lengths. Multisets, not sets,
     * so a repeated word must be repeated on both sides to
     * count twice; lengths in the denominator, so a short cue
     * inside a long merged reference segment still scores
     * (two equal sentences merged: the one cue scores 2/3).
     */
    fun similarity(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val counts = HashMap<String, Int>()
        for (t in a) counts[t] = (counts[t] ?: 0) + 1
        var shared = 0
        for (t in b) {
            val c = counts[t] ?: 0
            if (c > 0) {
                shared++
                counts[t] = c - 1
            }
        }
        return 2.0 * shared / (a.size + b.size)
    }

    /**
     * Measure the constant shift of [cues] against
     * [reference] and, when the agreement is strong enough,
     * return every cue shifted by it.
     *
     * Matching is order-respecting: cues are visited in file
     * order and a reference segment may only be matched at or
     * after the previous cue's match — a subtitle file and a
     * film's speech run in the same direction, and the rule
     * stops a repeated line late in the film from anchoring
     * an early cue (and vice versa).
     */
    fun align(cues: List<AsrSegment>, reference: List<AsrSegment>): Result {
        if (cues.isEmpty() || reference.isEmpty()) {
            return Result(false, 0L, 0, 0, cues.size, 0.0, cues)
        }
        val cueTokens = cues.map { normalize(it.text) }
        val refTokens = reference.map { normalize(it.text) }

        val shifts = ArrayList<Double>()
        var lastRef = 0
        for (i in cues.indices) {
            val ct = cueTokens[i]
            if (ct.isEmpty()) continue
            var bestJ = -1
            var bestScore = 0.0
            var bestShift = 0.0
            for (j in lastRef until reference.size) {
                val shift = reference[j].startSec - cues[i].startSec
                if (abs(shift) > SEARCH_WINDOW_SEC) {
                    // Reference starts are in time order: once
                    // they run past the window's far edge, no
                    // later segment can come back inside it.
                    if (shift > SEARCH_WINDOW_SEC) break
                    continue
                }
                val score = similarity(ct, refTokens[j])
                if (score < STRONG_MATCH) continue
                if (score > bestScore ||
                    (score == bestScore && abs(shift) < abs(bestShift))
                ) {
                    bestJ = j
                    bestScore = score
                    bestShift = shift
                }
            }
            if (bestJ >= 0) {
                shifts += bestShift
                lastRef = bestJ
            }
        }

        if (shifts.isEmpty()) {
            return Result(false, 0L, 0, 0, cues.size, 0.0, cues)
        }
        val median = median(shifts)
        val agreeing = shifts.count { abs(it - median) <= AGREE_TOLERANCE_SEC }
        val confidence = agreeing.toDouble() / cues.size
        val applied = agreeing >= MIN_AGREEING && confidence >= MIN_CONFIDENCE
        return Result(
            applied = applied,
            shiftMs = (median * 1000).roundToLong(),
            matchedCues = shifts.size,
            agreeingCues = agreeing,
            totalCues = cues.size,
            confidence = confidence,
            shifted = if (applied) applyShift(cues, median) else cues
        )
    }

    /**
     * Every cue moved by [shiftSec] (reference minus cue: a
     * positive shift moves cues later). Starts clamp at zero;
     * an end that would cross its start keeps
     * [MIN_DURATION_SEC]. Speech spans move with their cue.
     * Text is never touched.
     */
    fun applyShift(cues: List<AsrSegment>, shiftSec: Double): List<AsrSegment> =
        cues.map { cue ->
            val ns = maxOf(0.0, cue.startSec + shiftSec)
            val ne = maxOf(cue.endSec + shiftSec, ns + MIN_DURATION_SEC)
            cue.copy(
                startSec = ns,
                endSec = ne,
                spans = cue.spans.map { (a, b) ->
                    val na = maxOf(0.0, a + shiftSec)
                    maxOf(0.0, a + shiftSec) to maxOf(b + shiftSec, na)
                }
            )
        }

    /**
     * The shift as the owner reads it: a sign and one decimal
     * of a second ("+2.3", "-1.2"), Latin digits always — the
     * same shape in both interface languages.
     */
    fun formatShift(shiftMs: Long): String =
        String.format(java.util.Locale.US, "%+.1f", shiftMs / 1000.0)

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }
}
