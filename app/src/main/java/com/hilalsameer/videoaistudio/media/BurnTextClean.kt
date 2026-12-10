package com.hilalsameer.videoaistudio.media

/**
 * Burn-text cleaning (0.14.4, TD-044): plain writing only, at
 * the owner's order — «فقط كتابة بدون أي شيء ولكن الكتابة
 * تتزامن مع الكلمات». The bundled burn font is Noto Naskh
 * Arabic: it has no quotation mark, no parentheses, no hyphen
 * and no Latin/Cyrillic/CJK letters, so every such character
 * in a cue burns as a tofu box. Measured on the owner's real
 * 447-line DAANAV Arabic translation: 415 missing glyphs —
 * `"` x179, `(` x80, `)` x73, `-` x10, and whole hallucinated
 * lines in foreign scripts («Mind your own», «[BLANK_AUDIO»,
 * Russian, Japanese, Chinese). After cleaning: 0 missing
 * glyphs, 108 cues stripped of decoration, 13 cues dropped —
 * every dropped cue a foreign hallucination or bare
 * punctuation, no Arabic word lost.
 *
 * Rules: decoration (quotes, brackets, dashes, ellipsis and
 * kin) is stripped in every language. When the majority of
 * cues carry Arabic letters the file is an Arabic burn, and
 * then only what the font can draw survives — Arabic blocks,
 * digits, sentence punctuation — and a cue left with no
 * Arabic letter is dropped rather than shown as boxes. A
 * non-Arabic file keeps its letters (Latin burn boxes are a
 * pre-existing font limit, not this fix's scope). Cue timings
 * pass through untouched: the writing stays in sync with the
 * words, exactly as ordered. Exports are never cleaned — this
 * runs on the burn copy only.
 */
object BurnTextClean {

    private val DECORATION: Set<Char> =
        "\"'“”‘’«»‹›()[]{}-—–…_|*#~^".toSet()

    private fun isArabicLetter(c: Char): Boolean {
        val o = c.code
        return o in 0x0621..0x064A || o in 0x066E..0x06D3 ||
            o in 0x0750..0x077F || o in 0x08A0..0x08FF
    }

    /** What the burn font can draw in an Arabic cue. */
    private fun drawableInArabic(c: Char): Boolean {
        val o = c.code
        return c == ' ' || c == '\n' ||
            o in 0x0600..0x06FF || o in 0x0750..0x077F ||
            o in 0x08A0..0x08FF || o in 0xFB50..0xFDFF ||
            o in 0xFE70..0xFEFF ||
            (o < 128 && c.isDigit()) || c == '.' || c == '!' || c == ':'
    }

    private fun cleanText(text: String, arabicMode: Boolean): String {
        var s = text.filter { it !in DECORATION }
        if (arabicMode) s = s.filter { drawableInArabic(it) }
        s = s.replace(Regex(" {2,}"), " ").trim()
        s = s.trimStart('،', '؛', ':', ',', '.', '!', '؟', '?', ' ')
        s = s.trimEnd('،', '؛', ':', ' ')
        return s.trim()
    }

    /** The cues as they should burn: cleaned text, same timings. */
    fun cleanCues(segments: List<AsrSegment>): List<AsrSegment> {
        val arabicMode = segments.count { seg ->
            seg.text.any { isArabicLetter(it) }
        } * 2 > segments.size
        return segments.mapNotNull { seg ->
            val cleaned = cleanText(seg.text, arabicMode)
            val keep = if (arabicMode) {
                cleaned.any { isArabicLetter(it) }
            } else {
                cleaned.isNotEmpty()
            }
            if (keep) seg.copy(text = cleaned) else null
        }
    }
}
