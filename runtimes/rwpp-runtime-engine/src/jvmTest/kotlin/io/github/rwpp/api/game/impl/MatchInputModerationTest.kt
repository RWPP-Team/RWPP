package io.github.rwpp.api.game.impl

import io.github.rwpp.api.game.impl.MatchInputModeration.Decision.*
import kotlin.test.*

class MatchInputModerationTest {
    private val match = MatchInputModeration<Any>()
    private val player = Any()
    private val second = 1_000_000_000L

    private fun burst(seconds: Long): List<MatchInputModeration.Decision> =
        List(100) { match.check(player, seconds * second) }

    @Test
    fun fastManualInputAndSingleNetworkFlushDoNotEscalate() {
        repeat(720) { assertEquals(ALLOW, match.check(player, it * second / 12)) }
        val delayed = burst(61)
        assertEquals(28, delayed.count { it == ALLOW })
        assertFalse(delayed.any { it == WARN || it == KICK })
        assertFalse(burst(71).any { it == WARN || it == KICK })
    }

    @Test
    fun sustainedOverrunsWarnThenKickAfterGraceAndOnlyForThisMatch() {
        assertFalse(burst(0).contains(WARN))
        assertFalse(burst(1).contains(WARN))
        assertEquals(1, burst(2).count { it == WARN })
        for (time in 3L..7L) assertFalse(burst(time).contains(KICK))
        assertEquals(1, burst(8).count { it == KICK })
        assertTrue(match.isKicked(player))
        assertEquals(DROP, match.check(player, 100 * second))
        assertEquals(ALLOW, match.check(Any(), 100 * second))
        match.clear()
        assertFalse(match.isKicked(player))
        assertEquals(ALLOW, match.check(player, 101 * second))
    }

    @Test
    fun undeliveredWarningAndLongGapsCannotCauseAnImmediateKick() {
        burst(0); burst(1)
        assertTrue(burst(2).contains(WARN))
        match.warningFailed(player)
        burst(6); burst(7)
        assertTrue(burst(8).contains(WARN))
        assertFalse(burst(60).contains(KICK))
        assertFalse(burst(61).contains(KICK))
        assertTrue(burst(62).contains(WARN))
    }
}
