package io.github.rwpp.api.game.map

import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplayTimestampTest {
    @Test
    fun extractsNativeReplayFilenameTimestamp() {
        assertNotNull(Replay(0, "Coastline [1.16] (1 Jan 2025 12.30.45).replay").timestampMillis)
    }

    @Test
    fun parsesTimestampsAcrossMultipleLocalesAndFormats() {
        assertEquals(
            LocalDateTime.of(2025, 8, 5, 15, 38, 30),
            extractReplayLocalDateTime("Crossing Large (10p) [v1.15] (5 Aug 2025 15.38.30).replay"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 15, 21, 31, 55),
            extractReplayLocalDateTime("Crossing Large (10p) [v1.15] (15 12月 2026 21.31.55).replay"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 15, 9, 5, 0),
            extractReplayLocalDateTime("Map [v1.15] (15. Dez. 2026 09.05.00).replay"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 15, 21, 31, 55),
            extractReplayLocalDateTime("Map [v1.15] (15 déc. 2026 21:31:55).replay"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 15, 21, 31, 55),
            extractReplayLocalDateTime("Map [v1.15] (15 дек. 2026 21.31.55).replay"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 15, 21, 31, 55),
            extractReplayLocalDateTime("Map [v1.15] (15 12월 2026 21.31.55).replay"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 15, 21, 31, 55),
            extractReplayLocalDateTime("Map [v1.15] (2026-12-15 21.31.55).replay"),
        )

        val earlier = Replay(0, "Map [v1.15] (5 Aug 2025 15.38.30).replay").timestampMillis!!
        val later = Replay(1, "Map [v1.15] (15 12月 2026 21.31.55).replay").timestampMillis!!
        assertTrue(later > earlier)
    }

    @Test
    fun returnsNullWhenFilenameHasNoRecognizedTimestamp() {
        assertNull(Replay(0, "manual recording.replay").timestampMillis)
    }
}
