package com.hilalsameer.videoaistudio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hilalsameer.videoaistudio.data.formatDuration
import com.hilalsameer.videoaistudio.media.ControlsVisibility
import com.hilalsameer.videoaistudio.media.SeekMath
import kotlinx.coroutines.delay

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
 * The Compose face of the pure [ControlsVisibility] machine
 * (0.11.2, TD-033): holds the machine's state for one preview
 * surface and polls its clock on the house 250 ms cadence.
 * A surface calls [onTap] from its film tap layer and
 * [onInteract] from every button and seek drag; [visible]
 * is all it renders by. Born visible; hides after ~3 s;
 * the next tap brings it back.
 */
class AutoHideControls internal constructor() {
    private var machine = ControlsVisibility.shown(System.currentTimeMillis())

    var visible by mutableStateOf(machine.visible)
        private set

    /** A tap on the film: visible hides at once, hidden shows. */
    fun onTap() {
        machine = ControlsVisibility.onTap(machine, System.currentTimeMillis())
        visible = machine.visible
    }

    /** A button press or a seek drag: show + a fresh clock. */
    fun onInteract() {
        machine = ControlsVisibility.onInteract(machine, System.currentTimeMillis())
        visible = machine.visible
    }

    internal fun refresh() {
        machine = ControlsVisibility.tick(machine, System.currentTimeMillis())
        visible = machine.visible
    }
}

@Composable
fun rememberAutoHideControls(vararg keys: Any?): AutoHideControls {
    val controls = remember(*keys) { AutoHideControls() }
    LaunchedEffect(controls) {
        while (true) {
            controls.refresh()
            delay(250)
        }
    }
    return controls
}

/**
 * Keep the screen awake exactly while [active] (0.11.2,
 * TD-033): the owner's film previews went dark mid-film
 * because nothing held the screen. The flag lives on the
 * composition's own view, is re-applied whenever [active]
 * flips, and is cleared on dispose — so a paused, finished
 * or abandoned preview can never leave the phone's sleep
 * switched off behind it. Inside a dialog the view is the
 * dialog's, so the full-screen player holds its own window.
 */
@Composable
fun KeepScreenOnWhile(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, active) {
        view.keepScreenOn = active
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * The in-film mini seek bar (0.11.2, TD-033), replacing the
 * below-picture PreviewSeekBar of 0.11.1: the owner asked
 * for a smaller, prettier bar that sits INSIDE the film.
 * A slim gold-on-dark pill overlaid at the picture's foot —
 * a 3 dp track, an 11 dp thumb and a compact elapsed/total
 * readout — shown and hidden by the surface's
 * [AutoHideControls]; this composable only seeks. A tap on
 * the track seeks straight to that point; a drag moves the
 * thumb and the readout together (the caller's polled
 * position is ignored mid-drag) and the seek lands on
 * release, so the player is never chased frame by frame.
 * The caller applies the target to its player and its own
 * position state, which is what the subtitles overlay
 * reads. All fraction math is the pure [SeekMath].
 * [onDrag] fires on every gesture contact, so the surface
 * can restart its auto-hide clock while the owner seeks.
 */
@Composable
fun InFilmSeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onDrag: () -> Unit = {}
) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val shownFraction = dragFraction ?: SeekMath.fraction(positionMs, durationMs)
    val shownPositionMs = dragFraction?.let {
        SeekMath.targetMs(it, durationMs).toLong()
    } ?: positionMs
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BoxWithConstraints(
            modifier = Modifier.weight(1f).height(22.dp)
                .pointerInput(durationMs) {
                    detectTapGestures { offset ->
                        if (size.width > 0) {
                            val f = (offset.x / size.width).coerceIn(0f, 1f)
                            onSeek(SeekMath.targetMs(f, durationMs))
                            onDrag()
                        }
                    }
                }
                .pointerInput(durationMs) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (size.width > 0) {
                                dragFraction =
                                    (offset.x / size.width).coerceIn(0f, 1f)
                            }
                            onDrag()
                        },
                        onHorizontalDrag = { change, _ ->
                            if (size.width > 0) {
                                dragFraction =
                                    (change.position.x / size.width).coerceIn(0f, 1f)
                            }
                            onDrag()
                        },
                        onDragEnd = {
                            dragFraction?.let {
                                onSeek(SeekMath.targetMs(it, durationMs))
                            }
                            dragFraction = null
                        },
                        onDragCancel = { dragFraction = null }
                    )
                }
        ) {
            val thumbSize = 11.dp
            Box(
                modifier = Modifier.align(Alignment.CenterStart).fillMaxWidth()
                    .height(3.dp)
                    .background(
                        Color.White.copy(alpha = 0.35f),
                        RoundedCornerShape(2.dp)
                    )
            )
            Box(
                modifier = Modifier.align(Alignment.CenterStart)
                    .fillMaxWidth(shownFraction).height(3.dp)
                    .background(StudioTokens.Gold, RoundedCornerShape(2.dp))
            )
            Box(
                modifier = Modifier.align(Alignment.CenterStart)
                    .offset(x = (maxWidth - thumbSize) * shownFraction)
                    .size(thumbSize)
                    .background(StudioTokens.Gold, CircleShape)
            )
        }
        Text(
            "${formatDuration(shownPositionMs)} / ${formatDuration(durationMs)}",
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}
