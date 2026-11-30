package com.hilalsameer.videoaistudio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hilalsameer.videoaistudio.data.formatDuration
import com.hilalsameer.videoaistudio.media.SeekMath

/**
 * Shared skin components (0.8.0, TD-014), adapted from the
 * owner-approved template: one gold action button and one panel
 * card, so every tool screen wears the same face while its
 * engine stays exactly as it was. A caller's modifier is applied
 * after the defaults, so a call site can still win on size (the
 * dashboard import button keeps its owner-mandated 64 dp).
 */

@Composable
fun GoldButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(56.dp).then(modifier),
        colors = ButtonDefaults.buttonColors(
            containerColor = StudioTokens.Gold,
            contentColor = Color.Black
        ),
        shape = RoundedCornerShape(StudioTokens.ButtonRadius)
    ) {
        Text(text = text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ToolPanel(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = StudioTokens.Card),
        border = BorderStroke(1.dp, StudioTokens.CardBorder),
        shape = RoundedCornerShape(StudioTokens.CardRadius)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                color = StudioTokens.Gold,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            content()
        }
    }
}

/**
 * The one preview seek bar (0.11.1, TD-032): a slider plus
 * the elapsed/total readout, shared by the transcription
 * input preview, the subtitles soft preview and the
 * comparison player, so seeking behaves identically
 * everywhere. The previews always showed the clock but
 * offered no way to move — the owner's first 0.11.0 field
 * note. While the owner drags, the thumb and the readout
 * follow the drag (the caller's polled position is ignored)
 * and the seek itself lands on release, so the underlying
 * player is never chased frame by frame; the caller applies
 * the target to its player and its own position state, which
 * is what the subtitles overlay reads. All fraction math is
 * the pure [SeekMath].
 */
@Composable
fun PreviewSeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** Fired continuously while the owner drags — the
     *  full-screen player's auto-hide clock listens to it,
     *  so a long drag never loses its controls mid-gesture. */
    onDrag: () -> Unit = {}
) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val shownFraction = dragFraction ?: SeekMath.fraction(positionMs, durationMs)
    val shownPositionMs = dragFraction?.let {
        SeekMath.targetMs(it, durationMs).toLong()
    } ?: positionMs
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Slider(
            value = shownFraction,
            onValueChange = {
                dragFraction = it
                onDrag()
            },
            onValueChangeFinished = {
                dragFraction?.let { onSeek(SeekMath.targetMs(it, durationMs)) }
                dragFraction = null
            },
            enabled = durationMs > 0L,
            modifier = Modifier.weight(1f)
        )
        Text(
            "${formatDuration(shownPositionMs)} / ${formatDuration(durationMs)}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}
