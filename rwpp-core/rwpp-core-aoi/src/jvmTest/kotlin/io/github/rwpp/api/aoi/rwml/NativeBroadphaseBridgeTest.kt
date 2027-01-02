package io.github.rwpp.api.aoi.rwml

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class NativeBroadphaseBridgeTest {
    @kotlin.test.BeforeTest
    fun loadTestLibrary() {
        val path = System.getenv("RWPP_BASE_ENGINE") ?: return
        io.github.rwpp.api.aoi.rwml.initializeNativeStages { java.nio.file.Path.of(path) }
        kotlin.test.assertNotNull(nativeStages)
    }

    @Test
    fun growingAndShrinkingBatchesMatchJvmIncludingWrappedSeams() {
        val random = Random(314)
        for ((width, height) in listOf(0f to 0f, 600f to 0f, 0f to 470f, 600f to 470f, 48f to 60f)) {
            for (size in listOf(1100, 1024, 129, 9, 3, 1)) {
                val bodies = List(size) { i ->
                    CombatCollisionBody(
                        5_000_000_000L + i,
                        when (i) {
                            0 -> 1f
                            1 -> (if (width > 0) width else 10f) - 1f
                            else -> random.nextFloat() * (if (width > 0) width else 900f)
                        },
                        if (i < 2) 2f else random.nextFloat() * (if (height > 0) height else 850f),
                        if (i == 0) 10f else random.nextFloat() * 10f,
                        if (i < 2) 1 else random.nextInt(3), i % 3 != 0,
                        if (i % 7 == 6) 5_000_000_000L + i - 1 else null,
                    )
                }
                val expected = CombatCollisionInterest.resolveJvm(bodies, width, height, 10f, 64f).toList()
                val result = nativeStages?.resolve(bodies, width, height, 64f, 650_000)
                if (System.getenv("RWPP_BASE_ENGINE") != null) assertNotNull(result)
                if (result != null) assertEquals(expected, result.toList())
                assertEquals(expected, CombatCollisionInterest.resolve(bodies.shuffled(random), width, height).toList())
            }
        }
    }

    @Test
    fun denseResultGrowsWithoutLosingPairsAndDuplicateIdsAreExcluded() {
        val bodies = List(1025) { i ->
            CombatCollisionBody(i + 1L, (i / 80) * 100f, 0f, 10f, 1, true, null)
        }
        nativeStages?.let {
            val result = assertNotNull(it.resolve(bodies, 0f, 0f, 64f, 1025 * 32))
            assertEquals(CombatCollisionInterest.resolveJvm(bodies, 0f, 0f, 10f, 64f).toList(), result.toList())
        }
        val expected = CombatCollisionInterest.resolveJvm(bodies.drop(1), 0f, 0f, 10f, 64f)
        assertEquals(expected.toList(), CombatCollisionInterest.resolve(bodies + bodies.first()).toList())
    }
}
