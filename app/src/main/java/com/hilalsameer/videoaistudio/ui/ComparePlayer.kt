package com.hilalsameer.videoaistudio.ui

import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.hilalsameer.videoaistudio.R
import kotlinx.coroutines.delay
import java.io.File

/**
 * The ONE before/after comparison component for the whole app
 * (TD-005, owner's order 2026-11-25: "these fixes apply to every
 * tool that needs an original/processed preview"). Every tool
 * screen — noise, enhance, trim, compress, extract, and the
 * future transcription/translation/subtitle/enhancement tools —
 * compares through here, so a playback fix lands everywhere at
 * once instead of being re-invented per screen.
 *
 * Design, each point earned from a field report:
 * - PlayerView's own controller is DISABLED: its centre play
 *   circle never answered taps inside these scrollable Compose
 *   screens and stayed visible as a dead promise (0.4.2 report).
 * - Our own Play/Pause button lives OUTSIDE the AndroidView — a
 *   Compose button always receives its click.
 * - A finished video restarts: in STATE_ENDED play() alone does
 *   nothing ("plays only once", 0.4.3 report), so play seeks to
 *   0 first when ended.
 * - Switching Original/Processed passes a rising [playSignal]:
 *   the newly selected side starts playing immediately, so each
 *   side is heard/seen on its own.
 * - The selected tab is highlighted (primaryContainer), so the
 *   user can see which side is loaded.
 * - Full screen: the video opens in an external full-screen
 *   frame (owner's request, 0.4.4). The SAME player instance
 *   moves its surface into the dialog, so playback continues
 *   from the same position; closing hands the surface back.
 * - Any PlaybackException prints itself under the player, so a
 *   failure names itself on screen instead of staying invisible.
 * - 0.11.1 (TD-032): a seek bar (the shared PreviewSeekBar)
 *   under the picture — the previews showed the clock but
 *   offered no way to move. In full screen the controls
 *   overlay the picture's foot and auto-hide after ~3 s
 *   without a touch; a tap brings them (and Close) back.
 *   Hiding is visibility only and never pauses playback.
 * - 0.11.2 (TD-033): the owner's three refinements of that
 *   first cut. The seek bar is now the slim [InFilmSeekBar]
 *   INSIDE the picture (inline as well as full screen),
 *   driven by the shared [rememberAutoHideControls]: it
 *   fades after ~3 s and a tap on the film toggles it. Full
 *   screen is truly immersive — the phone's status and
 *   navigation bars hide with it (transient by swipe) and
 *   are restored the moment the dialog leaves. And the
 *   screen stays awake while the film plays
 *   ([KeepScreenOnWhile]), here and in every preview.
 * - 0.11.3 (TD-034): full screen now FILLS the screen —
 *   gold slivers of the themed UI behind showed at both
 *   edges of the owner's screenshot. The dialog window is
 *   full-bleed (decor not fitted to system windows,
 *   match-parent layout, cutout area used) over an opaque
 *   black window background, and the full-screen surface
 *   crops to cover (RESIZE_MODE_ZOOM, black shutter). The
 *   inline view keeps its fit.
 */

@Composable
fun CompareTabs(processed: Boolean, onSelect: (Boolean) -> Unit) {
    Row(modifier = Modifier.padding(top = 6.dp)) {
        OutlinedButton(
            onClick = { onSelect(false) },
            modifier = Modifier.weight(1f),
            colors = if (!processed) ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ) else ButtonDefaults.outlinedButtonColors()
        ) { Text(stringResource(R.string.m3_before)) }
        Spacer(Modifier.padding(6.dp))
        OutlinedButton(
            onClick = { onSelect(true) },
            modifier = Modifier.weight(1f),
            colors = if (processed) ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ) else ButtonDefaults.outlinedButtonColors()
        ) { Text(stringResource(R.string.m3_after)) }
    }
}

@Composable
private fun rememberComparePlayer(file: File): ExoPlayer {
    val context = LocalContext.current
    val player = remember(file.absolutePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}

@Composable
private fun PlayPauseButton(
    player: ExoPlayer,
    playing: Boolean,
    onInteract: () -> Unit = {}
) {
    Button(onClick = {
        onInteract()
        if (playing) player.pause() else {
            if (player.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                player.seekTo(0)
            }
            player.play()
        }
    }) {
        Text(stringResource(if (playing) R.string.m3_pause else R.string.m3_play))
    }
}

@Composable
private fun useCompareState(
    player: ExoPlayer,
    fileKey: String,
    playSignal: Int
): Pair<Boolean, String?> {
    var errorText by remember(fileKey) { mutableStateOf<String?>(null) }
    var playing by remember(fileKey) { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                errorText = error.errorCodeName + ": " + (error.message ?: "")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(playSignal) {
        if (playSignal > 0) {
            if (player.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                player.seekTo(0)
            }
            player.play()
        }
    }
    return playing to errorText
}

@Composable
fun ComparePlayer(file: File, playSignal: Int) {
    val player = rememberComparePlayer(file)
    val (playing, errorText) = useCompareState(player, file.absolutePath, playSignal)
    var fullscreen by remember(file.absolutePath) { mutableStateOf(false) }

    // 0.11.1 (TD-032): the seek bar's clock, polled on the
    // house 250 ms cadence whether or not the player is
    // playing, so the thumb also lands correctly after a
    // seek made while paused.
    var positionMs by remember(file.absolutePath) { mutableLongStateOf(0L) }
    var durationMs by remember(file.absolutePath) { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            val d = player.duration
            durationMs = if (d > 0L) d else 0L
            delay(250)
        }
    }

    // 0.11.2 (TD-033): the inline mini bar's auto-hide
    // controls, and the screen held awake while playing.
    val controls = rememberAutoHideControls(file.absolutePath)
    KeepScreenOnWhile(playing)

    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            // 0.11.1 (TD-032) put the controls over the
            // picture's foot with a ~3 s fade; 0.11.2 (TD-033)
            // drives them by the shared AutoHideControls —
            // a tap on the film now TOGGLES them — and swaps
            // the seek bar for the slim in-film one.
            val fsControls = rememberAutoHideControls()
            // 0.11.2 (TD-033): true immersion — the phone's
            // own bars hid behind the app's buttons in the
            // owner's screenshot. Hide both system bars for
            // exactly the dialog's lifetime, transient by
            // swipe (an edge swipe peeks them back briefly),
            // and restore them on dispose so no other screen
            // can inherit a bar-less window.
            val view = LocalView.current
            DisposableEffect(view) {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (window != null) {
                    // 0.11.3 (TD-034): full-bleed — in the
                    // owner's screenshot gold slivers of the
                    // themed UI behind showed at both edges:
                    // the dialog window stopped at the system
                    // bars' insets and its own background let
                    // the activity through. The window now
                    // spans the whole display (decor does not
                    // fit system windows, layout is match-
                    // parent, the landscape cutout area is
                    // used) and its background is opaque
                    // black, so nothing behind it can ever
                    // peek through. The window dies with the
                    // dialog, so none of this needs restoring.
                    WindowCompat.setDecorFitsSystemWindows(window, false)
                    window.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT
                    )
                    window.setBackgroundDrawable(
                        ColorDrawable(android.graphics.Color.BLACK)
                    )
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams
                                .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                val controller = window?.let {
                    WindowInsetsControllerCompat(it, view)
                }
                controller?.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller?.hide(WindowInsetsCompat.Type.systemBars())
                onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
            }
            KeepScreenOnWhile(playing)
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = false
                            // 0.11.3 (TD-034): full screen
                            // FILLS — the picture crops to
                            // cover the whole display instead
                            // of letterboxing inside it, and
                            // the shutter behind it is black.
                            // The inline view below keeps the
                            // default fit.
                            resizeMode =
                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            setShutterBackgroundColor(
                                android.graphics.Color.BLACK
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                // The tap layer: above the picture (whose view
                // may swallow its own touches), below the
                // controls, so a tap anywhere on the film
                // toggles them.
                Box(
                    modifier = Modifier.fillMaxSize().clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { fsControls.onTap() }
                )
                if (fsControls.visible) {
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(12.dp)
                    ) {
                        InFilmSeekBar(
                            positionMs = positionMs,
                            durationMs = durationMs,
                            onSeek = { target ->
                                player.seekTo(target.toLong())
                                fsControls.onInteract()
                            },
                            onDrag = { fsControls.onInteract() }
                        )
                        Row(modifier = Modifier.padding(top = 8.dp)) {
                            PlayPauseButton(
                                player, playing,
                                onInteract = { fsControls.onInteract() }
                            )
                            Spacer(Modifier.padding(6.dp))
                            OutlinedButton(onClick = { fullscreen = false }) {
                                Text(stringResource(R.string.m3_close))
                            }
                        }
                    }
                }
            }
        }
    }
    Column {
        // 0.11.2 (TD-033): the mini seek bar lives INSIDE
        // the picture now — overlaid at its foot, fading
        // after ~3 s, toggled by a tap on the film.
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply { this.player = player; useController = false }
                },
                update = { view -> if (!fullscreen) view.player = player },
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { controls.onTap() }
            )
            if (controls.visible) {
                InFilmSeekBar(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    onSeek = { target ->
                        player.seekTo(target.toLong())
                        controls.onInteract()
                    },
                    onDrag = { controls.onInteract() },
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }
        Row(modifier = Modifier.padding(top = 6.dp)) {
            PlayPauseButton(player, playing, onInteract = { controls.onInteract() })
            Spacer(Modifier.padding(6.dp))
            OutlinedButton(onClick = { fullscreen = true }) {
                Text(stringResource(R.string.m3_fullscreen))
            }
        }
        if (errorText != null) {
            Text(
                errorText,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/**
 * Audio-only sibling for tools whose output has no picture
 * (MP3/WAV extraction): same behaviour — own Play/Pause button,
 * restart after end, autoplay on tab switch, errors on screen —
 * without a video surface.
 */
@Composable
fun AudioComparePlayer(file: File, playSignal: Int) {
    val player = rememberComparePlayer(file)
    val (playing, errorText) = useCompareState(player, file.absolutePath, playSignal)
    Column {
        Row(modifier = Modifier.padding(top = 6.dp)) {
            PlayPauseButton(player, playing)
        }
        if (errorText != null) {
            Text(
                errorText,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
