@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package io.github.rwpp.ui
import io.github.rwpp.api.ui.host.RenderThreadDispatcher

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toArgb
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hud.hideFullHealthBarDuringMultiSelection
import io.github.rwpp.game.hud.hudActionAvailable
import io.github.rwpp.game.units.comp.EntityRangeUnitComp
import io.github.rwpp.graphics.*
import io.github.rwpp.logic.hud.NativeHudVisibility
import io.github.rwpp.mixin.hud.*
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlin.test.*

class AeroEffectsTest : DesktopComposeGraphicsTest() {
    @Test
    fun pathsAreClippedBeforeGeneratingFlowGeometry() {
        val bounds = Rect(0f, 0f, 640f, 360f)
        assertEquals(
            Offset(0f, 180f) to Offset(640f, 180f),
            clipAeroSegment(Offset(-100000f, 180f), Offset(100000f, 180f), bounds)
        )
        assertNull(clipAeroSegment(Offset(-100f, -5f), Offset(1000f, -5f), bounds))
        assertEquals(
            Offset(10f, 10f) to Offset(10f, 10f),
            clipAeroSegment(Offset(10f, 10f), Offset(10f, 10f), bounds)
        )
        assertNull(clipAeroSegment(Offset(Float.NaN, 0f), Offset.Zero, bounds))
    }

    @Test
    fun worldEffectsRenderFlowAndDamageWithoutTakingPointerInput() {
        val dispatcher = RenderThreadDispatcher()
        val recomposer = androidx.compose.ui.platform.FrameRecomposer(dispatcher)
        val scene = androidx.compose.ui.scene.CanvasLayersComposeScene(
            recomposer,
            size = androidx.compose.ui.unit.IntSize(640, 360)
        )
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(640, 360)
        val state = androidx.compose.runtime.mutableStateOf(
            WorldVisuals(
                selected = listOf(
                    SelectedVisual(
                        Offset(420f, 80f), 18f, 1f, 0f, androidx.compose.ui.graphics.Color.Cyan,
                        selected = false, healthVisible = false, secondary = 0.5f, secondaryRecharging = true
                    ),
                    SelectedVisual(Offset(110f, 100f), 22f, 0.35f, 0.5f, androidx.compose.ui.graphics.Color.Cyan),
                    SelectedVisual(
                        Offset(60f, 260f),
                        20f,
                        0.5f,
                        0f,
                        androidx.compose.ui.graphics.Color.Cyan,
                        selected = false, trail = 0.8f
                    ),
                    SelectedVisual(
                        Offset(90f, 300f), 18f, 1f, 0f, androidx.compose.ui.graphics.Color.Cyan,
                        selected = false, healthVisible = false, construction = 0.4f, secondary = 0.6f
                    ),
                    SelectedVisual(
                        Offset(600f, 60f), 18f, 1f, 0.5f, androidx.compose.ui.graphics.Color.Cyan,
                        selected = false, healthVisible = false
                    ),
                    SelectedVisual(Offset(540f, 60f), 18f, 1f, 0.5f, androidx.compose.ui.graphics.Color.Cyan)
                ),
                orders = listOf(
                    AeroOrder(Offset(140f, 140f), Offset(520f, 270f), true, 12),
                    AeroOrder(Offset(270f, 160f), Offset(410f, 90f), false, kind = AeroOrderKind.RALLY)
                ),
                production = listOf(
                    AeroProductionVisual(
                        Offset(330f, 320f), 22f, "重型坦克", 18, 4, 0.4f, false,
                        androidx.compose.ui.graphics.Color.Green
                    )
                ), width = 640f, height = 360f,
                pausedLabel = "暂停", waitingLabel = "等待"
            )
        )
        var time = 0L
        fun render(): IntArray {
            repeat(4) {
                dispatcher.drain(); time += 16_666_667L; recomposer.performFrame(time); dispatcher.drain()
                scene.measureAndLayout(); surface.canvas.clear(0)
                scene.draw(surface.canvas.asComposeCanvas())
            }
            return surface.makeImageSnapshot().use { image ->
                org.jetbrains.skia.Bitmap().use { bitmap ->
                    bitmap.allocPixels(image.imageInfo); image.readPixels(bitmap)
                    IntArray(640 * 360) { bitmap.getColor(it % 640, it / 640) }
                }
            }
        }
        try {
            scene.setContent { androidx.compose.material3.MaterialTheme { AeroWorldEffectSurface(state.value) } }
            val first = render()
            assertTrue(first.any { it == 0xff8b929b.toInt() }, "Recharging energy uses a gray row")
            assertTrue(first.any { it == 0xffffcb74.toInt() }, "Usable secondary energy keeps its warm row")
            state.value = state.value.copy(phase = 0.5f)
            val second = render()
            assertTrue(first.count { it ushr 24 > 0 } > 300)
            assertEquals(0xff00ffff.toInt(), first[284 * 640 + 45], "The main bar retains its color at half health")
            assertEquals(0xffffc66b.toInt(), first[284 * 640 + 64], "The yellow trail follows the main bar")
            assertEquals(0, first[240 * 640 + 40], "Unselected units must not receive selected brackets")
            assertTrue(first[322 * 640 + 75] ushr 24 > 0, "Unselected construction progress stays visible")
            val shieldBlue = 0xff64ccff.toInt()
            assertEquals(shieldBlue, first[82 * 640 + 590], "Unselected shield is the same pale blue row")
            assertEquals(shieldBlue, first[87 * 640 + 530], "Selected shield uses the same color")
            assertEquals(
                36, (80..90).sumOf { y -> (580..620).count { x -> first[y * 640 + x] == shieldBlue } },
                "Only one two-pixel shield row is drawn"
            )
            assertTrue(first.indices.count { first[it] != second[it] } > 100, "Flow must move between frames")
            assertFalse(
                scene.sendPointerEvent(
                    androidx.compose.ui.input.pointer.PointerEventType.Press, Offset(200f, 180f),
                    button = androidx.compose.ui.input.pointer.PointerButton.Primary
                ).anyChangeConsumed
            )
            Files.createDirectories(Path.of("build/ui-regression"))
            surface.makeImageSnapshot().use {
                it.encodeToData()!!
                    .use { data -> Files.write(Path.of("build/ui-regression/aero-world-effects.png"), data.bytes) }
            }
            state.value = WorldVisuals(
                width = 640f, height = 360f,
                unitGroups = listOf(
                    AeroUnitGroupVisual(1, Rect(70f, 70f, 150f, 130f), 4),
                    AeroUnitGroupVisual(1, Rect(120f, 70f, 144f, 110f), 1)
                )
            )
            val groups = render()
            assertTrue(groups[63 * 640 + 110] ushr 24 > 0, "A group number is drawn above its members")
            assertEquals(0, groups[72 * 640 + 70], "Group labels leave the area around the members clear")
            assertEquals(0, groups[109 * 640 + 120], "A close group has no additional outline")
            state.value = state.value.copy(unitGroups = listOf(
                AeroUnitGroupVisual(1, Rect(70f, 70f, 150f, 130f), 4),
                AeroUnitGroupVisual(2, Rect(70f, 70f, 150f, 130f), 4),
            ))
            val mixedGroups = render()
            assertTrue(mixedGroups.any { it == aeroUnitGroupColors[0].toArgb() })
            assertTrue(mixedGroups.any { it == aeroUnitGroupColors[1].toArgb() })
            state.value = WorldVisuals(
                width = 640f, height = 360f,
                selectionMarks = List(84) { index ->
                    val center = Offset(30f + index % 14 * 35f, 30f + index / 14 * 40f)
                    AeroSelectionMark(center, 10f, aeroUnitGroupColors[0], false)
                } + AeroSelectionMark(Offset(565f, 285f), 45f, aeroUnitGroupColors[1], true),
            )
            val bulk = render()
            for ((center, radius, color, _) in state.value.selectionMarks) {
                val x = (center.x - radius).toInt()
                val y = (center.y - radius).toInt()
                val corner = bulk[y * 640 + x + 2]
                assertTrue(corner ushr 24 > 128, "Each selected unit keeps its own corners")
                val tint = color.toArgb()
                assertTrue((0..16 step 8).all { shift ->
                    kotlin.math.abs((corner ushr shift and 255) - (tint ushr shift and 255)) <= 3
                }, "Antialiased corner keeps the selection color")
                assertEquals(0, bulk[center.y.toInt() * 640 + center.x.toInt()])
            }
            fun stack(x: Float, y: Float, color: androidx.compose.ui.graphics.Color) = List(100) { index ->
                AeroSelectionMark(Offset(x + index % 10 * 10f / 9f, y + index / 10 * 6f / 9f), 10f, color, false)
            }
            val marks =
                stack(60f, 60f, aeroUnitGroupColors[0]) + stack(284f, 156f, aeroUnitGroupColors[1]) +
                    AeroSelectionMark(Offset(420f, 240f), 10f, aeroUnitGroupColors[0], false)
            val plan = AeroDenseSelection().layout(marks, aeroDenseSelectionReferenceSide(8192f, 8192f), aeroUnitGroupColors[0])
            state.value = state.value.copy(
                selectionMarks = marks,
                denseSelection = plan,
            )
            val compact = render()
            assertTrue(compact[47 * 640 + 65] ushr 24 > 128, "A dense selection draws a continuous local outline")
            assertTrue(compact[143 * 640 + 288] ushr 24 > 128, "A separate cluster draws its own outline")
            assertEquals(0, compact[50 * 640 + 51], "Individual corners inside the first dense area are replaced")
            assertEquals(0, compact[120 * 640 + 180], "Empty space between clusters remains clear")
            assertTrue(compact[230 * 640 + 412] ushr 24 > 128, "An isolated selected unit retains its own corner")
            val worldSelection = state.value
            state.value = worldSelection.copy(camera = Offset(-5f, -7f), zoom = 0.5f)
            val zoomedOut = render()
            assertTrue(zoomedOut[27 * 640 + 35] ushr 24 > 128, "The same box remains when zooming out")
            state.value = worldSelection.copy(camera = Offset(70f, 0f))
            val panned = render()
            assertTrue(panned[47 * 640 + 5] ushr 24 > 128, "Off-screen members still contribute to their box")
            state.value = worldSelection
            val underPointer = state.value.selectionMarks.first()
            state.value = state.value.copy(
                hoveredSelectionIndex = 0,
                selected = listOf(SelectedVisual(
                    underPointer.center, underPointer.radius, 1f, 0f, underPointer.color,
                    selected = true, hovered = true, healthVisible = false,
                )),
            )
            val hover = render()
            assertTrue(hover[47 * 640 + 65] ushr 24 > 128, "Hovering one member does not dissolve the local box")
            assertEquals(0, hover[50 * 640 + 52], "Hover corners inside the box stay hidden")

            val adjacent = AeroDenseSelectionPlan(listOf(
                AeroDenseSelectionBox(Rect(80f, 80f, 104f, 104f), aeroUnitGroupColors[0], false),
                AeroDenseSelectionBox(Rect(104f, 80f, 128f, 104f), aeroUnitGroupColors[0], false),
            ), BooleanArray(0))
            state.value = WorldVisuals(
                width = 640f, height = 360f, denseSelection = adjacent,
                selectionMarks = listOf(
                    AeroSelectionMark(Offset(95f, 92f), 8f, aeroUnitGroupColors[1], false),
                    AeroSelectionMark(Offset(133f, 96f), 10f, aeroUnitGroupColors[1], false),
                ),
            )
            val adjoining = render()
            assertTrue(adjoining[91 * 640 + 104] ushr 24 > 128, "Touching boxes keep a dividing edge")
            assertEquals(0, adjoining[84 * 640 + 90], "A small corner inside a large box is hidden")
            assertEquals(0, adjoining[86 * 640 + 125], "Crossing corners are clipped inside a large box")
            assertTrue(adjoining[86 * 640 + 141] ushr 24 > 128, "The corner outside both boxes stays visible")
        } finally {
            scene.close(); recomposer.close(); surface.close()
        }
    }

    @Test
    fun unselectedAndHoveredHealthUsesTheSameStyleAndRespectsVisibility() {
        assertTrue(aeroHealthVisible(selected = false, hovered = false, alwaysShow = true, hp = 0.4f, selectedUnitCount = 1))
        assertTrue(aeroHealthVisible(selected = false, hovered = true, alwaysShow = false, hp = 1f, selectedUnitCount = 1))
        assertFalse(aeroHealthVisible(selected = false, hovered = false, alwaysShow = false, hp = 0.4f, selectedUnitCount = 1))
        assertFalse(aeroHealthVisible(selected = false, hovered = false, alwaysShow = true, hp = 1f, selectedUnitCount = 1))
    }

    @Test
    fun multiSelectionHidesOnlyFullHealthBarsAndThinsTheSelectionOutline() {
        assertTrue(aeroHealthVisible(selected = true, hovered = false, alwaysShow = true, hp = 1f, selectedUnitCount = 1))
        assertFalse(aeroHealthVisible(selected = true, hovered = false, alwaysShow = true, hp = 1f, selectedUnitCount = 2))
        assertTrue(aeroHealthVisible(selected = true, hovered = false, alwaysShow = true, hp = 0.7f, selectedUnitCount = 2))
        assertTrue(aeroHealthVisible(selected = false, hovered = true, alwaysShow = false, hp = 1f, selectedUnitCount = 2))
        assertTrue(aeroHealthVisible(selected = false, hovered = false, alwaysShow = true, hp = 0.7f, selectedUnitCount = 2))

        assertFalse(hideFullHealthBarDuringMultiSelection(false, 2, 1f, 1f))
        assertFalse(hideFullHealthBarDuringMultiSelection(true, 1, 1f, 1f))
        assertFalse(hideFullHealthBarDuringMultiSelection(true, 2, 0.99f, 1f))
        assertTrue(hideFullHealthBarDuringMultiSelection(true, 2, 1f, 1f))
        assertTrue(EntityRangeUnitComp.isNativeHealthBarPaintColor(0xC8B72C2C.toInt()))
        assertTrue(EntityRangeUnitComp.isNativeHealthBarPaintColor(0x78FF3C3C.toInt()))
        assertTrue(EntityRangeUnitComp.isNativeHealthBarPaintColor(0x64E8D01A.toInt()))
        assertFalse(EntityRangeUnitComp.isNativeHealthBarPaintColor(0xC817B3CF.toInt()))
        assertFalse(EntityRangeUnitComp.isNativeHealthBarPaintColor(0xF00000FF.toInt()))
        assertEquals(0.8f, AERO_DRAG_SELECTION_STROKE_WIDTH)
    }

    @Test
    fun queuedBuildGuardAndPatrolKeepTheirMeaningWhenGrouped() {
        assertEquals(AeroOrderKind.GUARD, aeroOrderKind("guardAt"))
        assertEquals(AeroOrderKind.GUARD, aeroOrderKind("follow"))
        assertEquals(AeroOrderKind.BUILD, aeroOrderKind("build"))
        assertEquals(AeroOrderKind.REPAIR, aeroOrderKind("repair"))
        assertEquals(AeroOrderKind.PATROL, aeroOrderKind("patrol"))
        val base = AeroOrder(Offset.Zero, Offset(100f, 100f), false)
        val orders = listOf(
            base, base.copy(step = 1), base.copy(kind = AeroOrderKind.BUILD),
            base.copy(kind = AeroOrderKind.GUARD), base.copy(team = 1), base.copy(preview = true)
        )
        assertEquals(6, aeroOrderGroups(orders, true).size)
    }

    @Test
    fun oldSettingsLoadAndAllNewEffectsCanBeSavedIndependently() {
        val old = net.peanuuutz.tomlkt.Toml.decodeFromString(Settings.serializer(), "hideOriginalHud = true")
        assertTrue(old.hideOriginalHud)
        assertFalse(old.aeroSelection)
        assertFalse(old.aeroOrderEffects)
        assertFalse(old.aeroDamageNumbers)
        assertTrue(old.smoothGameTextures)
        assertFalse(old.enhancedWorldRendering)
        old.hudAnimations = false; old.hudChatShowTeam = true; old.hudChatShowTimestamp = true
        old.aeroSelection = true
        old.aeroOrderEffects = true; old.aeroGroupOrders = false
        old.aeroDamageNumbers = true; old.smoothGameTextures = false; old.enhancedWorldRendering = true
        old.aeroEnemyRangesOnly = true; old.aeroRallyPointEffects = true
        old.aeroProductionLabels = true; old.aeroAlliedProductionLabels = false
        val loaded = net.peanuuutz.tomlkt.Toml.decodeFromString(
            Settings.serializer(),
            net.peanuuutz.tomlkt.Toml.encodeToString(Settings.serializer(), old)
        )
        assertEquals(old, loaded)
    }

    @Test
    fun everyLiteralProductTranslationUsedBySettingsExistsInBothLanguages() {
        val source = Files.readString(Path.of("src/commonMain/kotlin/io/github/rwpp/ui/Settings.kt"))
        val keys = Regex("readI18n\\(\"(rwpp\\.[^\"$]+)\"").findAll(source).map { it.groupValues[1] }.toList()
        for (language in listOf("en", "zh")) {
            val properties = Properties().apply {
                Files.newBufferedReader(Path.of("src/commonMain/composeResources/files/rwpp_$language.properties"))
                    .use(::load)
            }
            keys.forEach { assertNotNull(properties.getProperty(it), "$language: $it") }
            assertNotNull(properties.getProperty("rwpp.settings.showWelcomeMessage"))
        }
    }

    @Test
    fun globalPatrolAndGuardDoNotRequireAPerUnitSpecialAction() {
        assertTrue(hudActionAvailable(com.corrodinggames.rts.game.units.actions.PatrolAction()) { error("Must not use per-unit lookup") })
        assertTrue(hudActionAvailable(com.corrodinggames.rts.game.units.actions.GuardAction()) { error("Must not use per-unit lookup") })
    }

    @Test
    fun groupFlowsMergeSameOrdersButKeepAttackAndMoveSeparate() {
        val commands = listOf(
            AeroOrder(Offset(0f, 0f), Offset(100f, 100f), false),
            AeroOrder(Offset(20f, 10f), Offset(100f, 100f), false),
            AeroOrder(Offset(20f, 10f), Offset(100f, 100f), true),
            AeroOrder(Offset(20f, 10f), Offset(300f, 300f), false)
        )
        val grouped = aeroOrderGroups(commands, true)
        assertEquals(3, grouped.size)
        assertEquals(Offset(10f, 5f), grouped.first().from)
        assertEquals(2, grouped.first().count)
        assertEquals(commands, aeroOrderGroups(commands, false))
    }

    @Test
    fun nativeHudMixinsTransformTheActualGameClassesAndFpsConditionKeepsPreferences() {
        AsmRegistry.clear()
        try {
            listOf(
                NativeFpsHudMixin::class.java, NativeResourceHudMixin::class.java,
                NativeBattleHudMixin::class.java, NativeMinimapHudMixin::class.java,
                AeroNativeSelectionMixin::class.java
            ).forEach(AsmRegistry::register)
            for (target in listOf(
                "com/corrodinggames/rts/game/RWGameEngine", "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine",
                "com/corrodinggames/rts/gameFramework/gui/BattleInterface",
                "com/corrodinggames/rts/gameFramework/gui/MinimapHandler", "com/corrodinggames/rts/game/units/Unit"
            )) {
                val node = ClassNode()
                javaClass.classLoader.getResourceAsStream("$target.class")!!.use { ClassReader(it).accept(node, 0) }
                assertTrue(AsmProcessor().applyAsms(target, node), target)
                assertTrue(node.methods.any { method ->
                    method.instructions.toArray().filterIsInstance<MethodInsnNode>()
                        .any { it.owner.startsWith("io/github/rwpp/ui/") || it.owner.startsWith("io/github/rwpp/mixin/hud/") }
                }, "Handler must be injected into $target")
            }
            NativeHudVisibility.hidden = true
            assertFalse(NativeFpsHudMixin.worldFps(true))
            assertFalse(NativeFpsHudMixin.overlayFps(true))
            NativeHudVisibility.hidden = false
            assertTrue(NativeFpsHudMixin.worldFps(true))
            assertFalse(NativeFpsHudMixin.worldFps(false))
        } finally {
            AsmRegistry.clear(); NativeHudVisibility.hidden = false
        }
    }
}
