package io.github.rwpp.game.building

import android.graphics.PointF
import io.github.rwpp.mixin.building.AeroTerrainEdgeBuildingCommandMixin
import io.github.rwpp.mixin.building.AeroTerrainEdgeBuildingPreviewMixin
import io.github.rwpp.mixin.building.BuildingPlanningDragSelectionMixin
import io.github.rwpp.mixin.building.BuildingPlanningIndependentInputMixin
import io.github.rwpp.mixin.building.BuildingPlanningRectPlacementMixin
import io.github.rwpp.mixin.building.BuildingPlanningSuppressCapturedMoveMixin
import io.github.rwpp.mixin.building.ConnectedMapPlacementMixin
import io.github.rwpp.mixin.building.MixedBuilderNativeActionBarMixin
import io.github.rwpp.mixin.building.MixedBuilderPlacementMixin
import io.github.rwpp.mixin.sandbox.SandboxEditorForceBuildMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.*

class MixedBuilderAndPlanningRectTest {
    @Test
    fun mixedBuilderPlacementResolvesCapableUnitWhenCommonUnitIsNull() {
        val builder = "builder"
        val combatEngineer = "combatEngineer"
        val tank = "tank"

        // Only combatEngineer can build Laser Defence; getCommonSelectedUnit() returns null on mixed selection.
        val resolved = resolveMixedBuilderPlacementCandidate(
            common = null,
            preferredSource = builder,
            selectedUnits = listOf(tank, builder, combatEngineer),
            hasAction = { it == combatEngineer },
            isAvailable = { it == combatEngineer },
            canAfford = { it == combatEngineer },
        )
        assertEquals(combatEngineer, resolved)

        // When both can build Turret, prefer an available + affordable builder (preferring source).
        val shared = resolveMixedBuilderPlacementCandidate(
            common = null,
            preferredSource = combatEngineer,
            selectedUnits = listOf(builder, combatEngineer),
            hasAction = { it == builder || it == combatEngineer },
            isAvailable = { true },
            canAfford = { true },
        )
        assertEquals(combatEngineer, shared)

        // When none can afford yet, still return a unit that owns the action so native shows resource error.
        val unaffordable = resolveMixedBuilderPlacementCandidate(
            common = null,
            preferredSource = null,
            selectedUnits = listOf(tank, builder, combatEngineer),
            hasAction = { it == builder },
            isAvailable = { it == builder },
            canAfford = { false },
        )
        assertEquals(builder, unaffordable)
    }

    @Test
    fun capablePlacementBuilderFilterExcludesUnitsThatCannotBuildChosenStructure() {
        val selected = listOf("tank", "builder", "combatEngineer")
        val turretCapable = filterCapablePlacementBuilders(selected) { it == "builder" || it == "combatEngineer" }
        assertEquals(listOf("builder", "combatEngineer"), turretCapable)

        val laserCapable = filterCapablePlacementBuilders(selected) { it == "combatEngineer" }
        assertEquals(listOf("combatEngineer"), laserCapable)
    }

    @Test
    fun nativeActionBarFallbackActivatesOnlyWhenAllSelectedUnitsAreBuilders() {
        assertEquals(
            "builder",
            resolveMixedBuilderActionBarOwner(
                common = null,
                selectedUnits = listOf("builder", "combatEngineer"),
                isBuildCapable = { it == "builder" || it == "combatEngineer" },
            ),
        )
        assertNull(
            resolveMixedBuilderActionBarOwner(
                common = null,
                selectedUnits = listOf("builder", "tank"),
                isBuildCapable = { it == "builder" },
            ),
        )
        assertEquals(
            "existingCommon",
            resolveMixedBuilderActionBarOwner(
                common = "existingCommon",
                selectedUnits = listOf("builder", "tank"),
                isBuildCapable = { false },
            ),
        )
    }

    @Test
    fun buildingTileSpanUsesInclusiveFootprintForBuildingsAndRadiusForMobileUnits() {
        // 1x1 Turret (0..0, 0..0)
        assertEquals(1 to 1, planningBuildingTileSpan(0, 0, 0, 0, isBuilding = true, radius = 12f, tileWidth = 20, tileHeight = 20))
        // 2x2 Generator (-1..0, -1..0)
        assertEquals(2 to 2, planningBuildingTileSpan(-1, -1, 0, 0, isBuilding = true, radius = 20f, tileWidth = 20, tileHeight = 20))
        // 3x3 Land Factory (-1..1, -1..1)
        assertEquals(3 to 3, planningBuildingTileSpan(-1, -1, 1, 1, isBuilding = true, radius = 30f, tileWidth = 20, tileHeight = 20))
        // Non-building unit with larger radius
        assertEquals(2 to 2, planningBuildingTileSpan(0, 0, 0, 0, isBuilding = false, radius = 16f, tileWidth = 20, tileHeight = 20))
    }

    @Test
    fun planningRectGridGeneratesFlushSerpentineLayoutInAllDirections() {
        // 3x2 grid of 2x2 buildings (step = 40) dragged SE
        val se = assertNotNull(planningRectGridLayout(100f, 100f, 180f, 140f, stepX = 40f, stepY = 40f))
        assertEquals(3, se.cols)
        assertEquals(2, se.rows)
        assertEquals(1, se.dirX)
        assertEquals(1, se.dirY)
        assertEquals(
            listOf(
                100f to 100f, 140f to 100f, 180f to 100f,
                180f to 140f, 140f to 140f, 100f to 140f,
            ),
            se.cells.map { it.x to it.y },
        )

        // 2x2 grid dragged NW (negative dx, negative dy)
        val nw = assertNotNull(planningRectGridLayout(180f, 140f, 140f, 100f, stepX = 40f, stepY = 40f))
        assertEquals(2, nw.cols)
        assertEquals(2, nw.rows)
        assertEquals(-1, nw.dirX)
        assertEquals(-1, nw.dirY)
        assertEquals(
            listOf(
                180f to 140f, 140f to 140f,
                140f to 100f, 180f to 100f,
            ),
            nw.cells.map { it.x to it.y },
        )
    }

    @Test
    fun planningRectResolvesBlockedCellsAndHonorsNative29PlacementCap() {
        val grid = assertNotNull(planningRectGridLayout(0f, 0f, 140f, 80f, stepX = 20f, stepY = 20f))
        // 8x5 = 40 cells
        assertEquals(8, grid.cols)
        assertEquals(5, grid.rows)
        val blockedSet = setOf(20f to 0f, 40f to 20f)
        val plan = planningRectResolvePlacements(
            grid = grid,
            validateCell = { p -> if ((p.x to p.y) in blockedSet) null else p },
            maxPlacements = MAX_PLANNING_RECT_PLACEMENTS,
        )
        assertEquals(40, plan.totalCells)
        assertEquals(29, plan.valid.size)
        assertEquals(2, plan.blocked.size)
        assertEquals(9, plan.overLimit.size)
        assertEquals("8×5 (29/40)", planningRectCountLabel(plan.cols, plan.rows, plan.valid.size, plan.totalCells))
        assertEquals("3×2 (6)", planningRectCountLabel(3, 2, 6, 6))
    }

    @Test
    fun planningRectOuterWorldRectMatchesFullFootprintBounds() {
        // Two 3x3 factories (footprint -1..1, origin 10,10, tile 20) at tile (5,5) and (8,5)
        // Factory 1 center = (110, 110) occupies tiles 4..6 => x in [80, 140], y in [80, 140]
        // Factory 2 center = (170, 110) occupies tiles 7..9 => x in [140, 200], y in [80, 140]
        val outer = planningRectOuterWorldRect(
            anchorX = 110f,
            anchorY = 110f,
            dirX = 1,
            dirY = 1,
            cols = 2,
            rows = 1,
            stepX = 60f,
            stepY = 60f,
            originX = 10f,
            originY = 10f,
            tileWidth = 20f,
            tileHeight = 20f,
            footprintLeft = -1,
            footprintTop = -1,
            footprintRight = 1,
            footprintBottom = 1,
        )
        assertEquals(BuildingPlanningScreenRect(80f, 80f, 200f, 140f), outer)
    }

    @Test
    fun allPlacementAndPlanningMixinsComposeCleanlyOnActualGameBytecode() {
        AsmRegistry.clear()
        try {
            val interfaceEngineMixins = listOf(
                ConnectedMapPlacementMixin::class.java,
                SandboxEditorForceBuildMixin::class.java,
                AeroTerrainEdgeBuildingCommandMixin::class.java,
                AeroTerrainEdgeBuildingPreviewMixin::class.java,
                MixedBuilderPlacementMixin::class.java,
                BuildingPlanningRectPlacementMixin::class.java,
                BuildingPlanningIndependentInputMixin::class.java,
                BuildingPlanningSuppressCapturedMoveMixin::class.java,
            )
            interfaceEngineMixins.forEach(AsmRegistry::register)
            val ieTarget = "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine"
            val ieSource = javaClass.classLoader.getResourceAsStream("$ieTarget.class")!!.use { it.readBytes() }
            val ieTransformed = AsmProcessor().transform(ieTarget, ieSource, javaClass.classLoader)
            val ieNode = ClassNode().also { ClassReader(ieTransformed).accept(it, 0) }
            val ieCalls = ieNode.methods.flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }

            for ((ownerPart, methodName) in listOf(
                "MixedBuilderPlacementMixin" to "resolveMixedBuilderForPlacement",
                "MixedBuilderPlacementMixin" to "addCapableBuildersOnly",
                "MixedBuilderPlacementMixin" to "firstCapableBuilderForBlueprint",
                "BuildingPlanningRectPlacementMixin" to "keepPlanningBuildingArmed",
                "BuildingPlanningRectPlacementMixin" to "keepBuildersSelectedInPlanningMode",
                "AeroTerrainEdgeBuildingCommandMixin" to "candidatesAlongTerrainEdge",
                "AeroTerrainEdgeBuildingPreviewMixin" to "previewAlongTerrainEdge",
            )) {
                assertTrue(
                    ieCalls.any { it.owner.contains(ownerPart) && it.name == methodName },
                    "Expected $ownerPart.$methodName in transformed InterfaceEngine",
                )
            }

            AsmRegistry.clear()
            AsmRegistry.register(BuildingPlanningDragSelectionMixin::class.java)
            AsmRegistry.register(MixedBuilderNativeActionBarMixin::class.java)
            val biTarget = "com/corrodinggames/rts/gameFramework/gui/BattleInterface"
            val biSource = javaClass.classLoader.getResourceAsStream("$biTarget.class")!!.use { it.readBytes() }
            val biTransformed = AsmProcessor().transform(biTarget, biSource, javaClass.classLoader)
            val biNode = ClassNode().also { ClassReader(biTransformed).accept(it, 0) }
            val biCalls = biNode.methods.flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
            assertTrue(
                biCalls.any { it.owner.contains("MixedBuilderNativeActionBarMixin") && it.name == "resolveMixedBuildersForNativeActionBar" },
                "Expected MixedBuilderNativeActionBarMixin.resolveMixedBuildersForNativeActionBar in transformed BattleInterface",
            )
        } finally {
            AsmRegistry.clear()
        }
    }
}
