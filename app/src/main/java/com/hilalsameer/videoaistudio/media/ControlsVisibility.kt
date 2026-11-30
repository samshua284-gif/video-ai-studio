package com.hilalsameer.videoaistudio.media

/**
 * Preview-controls visibility (0.11.2, TD-033): the pure
 * state machine behind every auto-hiding control layer in
 * the app — the in-film mini seek bar of the transcription
 * and subtitles previews, the burned-result player inline,
 * and the full-screen control band. The owner's refinement
 * of the 0.11.1 behaviour: controls live INSIDE the film,
 * hide after three seconds, and a tap on the film toggles
 * them. Extracted pure (timestamps in, state out) so the
 * transitions are host-tested exactly as they ship
 * (mt112); the Compose side (AutoHideControls in
 * Components.kt) only feeds it the wall clock on the house
 * 250 ms poll and renders [State.visible].
 *
 * The rules, each one a sentence the owner said:
 * - Controls are born visible, with the clock running.
 * - A tap on the film toggles: visible hides at once,
 *   hidden shows with a fresh clock.
 * - Any other interaction (a button press, a seek drag)
 *   shows the controls and restarts the clock, so a long
 *   gesture never loses them mid-way.
 * - A visible state whose clock has run [HIDE_AFTER_MS]
 *   expires to hidden; a hidden state never expires into
 *   view on its own.
 */
object ControlsVisibility {

    const val HIDE_AFTER_MS = 3000L

    data class State(val visible: Boolean, val shownAtMs: Long)

    /** The birth state: visible, clock started at [nowMs]. */
    fun shown(nowMs: Long): State = State(true, nowMs)

    /** The resting state: hidden, no clock running. */
    fun hidden(): State = State(false, 0L)

    /** A tap on the film: visible hides immediately;
     *  hidden shows with a fresh clock. */
    fun onTap(state: State, nowMs: Long): State =
        if (state.visible) hidden() else shown(nowMs)

    /** A button press or a seek drag: the controls show
     *  (if hidden) and the clock restarts either way. */
    fun onInteract(state: State, nowMs: Long): State = shown(nowMs)

    /** One clock tick: a visible state at or past
     *  [HIDE_AFTER_MS] since it was shown expires to
     *  hidden; every other state passes through unchanged. */
    fun tick(state: State, nowMs: Long): State =
        if (state.visible && nowMs - state.shownAtMs >= HIDE_AFTER_MS) {
            hidden()
        } else {
            state
        }
}
