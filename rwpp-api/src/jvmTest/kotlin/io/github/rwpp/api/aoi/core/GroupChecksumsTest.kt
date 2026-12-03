package io.github.rwpp.api.aoi.core

import kotlin.test.*

class GroupChecksumsTest {
    @Test
    fun `hash is stable across collection iteration order`() {
        val ref = GroupRef(8, 3)
        val first = listOf(unit(9), unit(2), unit(15))
        val reversed = linkedSetOf(unit(15), unit(2), unit(9))

        assertEquals(GroupChecksums.hash(ref, first), GroupChecksums.hash(ref, reversed))
    }

    @Test
    fun `simulation state and group identity changes affect the hash`() {
        val ref = GroupRef(8, 3)
        val base = unit(9)
        val initial = GroupChecksums.hash(ref, listOf(base))
        val variants = listOf(
            GroupChecksums.hash(GroupRef(9, 3), listOf(base)),
            GroupChecksums.hash(GroupRef(8, 4), listOf(base)),
            GroupChecksums.hash(ref, listOf(base.copy(id = 10))),
            GroupChecksums.hash(ref, listOf(base.copy(x = base.x + 1f))),
            GroupChecksums.hash(ref, listOf(base.copy(y = base.y + 1f))),
            GroupChecksums.hash(ref, listOf(base.copy(height = base.height + 1f))),
            GroupChecksums.hash(ref, listOf(base.copy(heading = base.heading + 1f))),
            GroupChecksums.hash(
                ref,
                listOf(base.copy(continuity = base.continuity.copy(hitPoints = base.continuity.hitPoints + 1f))),
            ),
            GroupChecksums.hash(
                ref,
                listOf(base.copy(continuity = base.continuity.copy(shield = base.continuity.shield + 1f))),
            ),
            GroupChecksums.hash(
                ref,
                listOf(
                    base.copy(
                        continuity = base.continuity.copy(buildProgress = base.continuity.buildProgress + 0.01f),
                    ),
                ),
            ),
            GroupChecksums.hash(
                ref,
                listOf(base.copy(continuity = base.continuity.copy(controlHash = base.continuity.controlHash xor 1L))),
            ),
            GroupChecksums.hash(
                ref,
                listOf(
                    base.copy(continuity = base.continuity.copy(unitRandomSeed = base.continuity.unitRandomSeed + 1)),
                ),
            ),
            GroupChecksums.hash(ref, listOf(base.copy(pathHash = base.pathHash + 1))),
            GroupChecksums.hash(ref, listOf(base.copy(targetId = base.targetId + 1))),
            GroupChecksums.hash(ref, listOf(base.copy(tacticalHash = base.tacticalHash + 1))),
        )

        variants.forEach { assertNotEquals(initial, it) }
    }

    @Test
    fun `peaceful digest ignores display animation and tactical target changes`() {
        val ref = GroupRef(8, 3)
        val base = unit(9).copy(continuity = unit(9).continuity.copy(peaceful = true), visualActive = false)
        val nearby = base.copy(
            x = base.x + 0.01f,
            y = base.y + 0.01f,
            height = base.height + 8f,
            heading = base.heading + 1f,
            targetId = base.targetId + 1,
            tacticalHash = base.tacticalHash + 1,
            continuity = base.continuity.copy(
                hitPoints = base.continuity.hitPoints + 0.001f,
                shield = base.continuity.shield + 0.001f,
                buildProgress = base.continuity.buildProgress + 0.000001f,
            ),
        )

        assertEquals(GroupChecksums.hash(ref, listOf(base)), GroupChecksums.hash(ref, listOf(nearby)))
    }

    @Test
    fun `peaceful digest still checks position health control seed and path`() {
        val ref = GroupRef(8, 3)
        val base = unit(9).copy(continuity = unit(9).continuity.copy(peaceful = true), visualActive = false)
        val variants = listOf(
            base.copy(x = base.x + 1f),
            base.copy(y = base.y + 1f),
            base.copy(continuity = base.continuity.copy(hitPoints = base.continuity.hitPoints + 1f)),
            base.copy(continuity = base.continuity.copy(shield = base.continuity.shield + 1f)),
            base.copy(continuity = base.continuity.copy(buildProgress = base.continuity.buildProgress + 0.01f)),
            base.copy(continuity = base.continuity.copy(controlHash = base.continuity.controlHash xor 1L)),
            base.copy(continuity = base.continuity.copy(unitRandomSeed = base.continuity.unitRandomSeed + 1)),
            base.copy(pathHash = base.pathHash + 1),
        )

        variants.forEach {
            assertNotEquals(GroupChecksums.hash(ref, listOf(base)), GroupChecksums.hash(ref, listOf(it)))
        }
    }

    @Test
    fun `recent damage marker alone does not enable idle animation checks`() {
        val ref = GroupRef(8, 3)
        val base = unit(9).copy(
            continuity = unit(9).continuity.copy(peaceful = true),
            visualActive = false,
        )
        val recentlyDamaged = base.copy(
            height = base.height + 3f,
            heading = base.heading + 1f,
            targetId = base.targetId + 5,
            tacticalHash = base.tacticalHash + 9,
            continuity = base.continuity.copy(peaceful = false),
        )

        assertEquals(GroupChecksums.hash(ref, listOf(base)), GroupChecksums.hash(ref, listOf(recentlyDamaged)))
    }

    @Test
    fun `hash rejects invalid ids duplicate ids and non-finite or unquantizable values`() {
        val ref = GroupRef(8, 3)
        val base = unit(9)

        assertFailsWith<IllegalArgumentException> { GroupChecksums.hash(GroupRef(0, 1), listOf(base)) }
        assertFailsWith<IllegalArgumentException> {
            GroupChecksums.hash(ref, listOf(base, base.copy(x = 100f)))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupChecksums.hash(ref, listOf(base.copy(id = 0)))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupChecksums.hash(ref, listOf(base.copy(targetId = -1)))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupChecksums.hash(ref, listOf(base.copy(x = Float.NaN)))
        }
        assertFailsWith<IllegalArgumentException> {
            GroupChecksums.hash(ref, listOf(base.copy(x = Float.MAX_VALUE)))
        }
    }

    private fun unit(id: Long) = GroupUnitDigest(
        id = id,
        x = 10f,
        y = -3f,
        height = 2f,
        heading = 0.25f,
        continuity = NativeContinuity(
            controlHash = 12,
            hitPoints = 100f,
            shield = 4f,
            buildProgress = 0.5f,
            unitRandomSeed = 99,
            peaceful = false,
        ),
        pathHash = 21,
        targetId = 30,
        tacticalHash = 41,
        visualActive = true,
    )
}
