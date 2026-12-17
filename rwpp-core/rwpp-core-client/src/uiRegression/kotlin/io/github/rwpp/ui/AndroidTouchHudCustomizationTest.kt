/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package io.github.rwpp.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.corrodinggames.rts.gameFramework.gui.PromptResult
import io.github.rwpp.api.ui.aero.AeroAutoClearFocusHost
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.hud.HudViewport
import io.github.rwpp.config.HudComponentData
import io.github.rwpp.game.hud.NativeTouchControlBounds
import io.github.rwpp.game.hud.NativeTouchHudLayout
import io.github.rwpp.game.hud.TOUCH_PROMPT_CANCEL_HUD_ID
import io.github.rwpp.game.hud.TOUCH_PROMPT_CONFIRM_HUD_ID
import io.github.rwpp.game.hud.TOUCH_PROMPT_REPEAT_HUD_ID
import io.github.rwpp.game.hud.TOUCH_ZOOM_BUTTON_HUD_ID
import io.github.rwpp.game.hud.normalizeHudComponents
import io.github.rwpp.hud.HudComponentState
import io.github.rwpp.hud.HudComponentTemplate
import io.github.rwpp.hud.HudEditor
import io.github.rwpp.mixin.graphics.AeroNativeZoomMixin
import io.github.rwpp.mixin.hud.AeroPlacementPromptMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.skia.Surface
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AndroidTouchHudCustomizationTest : DesktopComposeGraphicsTest() {
    @Test
    fun legacyBundledTouchControlsSplitIntoIndividualButtonsPreservingScale() {
        val components = mutableListOf(
            HudComponentData("hud_console_vertical", 0f, 0f, relativeX = 1f, relativeY = 0f),
            HudComponentData(
                LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID,
                20f,
                300f,
                scale = 1.25f,
                relativeX = 0.05f,
                relativeY = 0.72f,
            ),
        )
        normalizeHudComponents(components)
        assertTrue(components.none { it.id == LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID })
        val splitIds = components.map { it.id }.filter { it in TouchQuickButton.allHudIds }
        assertEquals(TouchQuickButton.entries.map { it.hudId }, splitIds)
        for (item in components.filter { it.id in TouchQuickButton.allHudIds }) {
            assertEquals(1.25f, item.scale)
            assertNotNull(item.relativeX)
            assertNotNull(item.relativeY)
            assertTrue(item.relativeX!! in 0f..1f)
            assertTrue(item.relativeY!! in 0f..1f)
        }
    }

    @Test
    fun defaultAndroidTouchComponentsCoverAllQuickButtonsZoomAndBuildPrompts() {
        val quick = defaultTouchQuickButtonComponents()
        val nativeControls = defaultTouchNativeControlComponents()
        assertEquals(TouchQuickButton.entries.size, quick.size)
        assertEquals(TouchQuickButton.allHudIds, quick.map { it.id }.toSet())
        assertEquals(
            setOf(
                TOUCH_ZOOM_BUTTON_HUD_ID,
                TOUCH_PROMPT_CONFIRM_HUD_ID,
                TOUCH_PROMPT_CANCEL_HUD_ID,
                TOUCH_PROMPT_REPEAT_HUD_ID,
            ),
            nativeControls.map { it.id }.toSet(),
        )
        // Confirm, cancel, and repeat sit left-to-right at distinct horizontal anchors.
        val byId = nativeControls.associateBy { it.id }
        assertTrue(byId.getValue(TOUCH_PROMPT_CONFIRM_HUD_ID).relativeX!! < byId.getValue(TOUCH_PROMPT_CANCEL_HUD_ID).relativeX!!)
        assertTrue(byId.getValue(TOUCH_PROMPT_CANCEL_HUD_ID).relativeX!! < byId.getValue(TOUCH_PROMPT_REPEAT_HUD_ID).relativeX!!)
    }

    @Test
    fun nativeTouchHudLayoutMapsComposeRootPixelsToEngineRectsAndScales() {
        try {
            val zoomBounds = NativeTouchControlBounds(
                left = 200f,
                top = 400f,
                right = 296f,
                bottom = 508f,
                rootWidth = 1000f,
                rootHeight = 1000f,
            )
            NativeTouchHudLayout.updateZoom(zoomBounds)

            // 2x framebuffer scale: 1000x1000 root -> 2000x2000 engine screen.
            val track = NativeTouchHudLayout.computeZoomTrackRect(zoomBounds, 2000f, 2000f, dipScale = 2f)
            assertNotNull(track)
            assertEquals(496 - 4, track.left)
            assertEquals(496 + 4, track.right)
            assertEquals(908 - 100, track.top)
            assertEquals(908 + 100, track.bottom)

            val btnNormal = NativeTouchHudLayout.computeZoomButtonRect(zoomBounds, 2000f, 2000f, dipScale = 2f, userZoomFactor = 1f)
            val btnZoomedIn = NativeTouchHudLayout.computeZoomButtonRect(zoomBounds, 2000f, 2000f, dipScale = 2f, userZoomFactor = 3f)
            assertNotNull(btnNormal)
            assertNotNull(btnZoomedIn)
            assertEquals(400, btnNormal.left)
            assertEquals(592, btnNormal.right)
            assertTrue(btnZoomedIn.top < btnNormal.top, "zooming in should shift the zoom knob upward around its custom anchor")

            val zoomScale = NativeTouchHudLayout.computeZoomDrawScale(zoomBounds, 2000f, 2000f)
            assertNotNull(zoomScale)
            assertEquals(4f, zoomScale, 0.01f)

            val promptBounds = NativeTouchControlBounds(
                left = 700f,
                top = 800f,
                right = 820f,
                bottom = 920f,
                rootWidth = 1200f,
                rootHeight = 1000f,
            )
            NativeTouchHudLayout.updatePrompt(PromptResult.yes, promptBounds)
            val promptRect = NativeTouchHudLayout.computePromptButtonRect(promptBounds, 1200f, 1000f)
            val promptScale = NativeTouchHudLayout.computePromptDrawScale(promptBounds, 1200f, 1000f)
            assertNotNull(promptRect)
            assertNotNull(promptScale)
            assertEquals(700, promptRect.left)
            assertEquals(800, promptRect.top)
            assertEquals(120, promptRect.width)
            assertEquals(120, promptRect.height)
            assertEquals(1.2f, promptScale, 0.01f)
        } finally {
            NativeTouchHudLayout.clearAll()
        }
    }

    @Test
    fun zoomAndPlacementMixinsWrapNativeRectSetCallsInActualGameBytecode() {
        AsmRegistry.clear()
        try {
            AsmRegistry.register(AeroNativeZoomMixin::class.java)
            AsmRegistry.register(AeroPlacementPromptMixin::class.java)

            val battleTarget = "com/corrodinggames/rts/gameFramework/gui/BattleInterface"
            val battleNode = ClassNode()
            javaClass.classLoader.getResourceAsStream("$battleTarget.class")!!.use {
                ClassReader(it).accept(battleNode, 0)
            }
            assertTrue(AsmProcessor().applyAsms(battleTarget, battleNode))
            val zoomMethod = battleNode.methods.single { it.name == "handleZoomControls" && it.desc == "(F)V" }
            val zoomCalls = zoomMethod.instructions.toArray().filterIsInstance<MethodInsnNode>()
            assertEquals(
                1,
                zoomCalls.count { it.owner == "io/github/rwpp/mixin/graphics/AeroNativeZoomMixin" && it.name == "zoomTrackRect" },
                "zoom track Rect.set should be wrapped",
            )
            assertEquals(
                1,
                zoomCalls.count { it.owner == "io/github/rwpp/mixin/graphics/AeroNativeZoomMixin" && it.name == "zoomButtonRect" },
                "zoom button Rect.set should be wrapped",
            )
            assertEquals(
                1,
                zoomCalls.count { it.owner == "io/github/rwpp/mixin/graphics/AeroNativeZoomMixin" && it.name == "zoom" },
                "zoom artwork draw should stay redirected",
            )

            val uiTarget = "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine"
            val uiNode = ClassNode()
            javaClass.classLoader.getResourceAsStream("$uiTarget.class")!!.use {
                ClassReader(it).accept(uiNode, 0)
            }
            assertTrue(AsmProcessor().applyAsms(uiTarget, uiNode))
            val promptMethod = uiNode.methods.single {
                it.name == "handlePromptButton" &&
                    it.desc == "(Lcom/corrodinggames/rts/gameFramework/gui/PromptResult;Z)Z"
            }
            val promptCalls = promptMethod.instructions.toArray().filterIsInstance<MethodInsnNode>()
            assertEquals(
                3,
                promptCalls.count {
                    it.owner == "io/github/rwpp/mixin/hud/AeroPlacementPromptMixin" &&
                        it.name == "applyCustomPromptRect"
                },
                "all three prompt buttons (confirm, cancel, repeat) should honor custom Rect.set bounds",
            )
            assertEquals(
                3,
                promptCalls.count {
                    it.owner == "io/github/rwpp/mixin/hud/AeroPlacementPromptMixin" &&
                        it.name == "renderAeroPromptButton"
                },
            )
            assertFalse(promptCalls.none { it.owner == "android/graphics/Rect" && it.name == "contains" })
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun hudEditorPublishesScaledRootBoundsForZoomAndPromptAnchors() {
        val tasks = ConcurrentLinkedQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                tasks.add(block)
            }
        }
        val recomposer = FrameRecomposer(dispatcher)
        val scene = CanvasLayersComposeScene(recomposer, size = IntSize(1280, 720))
        val surface = Surface.makeRasterN32Premul(1280, 720)
        val zoom = HudComponentState(
            HudComponentData(TOUCH_ZOOM_BUTTON_HUD_ID, 0f, 0f, scale = 1.5f, relativeX = 0.5f, relativeY = 0.5f)
        )
        val confirm = HudComponentState(
            HudComponentData(TOUCH_PROMPT_CONFIRM_HUD_ID, 0f, 0f, scale = 1.25f, relativeX = 1f, relativeY = 1f)
        )
        var time = 0L
        fun render() {
            while (true) (tasks.poll() ?: break).run()
            time += 16_666_667L
            recomposer.performFrame(time)
            while (true) (tasks.poll() ?: break).run()
            scene.measureAndLayout()
            scene.draw(surface.canvas.asComposeCanvas())
        }

        NativeTouchHudLayout.clearAll()
        try {
            scene.setContent {
                MaterialTheme {
                    HudViewport {
                        HudEditor(
                            components = listOf(zoom, confirm),
                            isEditMode = false,
                            onEditModeChange = {},
                            onAddComponent = {},
                            onDeleteComponent = {},
                            availableTemplates = mapOf(
                                TOUCH_ZOOM_BUTTON_HUD_ID to HudComponentTemplate(
                                    "Zoom Button", 48f, 54f, compactWidth = true, compactHeight = true,
                                ) { AeroTouchZoomControlAnchor(isEditMode = false, enabled = true) },
                                TOUCH_PROMPT_CONFIRM_HUD_ID to HudComponentTemplate(
                                    "Build Confirm", 60f, 60f, compactWidth = true, compactHeight = true,
                                ) { AeroTouchPromptControlAnchor(PromptResult.yes, isEditMode = false, enabled = true) },
                            ),
                        )
                    }
                }
            }
            repeat(5) { render() }

            val zoomBounds = NativeTouchHudLayout.currentZoomBounds()
            assertNotNull(zoomBounds)
            assertEquals(1280f, zoomBounds.rootWidth, 1f)
            assertEquals(720f, zoomBounds.rootHeight, 1f)
            assertEquals(72f, zoomBounds.width, 1.5f) // 48dp * 1.5x scale
            assertEquals(81f, zoomBounds.height, 1.5f) // 54dp * 1.5x scale

            val confirmBounds = NativeTouchHudLayout.currentPromptBounds(PromptResult.yes)
            assertNotNull(confirmBounds)
            assertEquals(75f, confirmBounds.width, 1.5f) // 60dp * 1.25x scale
            assertEquals(75f, confirmBounds.height, 1.5f)
            assertEquals(1280f, confirmBounds.right, 1.5f)
            assertEquals(720f, confirmBounds.bottom, 1.5f)
        } finally {
            scene.close()
            surface.close()
            recomposer.close()
            NativeTouchHudLayout.clearAll()
        }
    }

    @Test
    fun unfocusedOverlayAutoClearFocusHostDoesNotInterceptNativeCanvasTouches() {
        val tasks = ConcurrentLinkedQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                tasks.add(block)
            }
        }
        val recomposer = FrameRecomposer(dispatcher)
        val scene = CanvasLayersComposeScene(recomposer, size = IntSize(1280, 720))
        val surface = Surface.makeRasterN32Premul(1280, 720)
        var time = 0L
        fun render() {
            while (true) (tasks.poll() ?: break).run()
            time += 16_666_667L
            recomposer.performFrame(time)
            while (true) (tasks.poll() ?: break).run()
            scene.measureAndLayout()
            scene.draw(surface.canvas.asComposeCanvas())
        }

        try {
            scene.setContent {
                MaterialTheme {
                    AeroAutoClearFocusHost(
                        modifier = Modifier.fillMaxSize(),
                        clearUnfocusedClicks = false,
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
            repeat(3) { render() }
            val result = scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(640f, 360f),
                type = PointerType.Touch,
            )
            assertFalse(
                result.dispatchedToAPointerInputModifier,
                "unfocused HUD overlay host must not claim touches on empty canvas space",
            )
        } finally {
            scene.close()
            surface.close()
            recomposer.close()
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test
    fun aeroTextFieldRecomposesSafelyUnderFocusHost() {
        val tasks = ConcurrentLinkedQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                tasks.add(block)
            }
        }
        val recomposer = FrameRecomposer(dispatcher)
        val scene = CanvasLayersComposeScene(recomposer, size = IntSize(800, 400))
        val surface = Surface.makeRasterN32Premul(800, 400)
        val tick = mutableIntStateOf(0)
        var time = 0L
        fun render() {
            while (true) (tasks.poll() ?: break).run()
            time += 16_666_667L
            recomposer.performFrame(time)
            while (true) (tasks.poll() ?: break).run()
            scene.measureAndLayout()
            scene.draw(surface.canvas.asComposeCanvas())
        }

        try {
            scene.setContent {
                val currentTick = tick.intValue
                MaterialTheme {
                    AeroAutoClearFocusHost(modifier = Modifier.fillMaxSize()) {
                        FlowRow {
                            repeat(6) { idx ->
                                AeroTextField(
                                    value = "${currentTick + idx}",
                                    onValueChange = {},
                                    placeholder = "",
                                    typeInOnlyInteger = true,
                                    modifier = Modifier.width(56.dp),
                                )
                            }
                        }
                    }
                }
            }
            repeat(3) { render() }
            repeat(5) {
                tick.intValue++
                render()
            }
        } finally {
            scene.close()
            surface.close()
            recomposer.close()
        }
    }
}
