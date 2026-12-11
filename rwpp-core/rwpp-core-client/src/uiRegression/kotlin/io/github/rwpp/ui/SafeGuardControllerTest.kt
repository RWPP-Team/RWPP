package io.github.rwpp.ui

import com.corrodinggames.rts.game.Player
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.map.Map
import com.corrodinggames.rts.game.units.AttackMode
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Waypoint
import com.corrodinggames.rts.game.units.air.Dropship
import com.corrodinggames.rts.game.units.land.Builder
import com.corrodinggames.rts.game.units.land.Hovercraft
import com.corrodinggames.rts.game.units.land.Tank
import com.corrodinggames.rts.gameFramework.CommandController
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.ReplayEngine
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import com.corrodinggames.rts.gameFramework.path.PathEngine
import com.corrodinggames.rts.gameFramework.utility.UnitList
import io.github.rwpp.game.hud.SafeGuardController
import io.github.rwpp.mixin.hud.SafeGuardMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SafeGuardControllerTest {
    private val unsafe: sun.misc.Unsafe =
        sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
            .get(null) as sun.misc.Unsafe

    private inline fun <reified T> allocate(): T = unsafe.allocateInstance(T::class.java) as T

    @Test
    fun safeGuardMixinInjectsIntoNativeInterfaceEngineOrderGuardAndUpdate() {
        AsmRegistry.clear()
        try {
            val name = "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine"
            val original = javaClass.classLoader.getResourceAsStream("$name.class")!!.use { it.readBytes() }
            AsmRegistry.register(SafeGuardMixin::class.java)
            val transformed = AsmProcessor().transform(name, original, javaClass.classLoader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, 0)

            fun calls(methodName: String, hookMethod: String): Boolean =
                node.methods.any { method ->
                    method.name == methodName && method.instructions.toArray()
                        .filterIsInstance<MethodInsnNode>()
                        .any { it.owner == "io/github/rwpp/mixin/hud/SafeGuardMixin" && it.name == hookMethod }
                }

            assertTrue(calls("orderGuard", "suppressNonAttackingGuardUnits"))
            assertTrue(calls("update", "updateSafeGuardState"))
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun nonAttackingUnitsUseReturnFireDuringGuardWithoutChargingEnemiesAndRestoreAfterward() {
        val engineField = GameEngine::class.java.getDeclaredField("al").apply { isAccessible = true }
        val previousEngine = engineField.get(null)
        val engine = allocate<RWGameEngine>()
        engineField.set(null, engine)
        val teamArrayField = Team::class.java.getDeclaredField("teamArray").apply { isAccessible = true }
        val previousTeams = teamArrayField.get(null)
        SafeGuardController.resetForTest()

        try {
            val playerTeam = allocate<Player>().apply { teamId = 0; allyTeam = 0; name = "Player" }
            val enemyTeam = allocate<Player>().apply { teamId = 1; allyTeam = 1; name = "Enemy" }
            val teams = arrayOfNulls<Team>(Team.totalTeamSlots).apply {
                this[0] = playerTeam
                this[1] = enemyTeam
            }
            teamArrayField.set(null, teams)

            engine.playerTeam = playerTeam
            val gameMap = allocate<Map>()
            Map::class.java.getDeclaredField("mapLoaded").apply { isAccessible = true }.setBoolean(gameMap, true)
            engine.map = gameMap
            engine.replayEngine = allocate<ReplayEngine>()
            engine.networkEngine = allocate<NetworkEngine>().apply { networked = false }
            engine.pathEngine = allocate<PathEngine>().apply {
                PathEngine::class.java.getDeclaredField("activePaths").apply { isAccessible = true }
                    .set(this, java.util.LinkedList<Any>())
            }
            engine.commandController = CommandController()
            val ui = allocate<InterfaceEngine>().apply {
                selectedUnits = UnitList()
                pauseMenuOpen = false
            }
            engine.interfaceEngine = ui

            val waypointsField = OrderableUnit::class.java.getDeclaredField("waypoints").apply { isAccessible = true }
            val waypointsCountField = OrderableUnit::class.java.getDeclaredField("waypointsCount").apply { isAccessible = true }

            fun <T : OrderableUnit> initUnit(unit: T, id: Long, team: Team): T = unit.apply {
                this.id = id
                this.team = team
                this.attackMode = AttackMode.onlyInRange
                waypointsField.set(this, arrayOfNulls<Waypoint>(30))
                waypointsCountField.setInt(this, 0)
                this.maxHp = 200f
                this.hp = 200f
            }

            val builder = initUnit(allocate<Builder>(), 10L, playerTeam).apply { selected = true }
            val dropship = initUnit(allocate<Dropship>(), 11L, playerTeam).apply { selected = true }
            val hovercraft = initUnit(allocate<Hovercraft>(), 12L, playerTeam).apply { selected = true }
            val tank = initUnit(allocate<Tank>(), 13L, playerTeam).apply { selected = true }
            val holdFireBuilder = initUnit(allocate<Builder>(), 14L, playerTeam).apply {
                selected = true
                attackMode = AttackMode.holdFire
            }
            val guardedUnit = initUnit(allocate<Tank>(), 15L, playerTeam)
            val enemy = initUnit(allocate<Tank>(), 16L, enemyTeam)

            // Confirm the vanilla bug: unarmed units pass canAutoAttackUnit(enemy, true) in default mode.
            assertTrue(builder.canAutoAttackUnit(enemy, true))
            assertTrue(dropship.canAutoAttackUnit(enemy, true))
            assertTrue(hovercraft.canAutoAttackUnit(enemy, true))

            assertFalse(SafeGuardController.hasAttackCapability(builder))
            assertFalse(SafeGuardController.hasAttackCapability(dropship))
            assertFalse(SafeGuardController.hasAttackCapability(hovercraft))
            assertTrue(SafeGuardController.hasAttackCapability(tank))

            listOf(builder, dropship, hovercraft, tank, holdFireBuilder).forEach { ui.selectedUnits.a(it) }
            engine.gameTimeMillis = 1_000
            SafeGuardController.beforeOrderGuard(ui, guardedUnit)

            val issued = engine.commandController.localPendingCommands.filterIsInstance<CommandControllerCommand>()
            assertEquals(1, issued.size, "Expected one native AttackMode.returnFire command for unarmed units")
            val suppressCmd = issued.single()
            assertEquals(AttackMode.returnFire, suppressCmd.attackMode)
            assertTrue(suppressCmd.attackMode.ordinal in 0..5, "Must remain valid in AOI protocol range 0..5")

            // Verify standard vanilla wire round-trip compatibility for the command.
            val out = OutputNetStream()
            suppressCmd.write(out)
            val decoded = CommandControllerCommand(engine.commandController)
            decoded.read(InputNetStream(out.toByteArray()))
            assertEquals(AttackMode.returnFire, decoded.attackMode)

            // Apply the native command and verify only unarmed non-holdFire units changed mode.
            suppressCmd.issueCommand()
            assertEquals(AttackMode.returnFire, builder.attackMode)
            assertEquals(AttackMode.returnFire, dropship.attackMode)
            assertEquals(AttackMode.returnFire, hovercraft.attackMode)
            assertEquals(AttackMode.onlyInRange, tank.attackMode, "Attacking units must keep normal guard combat")
            assertEquals(AttackMode.holdFire, holdFireBuilder.attackMode, "Explicit holdFire must not be overwritten")

            // After applying returnFire, unarmed units never chase enemies during guard while tank still does.
            assertFalse(builder.canAutoAttackUnit(enemy, true))
            assertFalse(dropship.canAutoAttackUnit(enemy, true))
            assertFalse(hovercraft.canAutoAttackUnit(enemy, true))
            assertTrue(tank.canAutoAttackUnit(enemy, true))

            // Simulate guard waypoint + automatic front repair waypoint on top of guard: must NOT restore early.
            engine.commandController.localPendingCommands.clear()
            for (unit in listOf(builder, dropship, hovercraft)) {
                unit.queueWaypointCopy(Waypoint().apply { setGuard(guardedUnit) })
            }
            builder.queueWaypointFront().apply {
                setRepair(guardedUnit)
                automatic = true
            }
            assertTrue(SafeGuardController.hasGuardWaypoint(builder))

            engine.gameTimeMillis = 2_000
            SafeGuardController.update(engine)
            assertTrue(engine.commandController.localPendingCommands.isEmpty(), "Must keep returnFire while guarding/repairing")

            // Once builder stops guarding (e.g., player gives another order or target dies), restore previous mode.
            builder.clearWaypoints()
            engine.gameTimeMillis = 2_200
            SafeGuardController.update(engine)
            val restoreCommands = engine.commandController.localPendingCommands.filterIsInstance<CommandControllerCommand>()
            assertEquals(1, restoreCommands.size)
            assertEquals(AttackMode.onlyInRange, restoreCommands.single().attackMode)
            restoreCommands.single().issueCommand()
            assertEquals(AttackMode.onlyInRange, builder.attackMode)
            assertEquals(AttackMode.returnFire, dropship.attackMode, "Still-guarding dropship must stay protected")
            assertEquals(AttackMode.returnFire, hovercraft.attackMode, "Still-guarding hovercraft must stay protected")
        } finally {
            SafeGuardController.resetForTest()
            teamArrayField.set(null, previousTeams)
            engineField.set(null, previousEngine)
        }
    }
}
