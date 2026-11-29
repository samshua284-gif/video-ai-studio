package com.hilalsameer.videoaistudio.media

import android.content.Context
import android.util.Base64
import java.io.File

/**
 * Subtitle burn-in model (0.11.0, TD-031): the owner's style
 * choices as one value, the libass force_style string they map
 * to, and the soft-preview cue lookup. Pure Kotlin except
 * [ensureBurnFont], so the mapping is host-testable exactly as
 * it ships.
 *
 * The style mapping was proven in the sandbox before a line of
 * app code existed (vas-host-test/mt110/PROOF.md): the shipped
 * FFmpegKit full-gpl build carries libass, and with the bundled
 * Noto Naskh Arabic passed as fontsdir, Arabic cues render
 * shaped, connected and RTL-correct — including embedded Latin
 * digits in their proper bidi position.
 */

/** The font libass is told to use, and where its file lives. */
const val BURN_FONT_NAME = "Noto Naskh Arabic"
private const val BURN_FONT_ASSET = "fonts/NotoNaskhArabic-Regular.ttf.b64"
private const val BURN_FONT_FILE = "NotoNaskhArabic-Regular.ttf"

/**
 * Text colours as libass PrimaryColour values (&HAABBGGRR —
 * note the blue-green-red byte order): white, the app's own
 * gold (#FFC52F), and yellow.
 */
enum class BurnColour(val assPrimary: String) {
    WHITE("&HFFFFFF"),
    GOLD("&H2FC5FF"),
    YELLOW("&H00FFFF")
}

data class BurnStyle(
    /** 0 small, 1 medium, 2 large. */
    val sizeStep: Int = 1,
    val colour: BurnColour = BurnColour.WHITE,
    /** False = bottom of the picture; true = lower third. */
    val lowerThird: Boolean = false,
    /** True = a translucent box behind the text. */
    val box: Boolean = false
) {
    /** libass FontSize, in the subtitles filter's 288-high
     *  virtual stage: ~5%, ~6.6% and ~8.3% of picture height. */
    fun fontSize(): Int = when (sizeStep) {
        0 -> 15
        2 -> 24
        else -> 19
    }

    /** libass MarginV in stage units (of 288): bottom sits
     *  ~9% up from the edge; the lower third ~28%. */
    fun marginV(): Int = if (lowerThird) 80 else 25

    /**
     * The force_style value for the subtitles filter. With the
     * box on, BorderStyle=3 draws the translucent background
     * and the outline/shadow are dropped (libass ignores them
     * under style 3); with it off, a dark outline and shadow
     * keep the text readable over bright pictures.
     */
    fun forceStyle(fontName: String = BURN_FONT_NAME): String = buildString {
        append("FontName=").append(fontName)
        append(",FontSize=").append(fontSize())
        append(",PrimaryColour=").append(colour.assPrimary)
        if (box) {
            append(",BorderStyle=3,BackColour=&H80000000")
        } else {
            append(",BorderStyle=1,Outline=1.5,Shadow=1")
        }
        append(",Alignment=2,MarginV=").append(marginV())
    }
}

/**
 * Escapes a file path for the filtergraph: inside the
 * subtitles filter's quoted filename, a backslash, a colon
 * (the option separator) and a single quote (the quote itself)
 * must each be backslash-escaped, in that order.
 */
fun escapeFilterPath(path: String): String =
    path.replace("\\", "\\\\").replace(":", "\\:").replace("'", "\\'")

/** The complete -vf value for a burn (see MediaCommands). */
fun subtitlesFilter(srtPath: String, fontsDir: String, style: BurnStyle): String =
    "subtitles='${escapeFilterPath(srtPath)}'" +
        ":fontsdir='${escapeFilterPath(fontsDir)}'" +
        ":force_style='${style.forceStyle()}'"

/** The cue on screen at [posSec] in the soft preview, or null
 *  in a gap: start-inclusive, end-exclusive, first match wins. */
fun cueAt(segments: List<AsrSegment>, posSec: Double): AsrSegment? =
    segments.firstOrNull { posSec >= it.startSec && posSec < it.endSec }

/**
 * Decodes the bundled font into filesDir/fonts/ the first time
 * it is needed (the gtcrn.onnx.b64 pattern from AudioTools)
 * and returns its directory — the subtitles filter's fontsdir.
 * A file of the wrong size (a torn earlier write) is decoded
 * again rather than trusted.
 */
fun ensureBurnFontDir(context: Context): File {
    val dir = File(context.filesDir, "fonts").apply { mkdirs() }
    val out = File(dir, BURN_FONT_FILE)
    val expected = Base64.decode(
        context.assets.open(BURN_FONT_ASSET).bufferedReader().readText(),
        Base64.DEFAULT
    )
    if (!out.exists() || out.length() != expected.size.toLong()) {
        out.writeBytes(expected)
    }
    return dir
}
