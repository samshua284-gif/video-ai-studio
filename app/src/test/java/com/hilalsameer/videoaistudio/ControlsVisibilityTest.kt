package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.ControlsVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TD-033 twin of the mt112 host harness: the preview
 * controls visibility machine. Born visible, a tap on the
 * film toggles, any other interaction shows and restarts
 * the clock, and a visible state expires at exactly
 * HIDE_AFTER_MS — never a moment earlier, and a hidden
 * state never revives itself.
 */
class ControlsVisibilityTest {

    @Test
    fun bornVisibleWithClockRunning() {
        val s = ControlsVisibility.shown(1_000L)
        assertTrue(s.visible)
        assertEquals(1_000L, s.shownAtMs)
    }

    @Test
    fun tapTogglesBothWays() {
        val shown = ControlsVisibility.shown(0L)
        val hidden = ControlsVisibility.onTap(shown, 500L)
        assertFalse(hidden.visible)
        val back = ControlsVisibility.onTap(hidden, 2_000L)
        assertTrue(back.visible)
        assertEquals(2_000L, back.shownAtMs)
    }

    @Test
    fun interactShowsAndRestartsTheClock() {
        val hidden = ControlsVisibility.hidden()
        val shown = ControlsVisibility.onInteract(hidden, 700L)
        assertTrue(shown.visible)
        assertEquals(700L, shown.shownAtMs)
        val later = ControlsVisibility.onInteract(shown, 2_900L)
        assertTrue(later.visible)
        assertEquals(2_900L, later.shownAtMs)
    }

    @Test
    fun expiresAtExactlyThreeSeconds() {
        val s = ControlsVisibility.shown(10_000L)
        assertTrue(ControlsVisibility.tick(s, 12_999L).visible)
        assertFalse(ControlsVisibility.tick(s, 13_000L).visible)
        assertFalse(ControlsVisibility.tick(s, 99_000L).visible)
    }

    @Test
    fun hiddenNeverRevivesItself() {
        val h = ControlsVisibility.hidden()
        assertFalse(ControlsVisibility.tick(h, Long.MAX_VALUE - 1).visible)
    }

    @Test
    fun interactionPushesTheDeadlineOut() {
        var s = ControlsVisibility.shown(0L)
        s = ControlsVisibility.onInteract(s, 2_500L)
        assertTrue(ControlsVisibility.tick(s, 5_499L).visible)
        assertFalse(ControlsVisibility.tick(s, 5_500L).visible)
    }
}
