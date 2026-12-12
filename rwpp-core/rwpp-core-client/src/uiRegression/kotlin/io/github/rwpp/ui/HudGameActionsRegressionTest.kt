package io.github.rwpp.ui

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.actions.ActionId
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.QueueUnitAction
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.actions.SpecialActionCategory
import io.github.rwpp.game.hud.HudActionRoute
import io.github.rwpp.game.hud.HudQueueCommandPlan
import io.github.rwpp.game.hud.hudActionHasQueueEntry
import io.github.rwpp.game.hud.hudActionOwnsQueueUnitAction
import io.github.rwpp.game.hud.hudActionPrimaryOwner
import io.github.rwpp.game.hud.hudActionRoute
import io.github.rwpp.game.hud.hudQueueCommandPlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HudGameActionsRegressionTest {
    @Test
    fun targetedActionRemovalReachesActiveModeCancellationWithoutQueueCounts() {
        for (type in listOf(ActionType.patrol, ActionType.guardUnit, ActionType.pingMap, ActionType.placeBuilding)) {
            assertEquals(
                HudActionRoute.CancelActiveAction,
                hudActionRoute(type, remove = true, queueEntryAvailable = false, activeActionMatches = true),
                "$type must cancel its active mode despite having no queue count"
            )
            assertEquals(
                HudActionRoute.Ignore,
                hudActionRoute(type, remove = true, queueEntryAvailable = false, activeActionMatches = false),
                "$type must not cancel a different active mode"
            )
        }
    }

    @Test
    fun queueRemovalUsesCountAvailabilityAndTargetGroundRemovesItsQueuedOrder() {
        assertEquals(
            HudActionRoute.RemoveQueueAction,
            hudActionRoute(ActionType.none, remove = true, queueEntryAvailable = true, activeActionMatches = false)
        )
        assertEquals(
            HudActionRoute.Ignore,
            hudActionRoute(
                ActionType.popupQueue,
                remove = true,
                queueEntryAvailable = false,
                activeActionMatches = false
            )
        )
        assertEquals(
            HudActionRoute.RemoveTargetedOrder,
            hudActionRoute(
                ActionType.targetGround,
                remove = true,
                queueEntryAvailable = false,
                activeActionMatches = false
            )
        )
        assertEquals(
            HudActionRoute.QueueAction,
            hudActionRoute(ActionType.none, remove = false, queueEntryAvailable = false, activeActionMatches = false)
        )
    }

    @Test
    fun removalCommandKeepsNativeUnitSpecificAndQueueFlags() {
        assertEquals(
            HudQueueCommandPlan(
                removeFromQueue = true, useUnitSpecificAction = true,
                queueExtraActionOrder = false
            ), hudQueueCommandPlan(unitSpecificAction = true, remove = true)
        )
        assertEquals(
            HudQueueCommandPlan(
                removeFromQueue = true, useUnitSpecificAction = false,
                queueExtraActionOrder = false
            ), hudQueueCommandPlan(unitSpecificAction = false, remove = true)
        )
        assertEquals(
            HudQueueCommandPlan(
                removeFromQueue = false, useUnitSpecificAction = true,
                queueExtraActionOrder = true
            ), hudQueueCommandPlan(unitSpecificAction = true, remove = false)
        )
    }

    @Test
    fun infoOnlyActionsNeverEnterTheGameCommandRoutes() {
        assertEquals(
            HudActionRoute.Ignore,
            hudActionRoute(
                ActionType.infoOnly,
                remove = false,
                queueEntryAvailable = false,
                activeActionMatches = false
            )
        )
        assertEquals(
            HudActionRoute.Ignore,
            hudActionRoute(ActionType.infoOnly, remove = true, queueEntryAvailable = true, activeActionMatches = true)
        )
    }

    @Test
    fun mixedTierSelectionResolvesQueueEntriesAndOwnersRegardlessOfSelectionOrder() {
        val upgradeT2 = stubUpgradeAction("upgrade_aa_t2", queuedCount = 1)
        val upgradeT3 = stubUpgradeAction("upgrade_aa_t3", queuedCount = 1)
        val t1Turret = stubOrderableUnit(mapOf(upgradeT2.storedActionId to upgradeT2))
        val t2Turret = stubOrderableUnit(mapOf(upgradeT3.storedActionId to upgradeT3))

        for (selection in listOf(listOf(t1Turret, t2Turret), listOf(t2Turret, t1Turret))) {
            assertTrue(hudActionHasQueueEntry(upgradeT2, selection))
            assertTrue(hudActionHasQueueEntry(upgradeT3, selection))
            assertSame(t1Turret, hudActionPrimaryOwner(upgradeT2, selection, remove = true))
            assertSame(t2Turret, hudActionPrimaryOwner(upgradeT3, selection, remove = true))
            assertTrue(hudActionOwnsQueueUnitAction(upgradeT2, selection))
            assertTrue(hudActionOwnsQueueUnitAction(upgradeT3, selection))
            assertEquals(
                HudActionRoute.RemoveQueueAction,
                hudActionRoute(
                    upgradeT2.actionType,
                    remove = true,
                    queueEntryAvailable = hudActionHasQueueEntry(upgradeT2, selection),
                    activeActionMatches = false,
                ),
            )
            assertEquals(
                HudActionRoute.RemoveQueueAction,
                hudActionRoute(
                    upgradeT3.actionType,
                    remove = true,
                    queueEntryAvailable = hudActionHasQueueEntry(upgradeT3, selection),
                    activeActionMatches = false,
                ),
            )
        }
        val unrelated = stubUpgradeAction("upgrade_other", queuedCount = 0)
        assertFalse(hudActionHasQueueEntry(unrelated, listOf(t1Turret, t2Turret)))
    }

    private fun stubUpgradeAction(id: String, queuedCount: Int): QueueUnitAction =
        object : QueueUnitAction(id) {
            override fun getCountForUnit(unit: Unit?, includeQueued: Boolean): Int = queuedCount
            override fun canQueueMultiple(): Boolean = false
            override fun getDisplayName(): String = id
            override fun getDisplayDescription(): String = id
            override fun getPriceValue(): Int = 1200
            override fun getUnitType(): UnitTypeInterface? = null
            override fun getActionCategory(): SpecialActionCategory = SpecialActionCategory.upgrade
            override fun getBuildSpeed(): Float = 0.001f
            override fun compareTo(other: Any?): Int = 0
        }

    private fun stubOrderableUnit(actions: Map<ActionId, SpecialAction>): OrderableUnit {
        val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null) as sun.misc.Unsafe
        val unit = unsafe.allocateInstance(StubTurretUnit::class.java) as StubTurretUnit
        unit.ownedActions = actions
        return unit
    }

    private class StubTurretUnit : com.corrodinggames.rts.game.units.buildings.turrets.AntiAirTurret(false) {
        var ownedActions: Map<ActionId, SpecialAction> = emptyMap()

        override fun getSpecialAction(id: ActionId?): SpecialAction? = id?.let(ownedActions::get)

        override fun getUnitTypeInterface(): UnitTypeInterface = throw UnsupportedOperationException()
    }
}
