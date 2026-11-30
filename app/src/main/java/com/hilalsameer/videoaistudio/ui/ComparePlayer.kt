package com.hilalsameer.videoaistudio.ui

import android.app.Activity
import android.content.Context
import android.graphics.Point
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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
 * - 0.11.5 (TD-036): full screen left the Compose
 *   Dialog for a platform ComponentDialog. Bytecode of
 *   the pinned compose-ui showed why the band survived
 *   0.11.3: DialogLayout measures itself from the
 *   APPLICATION-area display metrics (system bars
 *   excluded) and re-asserts window.setLayout to its
 *   child's measured size on EVERY layout pass, so the
 *   window never reaches the display's real edges and
 *   any one-shot sizing is overwritten at the next
 *   pass; and the window lookup cast view.parent to
 *   DialogWindowProvider although the provider is
 *   DialogLayout itself, so the 0.11.2/0.11.3 window
 *   blocks could not be trusted to have run at all
 *   (the owner's 0.11.2 report: the bars never hid).
 *   The platform dialog's window is held by direct
 *   reference and pinned to the REAL display metrics
 *   (see applyFullscreenGeometry), re-asserted on
 *   every recomposition and across rotation.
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

    // 0.11.5 (TD-036): full screen no longer rides the
    // Compose Dialog — see the note at the top of this
    // file and buildFullscreenDialog below. A platform
    // ComponentDialog holds the SAME content in a plain
    // ComposeView, and its window is sized from the
    // display's REAL metrics, so no band of the screen
    // behind can survive on any side, in either
    // orientation. The live values cross into the
    // dialog's own composition as snapshot states, so
    // the seek clock and the play state stay current.
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    val playingState = rememberUpdatedState(playing)
    val positionState = rememberUpdatedState(positionMs)
    val durationState = rememberUpdatedState(durationMs)
    val fsDialog = remember(file.absolutePath) {
        mutableStateOf<ComponentDialog?>(null)
    }
    DisposableEffect(file.absolutePath) {
        onDispose {
            fsDialog.value?.dismiss()
            fsDialog.value = null
        }
    }
    LaunchedEffect(fullscreen) {
        if (fullscreen) {
            val dialog = fsDialog.value ?: buildFullscreenDialog(
                context = context,
                layoutDirection = layoutDirection,
                player = player,
                playingState = playingState,
                positionState = positionState,
                durationState = durationState,
                onClose = { fullscreen = false }
            ).also { fsDialog.value = it }
            if (!dialog.isShowing) dialog.show()
        } else {
            fsDialog.value?.let { if (it.isShowing) it.dismiss() }
            // The dialog hid the phone's bars through its
            // own window; hand them back on the activity
            // window so no screen inherits a bar-less app.
            (context as? Activity)?.window?.let { activityWindow ->
                WindowInsetsControllerCompat(
                    activityWindow, activityWindow.decorView
                ).show(WindowInsetsCompat.Type.systemBars())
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
 * 0.11.5 (TD-036): pin a full-screen dialog window to
 * the display's REAL edges. The size comes from the
 * maximum window metrics (API 30+) or the display's
 * real size (below) — never from the application-area
 * metrics that exclude the system bars — the origin is
 * the display's top-left corner under an absolute
 * gravity, the decor does not fit the system windows,
 * the layout-in-screen flags are set, the cutout area
 * is fully used, and the window background is opaque
 * black. Idempotent: attributes are only rewritten
 * when something actually differs, so the per-frame
 * SideEffect in the dialog content costs nothing once
 * the geometry has converged.
 */
private fun applyFullscreenGeometry(
    window: Window,
    windowManager: WindowManager
) {
    val realWidth: Int
    val realHeight: Int
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bounds = windowManager.maximumWindowMetrics.bounds
        realWidth = bounds.width()
        realHeight = bounds.height()
    } else {
        val point = Point()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealSize(point)
        realWidth = point.x
        realHeight = point.y
    }
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.setBackgroundDrawable(
        ColorDrawable(android.graphics.Color.BLACK)
    )
    val cutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    } else {
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    val fillFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
    val attrs = window.attributes
    if (attrs.width != realWidth || attrs.height != realHeight ||
        attrs.gravity != (Gravity.TOP or Gravity.LEFT) ||
        attrs.x != 0 || attrs.y != 0 ||
        attrs.layoutInDisplayCutoutMode != cutoutMode ||
        (attrs.flags and fillFlags) != fillFlags
    ) {
        attrs.width = realWidth
        attrs.height = realHeight
        attrs.gravity = Gravity.TOP or Gravity.LEFT
        attrs.x = 0
        attrs.y = 0
        attrs.layoutInDisplayCutoutMode = cutoutMode
        attrs.flags = attrs.flags or fillFlags
        window.attributes = attrs
    }
}

/**
 * 0.11.5 (TD-036): build the platform full-screen
 * dialog for [ComparePlayer]. A [ComponentDialog] —
 * the same base class Compose's own dialog uses, so
 * the ComposeView finds its view-tree owners — but
 * with a plain ComposeView as content: no DialogLayout
 * sits between the content and the window re-sizing
 * the window back to the application area on every
 * layout pass. The window is held by direct reference,
 * so the geometry and the system-bar hiding can never
 * silently miss their target the way the old
 * parent-cast lookup could. Back press and every
 * other dismissal route funnel into [onClose].
 */
private fun buildFullscreenDialog(
    context: Context,
    layoutDirection: LayoutDirection,
    player: ExoPlayer,
    playingState: State<Boolean>,
    positionState: State<Long>,
    durationState: State<Long>,
    onClose: () -> Unit
): ComponentDialog {
    val dialog = ComponentDialog(
        context, android.R.style.Theme_Black_NoTitleBar_Fullscreen
    )
    val windowManager = (context as? Activity)?.windowManager
        ?: context.getSystemService(WindowManager::class.java)
    val composeView = ComposeView(context)
    composeView.setContent {
        FullscreenCompareContent(
            player = player,
            playing = playingState.value,
            positionMs = positionState.value,
            durationMs = durationState.value,
            layoutDirection = layoutDirection,
            windowManager = windowManager,
            windowProvider = { dialog.window },
            onClose = onClose
        )
    }
    dialog.setContentView(composeView)
    dialog.setCanceledOnTouchOutside(false)
    dialog.setOnCancelListener { onClose() }
    dialog.setOnDismissListener { onClose() }
    dialog.window?.let { applyFullscreenGeometry(it, windowManager) }
    return dialog
}

/**
 * The full-screen player surface, hosted by the
 * platform dialog from [buildFullscreenDialog]: the
 * same picture, tap layer and auto-hiding controls as
 * before, in the app's theme and the caller's layout
 * direction (a fresh ComposeView composition inherits
 * neither). A SideEffect re-asserts the window
 * geometry and the hidden system bars after every
 * recomposition — the 250 ms seek poll keeps that
 * cadence alive, and a rotation (the activity handles
 * configuration changes itself, so the dialog survives
 * it) re-runs it with the new orientation's real
 * metrics, so the picture stays glued to every edge.
 */
@Composable
private fun FullscreenCompareContent(
    player: ExoPlayer,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    layoutDirection: LayoutDirection,
    windowManager: WindowManager,
    windowProvider: () -> Window?,
    onClose: () -> Unit
) {
    VideoAIStudioTheme {
        CompositionLocalProvider(
            LocalLayoutDirection provides layoutDirection
        ) {
            val fsControls = rememberAutoHideControls()
            val view = LocalView.current
            SideEffect {
                val window = windowProvider()
                if (window != null) {
                    applyFullscreenGeometry(window, windowManager)
                    val controller =
                        WindowInsetsControllerCompat(window, view)
                    controller.systemBarsBehavior =
                        WindowInsetsControllerCompat
                            .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                }
            }
            KeepScreenOnWhile(playing)
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = false
                            // Full screen FILLS (0.11.3): the
                            // picture crops to cover the whole
                            // display, the shutter behind it is
                            // black. The inline view keeps fit.
                            resizeMode =
                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            setShutterBackgroundColor(
                                android.graphics.Color.BLACK
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                // The tap layer: above the picture (whose
                // view may swallow its own touches), below
                // the controls, so a tap anywhere on the
                // film toggles them.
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
                            OutlinedButton(onClick = onClose) {
                                Text(stringResource(R.string.m3_close))
                            }
                        }
                    }
                }
            }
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
