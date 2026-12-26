package io.github.rwpp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.corrodinggames.rts.game.units.actions.MapPingType
import com.corrodinggames.rts.gameFramework.CommonUtils
import com.corrodinggames.rts.gameFramework.gui.MinimapHandler
import com.corrodinggames.rts.gameFramework.gui.MinimapHandlerNotificationType
import io.github.rwpp.game.minimap.*
import io.github.rwpp.logic.hud.NativeHudVisibility
import io.github.rwpp.mixin.hud.AeroMinimapPingLifecycleMixin
import io.github.rwpp.mixin.hud.NativeMinimapHudMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import kotlin.test.*
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode

class AeroMinimapIndicatorsTest {
    @Test
    fun minimapReserveLeavesRoomForControlsAndPreservesTheTerrainRatio() {
        val wide = flatMinimapHeight(228f, 500f, 74f, Size(4000f, 2000f))
        assertEquals(114f, wide)
        assertEquals(125f, flatMinimapHeight(228f, 500f, 74f, Size(1000f, 2000f)))
        assertEquals(125f, flatMinimapHeight(228f, 500f, 74f, Size(4000f, 4000f)))
        assertEquals(16f, flatMinimapHeight(228f, 90f, 74f, Size(1000f, 2000f)))
        assertEquals(150f, flatMinimapHeight(228f, 450f, 74f, Size(1000f, 2000f), compactAndroid = true))

        val projection = MinimapProjection(4000f, 2000f, 228f, wide)
        assertEquals(Offset.Zero, projection.worldToMap(0f, 0f))
        val world = assertNotNull(projection.mapToWorld(Offset(171f, 85.5f)))
        assertEquals(3000f, world.x, 0.001f)
        assertEquals(1500f, world.y, 0.001f)
    }

    @Test
    fun nativeOrderSignalsStayBoundedAndExpireAcrossClockResets() {
        AeroMinimapOrders.clear()
        try {
            AeroMinimapOrders.add(Float.NaN, 0f, 1000L)
            repeat(10) { AeroMinimapOrders.add(it.toFloat(), 2f, 1000L) }
            val bounded = AeroMinimapOrders.snapshot(1001L)
            assertEquals(8, bounded.size)
            assertEquals(2f, bounded.first().x)
            assertTrue(AeroMinimapOrders.snapshot(1701L).isEmpty())

            AeroMinimapOrders.add(4f, 5f, 2000L)
            assertTrue(AeroMinimapOrders.snapshot(1000L).isEmpty())
        } finally {
            AeroMinimapOrders.clear()
        }
    }

    @Test
    fun unitMarkersUseRelationshipColorsByDefaultAndKeepAnOriginalColorOption() {
        val originalColor = 0xff48c8e0.toInt()

        assertEquals(MINIMAP_PLAYER_UNIT_COLOR, minimapUnitColor(originalColor, isPlayerUnit = true, isEnemy = false, usePlayerColors = false))
        assertEquals(MINIMAP_ALLIED_UNIT_COLOR, minimapUnitColor(originalColor, isPlayerUnit = false, isEnemy = false, usePlayerColors = false))
        assertEquals(MINIMAP_ENEMY_UNIT_COLOR, minimapUnitColor(originalColor, isPlayerUnit = false, isEnemy = true, usePlayerColors = false))
        assertEquals(originalColor, minimapUnitColor(originalColor, isPlayerUnit = false, isEnemy = true, usePlayerColors = true))
    }

    @Test
    fun minimapUnitAndResourceMarkersUseSmallFixedScreenRadii() {
        assertEquals(0.9f, minimapUnitRadiusDp(isBuilding = false))
        assertEquals(1.25f, minimapUnitRadiusDp(isBuilding = true))
        assertEquals(0.8f, MINIMAP_RESOURCE_RADIUS_DP)
        assertEquals(0xffffffff.toInt(), MINIMAP_RESOURCE_COLOR)
    }

    @Test
    fun resourceMarkersIgnoreFogWhileUnitMarkersStillRequirePlayerVisibility() {
        val resources = minimapResourceDots(listOf(2 to 3, 7 to 8), tileWidth = 20, tileHeight = 20)
        assertEquals(2, resources.size)
        assertEquals(50f, resources.first().x)
        assertEquals(70f, resources.first().y)
        assertTrue(minimapUnitMarkerVisible(dead = false, hasTeam = true, transported = false, visibleToPlayer = true, shouldShowOnMinimap = true, virtualUnit = false))
        assertFalse(minimapUnitMarkerVisible(dead = false, hasTeam = true, transported = false, visibleToPlayer = false, shouldShowOnMinimap = true, virtualUnit = false))
    }

    @Test
    fun terrainPixelSnapshotsStayStableAcrossFogUpdatesAndMapReplacement() {
        val terrain = intArrayOf(0xff80a040.toInt(), 0xff182838.toInt(), 0xffc08040.toInt(), 0xff385078.toInt())
        val noFog = updateMinimapFogPixels(terrain, intArrayOf(), 2, 2, 2, null)
        assertContentEquals(terrain, noFog)

        val unchanged = updateMinimapFogPixels(terrain, noFog, 2, 2, 2, null)
        assertSame(noFog, unchanged, "Unchanged map/fog output should reuse the published immutable pixels")

        val fogged = updateMinimapFogPixels(
            terrain,
            noFog,
            2,
            2,
            2,
            arrayOf(byteArrayOf(0, 5), byteArrayOf(10, 4)),
        )
        assertNotSame(noFog, fogged, "A fog update must publish a fresh pixel array")
        assertContentEquals(
            intArrayOf(terrain[0], 0xff000000.toInt(), 0xff4c3319.toInt(), terrain[3]),
            fogged,
        )
        assertContentEquals(terrain, noFog, "Published pixels from the prior frame must remain unchanged")

        val replacementMap = updateMinimapFogPixels(terrain, intArrayOf(), 2, 2, 2, null)
        assertNotSame(noFog, replacementMap, "A map replacement starts a new published snapshot")
        assertContentEquals(noFog, replacementMap)
        assertContentEquals(terrain, noFog)
    }

    @Test
    fun notificationFadeUsesNativeHorizontalThenVerticalDeadzoneAndRenderDelta() {
        val horizontal = advanceNativeMinimapNotification(1f, 0.8f, 15f)
        assertEquals(0.4f, horizontal.scaleX, 0.00001f)
        assertEquals(0.8f, horizontal.scaleY)

        val vertical = advanceNativeMinimapNotification(0.2f, 0.8f, 10f)
        assertEquals(0f, vertical.scaleX)
        assertEquals(CommonUtils.applyDeadzone(0.8f, 0.005f * 10f), vertical.scaleY)
    }

    @Test
    fun borderFlashKeepsNativeColorPriorityAndIncludesUnitHitAlerts() {
        assertNull(minimapBorderFlashColor(emptyList(), false, 90f))
        assertEquals(
            android.graphics.Color.argb(255, (CommonUtils.sin(90f) * 230f).toInt(), 0, 0),
            minimapBorderFlashColor(listOf(MinimapHandlerNotificationType.unit), false, 90f),
            "Unit damage uses the requested red border pulse"
        )
        assertEquals(
            android.graphics.Color.argb(
                255,
                12,
                (CommonUtils.sin(90f) * 220f).toInt(),
                (CommonUtils.sin(90f) * 220f).toInt()
            ),
            minimapBorderFlashColor(listOf(MinimapHandlerNotificationType.message), false, 90f)
        )
        assertEquals(
            android.graphics.Color.argb(255, (CommonUtils.sin(90f) * 230f).toInt(), 0, 0),
            minimapBorderFlashColor(
                listOf(MinimapHandlerNotificationType.message, MinimapHandlerNotificationType.base), false, 90f
            )
        )
        assertEquals(
            android.graphics.Color.argb(255, 0, (CommonUtils.sin(90f) * 230f).toInt(), 0),
            minimapBorderFlashColor(listOf(MinimapHandlerNotificationType.unit), true, 90f)
        )
    }

    @Test
    fun alertPaletteAndScaleFloorsMatchNativeTypes() {
        assertEquals(
            android.graphics.Color.argb(200, 12, 227, 219),
            minimapAlertColor(MinimapHandlerNotificationType.message, 23f)
        )
        val pulseAlpha = (50f + CommonUtils.sin(23f) * 190f).toInt()
        assertEquals(
            android.graphics.Color.argb(pulseAlpha, pulseAlpha, 0, 0),
            minimapAlertColor(MinimapHandlerNotificationType.unit, 23f)
        )
        assertEquals(0.03f, minimapAlertDrawScale(MinimapHandlerNotificationType.unit, 0f))
        assertEquals(0.05f, minimapAlertDrawScale(MinimapHandlerNotificationType.base, 0f))
        assertEquals(1f, minimapAlertDrawScale(MinimapHandlerNotificationType.message, 1.2f))
    }

    @Test
    fun nukeMarkerPulsesAlphaFromTheNativeAngleWithoutChangingTeamColor() {
        val teamColor = 0xff48c8e0.toInt()
        val low = minimapNukeMarkerColor(teamColor, 0f)
        val high = minimapNukeMarkerColor(teamColor, 90f)
        assertEquals(0x66, low ushr 24)
        assertEquals(0xff, high ushr 24)
        assertEquals(teamColor and 0x00ffffff, low and 0x00ffffff)
        assertEquals(teamColor and 0x00ffffff, high and 0x00ffffff)
    }

    @Test
    fun animationAnglesAdvanceOnceUsingNativeDeltaAndWrapRule() {
        assertEquals(5f, advanceNativeMinimapAngle(179f, 1f, 6f))
        assertEquals(10f, advanceNativeMinimapAngle(0f, 2f, 5f))
    }

    @Test
    fun mapPingLifecycleMatchesNativeEffectTimings() {
        val pings = mutableListOf(MinimapPing(300f, 400f, MapPingType.attack, 0xff48c8e0.toInt()))
        advanceMinimapPings(pings, 100f)
        assertEquals(370f, pings.single().life)
        advanceMinimapPings(pings, 370f)
        assertEquals(1, pings.size, "A life of exactly zero still draws, matching EffectObject")
        advanceMinimapPings(pings, 0.1f)
        assertTrue(pings.isEmpty())
    }

    @Test
    fun mapPingOpacityFadesWithLifeAndIgnoresTheTintAlpha() {
        // Native paint alpha comes from the effect fields (fadeOut * 0.8); LightingColorFilter
        // tints RGB only, so even the translucent Team.getColor id -3 color (alpha 185) must not
        // dim the sprite any further than the ping's own 0.8 alpha.
        assertEquals(MINIMAP_PING_ALPHA, minimapPingOpacity(MINIMAP_PING_LIFE, MINIMAP_PING_LIFE))
        assertEquals(
            MINIMAP_PING_ALPHA / 2f,
            minimapPingOpacity(MINIMAP_PING_LIFE / 2f, MINIMAP_PING_LIFE),
            0.0001f,
        )
        assertEquals(0f, minimapPingOpacity(0f, MINIMAP_PING_LIFE))
        assertEquals(0f, minimapPingOpacity(-10f, MINIMAP_PING_LIFE))
    }

    @Test
    fun mapPingWobbleRepeatsTheNativeDrawTimeSine() {
        assertEquals(0f, minimapPingWobble(MINIMAP_PING_LIFE, MINIMAP_PING_LIFE), 0.001f)
        assertEquals(2f, minimapPingWobble(MINIMAP_PING_LIFE - 15f, MINIMAP_PING_LIFE), 0.001f)
        assertEquals(-2f, minimapPingWobble(MINIMAP_PING_LIFE - 45f, MINIMAP_PING_LIFE), 0.001f)
    }

    @Test
    fun mapPingMarkerFramesFollowTheNativeStripLayout() {
        assertEquals(6, MINIMAP_PING_ICON_FRAME)
        MapPingType.entries.forEachIndexed { index, type ->
            assertEquals(MINIMAP_PING_MARKER_FRAME_BASE + index, minimapPingMarkerFrame(type))
        }
        assertEquals(10, minimapPingMarkerFrame(MapPingType.nuke))
    }

    @Test
    fun mapPingWorldCoordinatesProjectOntoTheAeroMinimapArea() {
        val projection = MinimapProjection(4000f, 2000f, 228f, 114f)
        assertEquals(Offset(57f, 28.5f), projection.worldToMap(1000f, 500f))
    }

    @Test
    fun mapPingPlacementMatchesNativeTopLeftAndDrawOffsets() {
        val icon = minimapPingRect(
            x = 57f, y = 28.5f, frameWidth = 28f, frameHeight = 28f,
            unit = 1.5f, wobble = 2f, drawOffsetY = MINIMAP_PING_ICON_OFFSET_Y,
        )
        assertEquals(57f, icon.left)
        assertEquals(6.5f, icon.top, 0.001f)
        assertEquals(42f, icon.width, 0.001f)
        assertEquals(42f, icon.height, 0.001f)

        val marker = minimapPingRect(
            x = 57f, y = 28.5f, frameWidth = 28f, frameHeight = 28f,
            unit = 1.5f, wobble = 2f, drawOffsetY = MINIMAP_PING_MARKER_OFFSET_Y,
        )
        assertEquals(57f, marker.left)
        assertEquals(-1.9f, marker.top, 0.001f)
    }

    @Test
    fun mapPingScaleUsesTheNativeMinimapWidth() {
        assertEquals(0.912f, minimapPingUnit(228f, 250f), 0.001f)
        assertEquals(0.5f, minimapPingUnit(60f, 120f), 0.001f)
    }

    @Test
    fun mapPingCaptureRequiresHiddenHudAndEnabledSetting() {
        assertFalse(mapPingCaptureAllowed(hidden = false, showMapPingsOnMinimap = true))
        assertFalse(mapPingCaptureAllowed(hidden = true, showMapPingsOnMinimap = false))
        assertFalse(mapPingCaptureAllowed(hidden = false, showMapPingsOnMinimap = false))
        assertTrue(mapPingCaptureAllowed(hidden = true, showMapPingsOnMinimap = true))
    }

    @Test
    fun mapPingSignalsOnlyCaptureWhileTheNativeHudIsHidden() {
        val wasHidden = NativeHudVisibility.hidden
        try {
            AeroMinimapSignals.clear()
            NativeHudVisibility.hidden = false
            AeroMinimapSignals.capturePing(300f, 400f, -1, MapPingType.attack)
            assertTrue(AeroMinimapSignals.snapshot().pings.isEmpty())

            NativeHudVisibility.hidden = true
            AeroMinimapSignals.capturePing(300f, 400f, -1, MapPingType.attack)
            assertEquals(1, AeroMinimapSignals.snapshot().pings.size)
        } finally {
            NativeHudVisibility.hidden = wasHidden
            AeroMinimapSignals.clear()
        }
    }

    @Test
    fun mapPingLifeAdvancesOnTheGameUpdatePathAndRefreshesTheSnapshot() {
        val wasHidden = NativeHudVisibility.hidden
        try {
            NativeHudVisibility.hidden = true
            AeroMinimapSignals.clear()
            AeroMinimapSignals.capturePing(10f, 20f, -1, MapPingType.attack)
            AeroMinimapSignals.advancePings(100f)
            assertEquals(370f, AeroMinimapSignals.snapshot().pings.single().life)
            AeroMinimapSignals.advancePings(370f)
            assertEquals(1, AeroMinimapSignals.snapshot().pings.size, "A life of exactly zero still draws")
            AeroMinimapSignals.advancePings(0.1f)
            assertTrue(AeroMinimapSignals.snapshot().pings.isEmpty())
        } finally {
            NativeHudVisibility.hidden = wasHidden
            AeroMinimapSignals.clear()
        }
    }

    @Test
    fun mapPingSignalsKeepAtMost32PingsAndDropTheOldest() {
        val wasHidden = NativeHudVisibility.hidden
        try {
            NativeHudVisibility.hidden = true
            AeroMinimapSignals.clear()
            repeat(33) { index -> AeroMinimapSignals.capturePing(index.toFloat(), 0f, -1, MapPingType.normal) }
            val pings = AeroMinimapSignals.snapshot().pings
            assertEquals(32, pings.size)
            assertEquals(1f, pings.first().x)
            assertEquals(32f, pings.last().x)
            AeroMinimapSignals.clear()
            assertTrue(AeroMinimapSignals.snapshot().pings.isEmpty())
        } finally {
            NativeHudVisibility.hidden = wasHidden
            AeroMinimapSignals.clear()
        }
    }

    @Test
    fun mapPingSignalsClearWhenTheMinimapOwnerChanges() {
        val wasHidden = NativeHudVisibility.hidden
        try {
            NativeHudVisibility.hidden = true
            AeroMinimapSignals.clear()
            val first = MinimapHandler()
            val second = MinimapHandler()
            AeroMinimapSignals.capturePing(1f, 2f, -1, MapPingType.defend, first)
            AeroMinimapSignals.capturePing(3f, 4f, -1, MapPingType.defend, first)
            assertEquals(2, AeroMinimapSignals.snapshot().pings.size)

            // resetForMap hands the same UI a fresh handler; claiming the new owner drops old pings.
            AeroMinimapSignals.capturePing(5f, 6f, -1, MapPingType.defend, second)
            assertEquals(5f, AeroMinimapSignals.snapshot().pings.single().x)

            // The same instance keeps accumulating instead of clearing again.
            AeroMinimapSignals.capturePing(7f, 8f, -1, MapPingType.defend, second)
            assertEquals(2, AeroMinimapSignals.snapshot().pings.size)
        } finally {
            NativeHudVisibility.hidden = wasHidden
            AeroMinimapSignals.clear()
        }
    }

    @Test
    fun nativeMinimapPingEffectsAreIdentifiedByLayerStripAndFrame() {
        // Battlefield pings use the same strip/frames on layer 0 and must not match.
        assertFalse(isNativeMinimapPingEffect(0, MINIMAP_PING_STRIP, MINIMAP_PING_ICON_FRAME))
        assertFalse(isNativeMinimapPingEffect(MINIMAP_PING_DRAW_LAYER, 0, MINIMAP_PING_ICON_FRAME))
        assertTrue(isNativeMinimapPingEffect(MINIMAP_PING_DRAW_LAYER, MINIMAP_PING_STRIP, MINIMAP_PING_ICON_FRAME))
        assertTrue(
            isNativeMinimapPingEffect(
                MINIMAP_PING_DRAW_LAYER, MINIMAP_PING_STRIP, minimapPingMarkerFrame(MapPingType.retreat),
            )
        )
        assertFalse(isNativeMinimapPingEffect(MINIMAP_PING_DRAW_LAYER, MINIMAP_PING_STRIP, 5))
        assertFalse(
            isNativeMinimapPingEffect(
                MINIMAP_PING_DRAW_LAYER, MINIMAP_PING_STRIP, MINIMAP_PING_MARKER_FRAME_BASE + MapPingType.entries.size,
            )
        )
    }

    @Test
    fun mapPingLifecycleAndResetMixinsInjectIntoTheNativeClasses() {
        AsmRegistry.clear()
        try {
            listOf(
                AeroMinimapPingLifecycleMixin::class.java,
                NativeMinimapHudMixin::class.java,
            ).forEach(AsmRegistry::register)

            val effectEngine = transformedNode("com/corrodinggames/rts/gameFramework/effects/EffectEngine")
            assertTrue(
                effectEngine.methods.any { it.name == "updateEffects" && it.containsInjectedCallback() },
                "EffectEngine.updateEffects must advance the Aero ping life on the game update path",
            )
            val minimapHandler = transformedNode("com/corrodinggames/rts/gameFramework/gui/MinimapHandler")
            assertTrue(
                minimapHandler.methods.any { it.name == "resetForMap" && it.containsInjectedCallback() },
                "MinimapHandler.resetForMap must drop stale Aero pings on map changes",
            )
        } finally {
            AsmRegistry.clear()
        }
    }

    private fun transformedNode(target: String): ClassNode {
        val node = ClassNode()
        javaClass.classLoader.getResourceAsStream("$target.class")!!.use { ClassReader(it).accept(node, 0) }
        assertTrue(AsmProcessor().applyAsms(target, node), target)
        return node
    }

    private fun MethodNode.containsInjectedCallback(): Boolean =
        instructions.toArray().filterIsInstance<MethodInsnNode>().any { it.owner.startsWith("io/github/rwpp/") }
}
