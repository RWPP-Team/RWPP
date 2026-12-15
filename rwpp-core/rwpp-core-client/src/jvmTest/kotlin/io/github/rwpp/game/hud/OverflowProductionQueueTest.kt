package io.github.rwpp.game.hud

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.actions.QueueUnitAction
import com.corrodinggames.rts.game.units.actions.SpecialActionCategory
import com.corrodinggames.rts.game.units.buildings.AntiNukeLauncher
import com.corrodinggames.rts.game.units.buildings.NukeLauncher
import com.corrodinggames.rts.game.units.custom.actions.CustomActionConfig
import com.corrodinggames.rts.game.units.custom.actions.ExtraAction
import com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
import com.corrodinggames.rts.game.units.custom.price.CustomPrice
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.game.hud.OverflowProductionQueue.Admission
import io.github.rwpp.game.hud.OverflowProductionQueue.AdmissionInput
import io.github.rwpp.game.hud.OverflowProductionQueue.canEnqueue
import io.github.rwpp.game.hud.OverflowProductionQueue.classify
import io.github.rwpp.game.hud.OverflowProductionQueue.isExcludedSpecialProduction
import io.github.rwpp.game.hud.OverflowProductionQueue.parseSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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

    @Test
    fun enhancedStockpileKeepsLaterOrdersLocalWhileTheNativeQueueIsBusy() {
        assertTrue(OverflowProductionQueue.canSubmitNextOrder(enhancedProduction = true, nativeQueueEmpty = true))
        assertFalse(OverflowProductionQueue.canSubmitNextOrder(enhancedProduction = true, nativeQueueEmpty = false))
        assertTrue(OverflowProductionQueue.canSubmitNextOrder(enhancedProduction = false, nativeQueueEmpty = false))
    }

    @Test
    fun stockpileWaitsForResourcesOnlyWhenItsWaitingQueueIsAvailable() {
        assertTrue(OverflowProductionQueue.canEnqueueStockpile(Admission.Ready, waitingEnabled = false))
        for (state in listOf(Admission.Resources, Admission.Waiting)) {
            assertFalse(OverflowProductionQueue.canEnqueueStockpile(state, waitingEnabled = false))
            assertTrue(OverflowProductionQueue.canEnqueueStockpile(state, waitingEnabled = true))
        }
        assertFalse(OverflowProductionQueue.canEnqueueStockpile(Admission.Blocked, waitingEnabled = true))
    }

    @Test
    fun repeatableCustomStockpileIsEligibleEvenWithoutAProducedUnitType() {
        val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null) as sun.misc.Unsafe
        val engine = GameEngine::class.java.getDeclaredField("al").apply { isAccessible = true }
        val previousEngine = engine.get(null)
        engine.set(null, unsafe.allocateInstance(RWGameEngine::class.java))
        val ammoLimit = try {
            LogicBoolean.create(null, "if self.ammoIncludingQueued(lessThan=4)")
        } finally {
            engine.set(null, previousEngine)
        }
        val config = CustomActionConfig().apply {
            displayType = SpecialActionCategory.queueUnit
            allowMultipleInQueue = true
            price = CustomPrice.creditsPrice(11000)
            isActive = ammoLimit
            addResources = CustomPrice().apply { ammo = 1 }
        }
        val action = ExtraAction(config, null)
        assertFalse(action.canQueueMultiple())
        assertFalse(isExcludedSpecialProduction(null, action))

        config.allowMultipleInQueue = false
        assertTrue(isExcludedSpecialProduction(null, action))
        config.allowMultipleInQueue = true
        config.addResources = CustomPrice()
        assertTrue(isExcludedSpecialProduction(null, action))
    }

    @Test
    fun snapshotParsingRoundTripsThePersistedFormat() {
        val raw = buildString {
            appendLine(1)
            appendLine("maps/skirmish/crossing_large.tmx")
            appendLine(3)
            appendLine(1700000000000L)
            appendLine(2)
            appendLine("4211 u_tank2 u_tank2")
            appendLine("4212 u_laser")
        }
        val snapshot = parseSnapshot(raw)!!
        assertEquals("maps/skirmish/crossing_large.tmx", snapshot.mapPath)
        assertEquals(3, snapshot.teamId)
        assertEquals(1700000000000L, snapshot.writtenAt)
        assertEquals(2, snapshot.entries.size)
        assertEquals(4211L to listOf("u_tank2", "u_tank2"), snapshot.entries[0])
        assertEquals(4212L to listOf("u_laser"), snapshot.entries[1])
    }

    @Test
    fun snapshotParsingRejectsWrongSchemaTruncatedAndCorruptInput() {
        // Wrong schema version.
        assertNull(parseSnapshot("2\nmaps/a.tmx\n1\n0\n0\n"))
        // Truncated: missing every content line.
        assertNull(parseSnapshot("1\n"))
        // Truncated: fewer factory lines than announced.
        assertNull(parseSnapshot("1\nmaps/a.tmx\n1\n0\n2\n4211 u_tank"))
        // Non-numeric team, timestamp, count and unit id.
        assertNull(parseSnapshot("1\nmaps/a.tmx\none\n0\n1\n4211 u_tank"))
        assertNull(parseSnapshot("1\nmaps/a.tmx\n1\nlater\n1\n4211 u_tank"))
        assertNull(parseSnapshot("1\nmaps/a.tmx\n1\n0\nmany\n4211 u_tank"))
        assertNull(parseSnapshot("1\nmaps/a.tmx\n1\n0\n1\nnot_a_unit u_tank"))
        // Announced count out of bounds.
        assertNull(parseSnapshot("1\nmaps/a.tmx\n1\n0\n0\n"))
        assertNull(parseSnapshot("1\nmaps/a.tmx\n1\n0\n257\n"))
    }

    @Test
    fun snapshotParsingDropsUnsafeActionTokensAndKeepsValidOnes() {
        // Whitespace splits tokens; each token then passes the charset whitelist. Slashes,
        // path fragments, and stray symbols inside one token are rejected before restoration.
        val snapshot = parseSnapshot("1\nmaps/a.tmx\n1\n0\n1\n4211 u_tank ../../etc/passwd u_tank;drop ok_token")!!
        assertEquals(listOf(4211L to listOf("u_tank", "ok_token")), snapshot.entries)
        // A line whose only token fails the whitelist disappears entirely.
        val empty = parseSnapshot("1\nmaps/a.tmx\n1\n0\n1\n4211 !!!!")!!
        assertTrue(empty.entries.isEmpty())
    }
}
