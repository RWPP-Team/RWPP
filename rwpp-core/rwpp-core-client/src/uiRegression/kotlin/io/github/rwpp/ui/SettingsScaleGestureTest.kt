@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package io.github.rwpp.ui
import io.github.rwpp.api.ui.host.RenderThreadDispatcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.ui.aero.AeroScaledContainer
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsScaleGestureTest : DesktopComposeGraphicsTest() {
    @Test
    fun dragSurvivesRecompositionAndAppliesGlobalScaleOnRelease() {
        val dispatcher = RenderThreadDispatcher()
        val recomposer = FrameRecomposer(dispatcher)
        val scene = CanvasLayersComposeScene(recomposer, size = IntSize(520, 180))
        val surface = Surface.makeRasterN32Premul(520, 180)
        var applied by mutableFloatStateOf(1f)
        val changes = mutableListOf<Float>()
        var time = 0L
        fun render() {
            repeat(2) {
                dispatcher.drain()
                time += 16_666_667L
                recomposer.performFrame(time)
                dispatcher.drain()
                scene.measureAndLayout()
                scene.draw(surface.canvas.asComposeCanvas())
            }
        }
        try {
            scene.setContent {
                MaterialTheme {
                    AeroScaledContainer(userScale = applied) {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.width(460.dp)) {
                                GlobalUiScaleSetting("Scale", applied) {
                                    applied = it
                                    changes += it
                                }
                            }
                        }
                    }
                }
            }
            render()
            val start = Offset(260f, 20f)
            scene.sendPointerEvent(PointerEventType.Move, start)
            scene.sendPointerEvent(PointerEventType.Press, start, button = PointerButton.Primary)
            for (x in listOf(295f, 360f, 475f)) {
                scene.sendPointerEvent(PointerEventType.Move, Offset(x, 20f))
                render()
                assertTrue(changes.isEmpty(), "The root density must stay constant mid-drag")
            }
            scene.sendPointerEvent(PointerEventType.Release, Offset(475f, 20f), button = PointerButton.Primary)
            render()
            assertEquals(listOf(2f), changes)
        } finally {
            scene.close()
            recomposer.close()
            surface.close()
        }
    }
}
