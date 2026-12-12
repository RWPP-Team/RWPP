package io.github.rwpp.game.hud

import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.actions.QueueUnitAction
import com.corrodinggames.rts.game.units.actions.SpecialActionCategory
import com.corrodinggames.rts.game.units.buildings.AntiNukeLauncher
import com.corrodinggames.rts.game.units.buildings.NukeLauncher
import io.github.rwpp.game.hud.OverflowProductionQueue.Admission
import io.github.rwpp.game.hud.OverflowProductionQueue.AdmissionInput
import io.github.rwpp.game.hud.OverflowProductionQueue.canEnqueue
import io.github.rwpp.game.hud.OverflowProductionQueue.classify
import io.github.rwpp.game.hud.OverflowProductionQueue.isExcludedSpecialProduction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OverflowProductionQueueTest {
    private fun input(
        unlocked: Boolean = true,
        built: Boolean = true,
        speed: Boolean = true,
        transport: Boolean = false,
        cap: Boolean = false,
        affordable: Boolean = false,
        onlyResource: Boolean = false,
    ) = AdmissionInput(
        unlocked = unlocked,
        builtAndNotTransported = built,
        factorySpeedPositive = speed,
        overTransportCapacity = transport,
        unitCapReached = cap,
        affordable = affordable,
        onlyResourceShortage = onlyResource,
    )

    @Test
    fun resourceShortageDeferredAndTransientGatesWaitInsteadOfDropping() {
        assertEquals(Admission.Resources, classify(input(onlyResource = true)))
        assertEquals(Admission.Waiting, classify(input(onlyResource = true, transport = true)))
        assertEquals(Admission.Waiting, classify(input(onlyResource = true, cap = true)))
        assertEquals(Admission.Waiting, classify(input(transport = true, affordable = true)))
        assertEquals(Admission.Waiting, classify(input(cap = true, affordable = true)))
        assertEquals(Admission.Waiting, classify(input(built = false, affordable = true)))
        assertEquals(Admission.Waiting, classify(input(speed = false, affordable = true)))
    }

    @Test
    fun readyAndPermanentFailuresAreDistinguished() {
        assertEquals(Admission.Ready, classify(input(affordable = true)))
        assertEquals(Admission.Waiting, classify(input(affordable = true, transport = true)))
        assertEquals(Admission.Blocked, classify(input(unlocked = false, onlyResource = true)))
        assertEquals(Admission.Blocked, classify(input()))
    }

    @Test
    fun enhancedProductionKeepsAffordableAndTemporarilyHeldOrdersLocal() {
        assertTrue(canEnqueue(Admission.Ready, enhancedProduction = true))
        assertTrue(canEnqueue(Admission.Waiting, enhancedProduction = true))
        assertFalse(canEnqueue(Admission.Blocked, enhancedProduction = true))
        assertFalse(canEnqueue(Admission.Ready, enhancedProduction = false))
        assertFalse(canEnqueue(Admission.Waiting, enhancedProduction = false))
        assertTrue(canEnqueue(Admission.Resources, enhancedProduction = false))
    }

    @Test
    fun specialNukeAndOrdnanceProductionBypassesWaitingQueueWhileUnitsAndUpgradesRemainEligible() {
        assertTrue(
            isExcludedSpecialProduction(
                category = SpecialActionCategory.queueUnit,
                producesUnitType = false,
                canQueueMultiple = false,
            ),
        )
        assertFalse(
            isExcludedSpecialProduction(
                category = SpecialActionCategory.queueUnit,
                producesUnitType = true,
                canQueueMultiple = true,
            ),
        )
        assertFalse(
            isExcludedSpecialProduction(
                category = SpecialActionCategory.upgrade,
                producesUnitType = false,
                canQueueMultiple = false,
            ),
        )
        val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null) as sun.misc.Unsafe
        val nukeLauncher = unsafe.allocateInstance(NukeLauncher::class.java) as NukeLauncher
        val antiNukeLauncher = unsafe.allocateInstance(AntiNukeLauncher::class.java) as AntiNukeLauncher
        val normalUnitQueueAction = object : QueueUnitAction("stub_unit") {
            override fun canQueueMultiple(): Boolean = true
            override fun getDisplayName(): String = "stub"
            override fun getDisplayDescription(): String = "stub"
            override fun getPriceValue(): Int = 100
            override fun getUnitType(): UnitTypeInterface? = null
            override fun getActionCategory(): SpecialActionCategory = SpecialActionCategory.queueUnit
            override fun getBuildSpeed(): Float = 0.01f
            override fun getCountForUnit(unit: Unit?, includeQueued: Boolean): Int = 0
            override fun compareTo(other: Any?): Int = 0
        }
        assertTrue(isExcludedSpecialProduction(nukeLauncher, normalUnitQueueAction))
        assertTrue(isExcludedSpecialProduction(antiNukeLauncher, normalUnitQueueAction))
    }
}
