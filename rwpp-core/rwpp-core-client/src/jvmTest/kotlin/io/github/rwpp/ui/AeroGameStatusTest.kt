package io.github.rwpp.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AeroGameStatusTest {
    @Test
    fun eventHudClickJumpRequiresUnlockedVisibleLiveEvents() {
        assertTrue(shouldHandleEventHudClick(events = true, visible = true, isEditMode = false, eventsLocked = false))
        assertFalse(shouldHandleEventHudClick(events = true, visible = true, isEditMode = false, eventsLocked = true))
        assertFalse(shouldHandleEventHudClick(events = true, visible = true, isEditMode = true, eventsLocked = false))
        assertFalse(shouldHandleEventHudClick(events = true, visible = false, isEditMode = false, eventsLocked = false))
        assertFalse(shouldHandleEventHudClick(events = false, visible = true, isEditMode = false, eventsLocked = false))
    }

    @Test
    fun creditsTextKeepsTheNativeAmountAndDeltaShape() {
        assertEquals("$1200 (+5)(-2)", aeroCreditsText(1200, 5, -2))
        assertEquals("$0 (+0)", aeroCreditsText(0, 0, 0))
        assertEquals("$75 (-3)", aeroCreditsText(75, -3, 0))
    }

    @Test
    fun creditsCarryTierEscalatesAcrossDecimalPlacesAndIgnoresDecreases() {
        assertEquals(0, creditsCarryTier(50, 99))
        assertEquals(0, creditsCarryTier(1200, 1250))
        assertEquals(0, creditsCarryTier(1000, 900))
        assertEquals(0, creditsCarryTier(-50, 150))

        assertEquals(1, creditsCarryTier(95, 105))
        assertEquals(1, creditsCarryTier(198, 200))
        assertEquals(2, creditsCarryTier(995, 1005))
        assertEquals(2, creditsCarryTier(1999, 2000))
        assertEquals(3, creditsCarryTier(9950, 10020))
        assertEquals(4, creditsCarryTier(99800, 100100))
        assertEquals(5, creditsCarryTier(999500, 1000200))

        val profiles = (1..5).map(::creditsCarryFlashProfile)
        for (i in 1 until profiles.size) {
            assertTrue(profiles[i].durationMillis > profiles[i - 1].durationMillis)
            assertTrue(profiles[i].peakScale > profiles[i - 1].peakScale)
            assertTrue(profiles[i].glowStrength > profiles[i - 1].glowStrength)
        }
    }
}
