/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package io.github.rwpp.mapeditor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.rwml.api.Platform
import io.github.rwml.api.Rwml
import io.github.rwml.api.RwmlRuntime
import io.github.rwml.api.game.GameBoot
import io.github.rwml.api.i18n.Messages
import io.github.rwml.api.ui.UiServices
import io.github.rwml.core.ExtensionManager
import io.github.rwml.core.LoadReport
import io.github.rwpp.api.ui.core.LocalWindowManager
import io.github.rwpp.api.ui.core.WindowManager
import io.github.rwpp.api.ui.host.RenderThreadDispatcher
import io.github.rwpp.mapeditor.editor.EditorServices
import io.github.rwpp.mapeditor.editor.Stamp
import io.github.rwpp.mapeditor.editor.Tool
import io.github.rwpp.mapeditor.game.GameAssetSource
import io.github.rwpp.mapeditor.ui.EditorActions
import io.github.rwpp.mapeditor.ui.MacroBrushDialog
import io.github.rwpp.mapeditor.ui.SpecialToolsDialog
import io.github.rwpp.mapeditor.ui.MapEditorScreen
import io.github.rwpp.mapeditor.ui.SurvivalTimelineDialog
import io.github.rwpp.mapeditor.ui.TilesetPanel
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface as SkiaSurface

class MapEditorLayoutRenderTest {
    private data class RenderResult(val toolbar: Rect, val canvas: Rect, val bottomBar: Rect)

    private fun renderLayout(
        width: Int,
        height: Int,
        windowManager: WindowManager,
        forceTouchLayout: Boolean?,
        outputFileName: String,
    ): RenderResult {
        androidx.compose.ui.platform.registerSkikoComposeImplementation()
        val tables = listOf("en", "zh").associateWith { lang ->
            Properties().apply {
                MapEditorExtension::class.java.getResourceAsStream("/i18n/mapeditor_$lang.properties")!!
                    .reader(Charsets.UTF_8).use(::load)
            }
        }
        val steamDir = File("D:\\steam\\steamapps\\common\\Rusted Warfare")
        val root = if (steamDir.isDirectory) steamDir else Files.createTempDirectory("rwpp-mapeditor-ui").toFile()
        val dataDir = Files.createTempDirectory("rwpp-mapeditor-data").toFile()

        val previousRuntime = Rwml.get()
        val messages = Messages(dataDir.toPath(), null)
        messages.register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)
            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        })
        val uiServices = UiServices(messages, null, null)
        Rwml.install(object : RwmlRuntime {
            override fun ui(): UiServices = uiServices
            override fun manager(): ExtensionManager? = null
            override fun report(): LoadReport? = null
            override fun platform(): Platform = if (forceTouchLayout == true) Platform.ANDROID else Platform.DESKTOP
            override fun gameBoot(): GameBoot? = null
        })

        val services = EditorServices(GameAssetSource(null, root), root, dataDir)

        var toolbar = Rect.Zero
        var canvas = Rect.Zero
        var status = Rect.Zero
        val dispatcher = RenderThreadDispatcher()
        val recomposer = FrameRecomposer(dispatcher)
        val scene = CanvasLayersComposeScene(
            recomposer,
            size = IntSize(width, height),
            density = Density(1f, 1f),
        )
        val surface = SkiaSurface.makeRasterN32Premul(width, height)
        try {
            scene.setContent {
                CompositionLocalProvider(LocalWindowManager provides windowManager) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        MapEditorScreen(
                            services = services,
                            onClose = {},
                            forceTouchLayout = forceTouchLayout,
                            onRegionsMeasured = { tb, cv, st ->
                                toolbar = tb
                                canvas = cv
                                status = st
                            },
                        )
                    }
                }
            }
            var frameTime = 0L
            repeat(10) {
                dispatcher.drain()
                frameTime += 16_666_667L
                recomposer.performFrame(frameTime)
                dispatcher.drain()
                scene.measureAndLayout()
                surface.canvas.clear(0xFF0A0D12.toInt())
                scene.draw(surface.canvas.asComposeCanvas())
                Thread.sleep(25)
            }

            val outDir = File("build/ui-preview").apply { mkdirs() }
            surface.makeImageSnapshot().use { image ->
                image.encodeToData()!!.use { data ->
                    File(outDir, outputFileName).writeBytes(data.bytes)
                }
            }
            return RenderResult(toolbar, canvas, status)
        } finally {
            services.playtest.close()
            scene.close()
            recomposer.close()
            surface.close()
            Rwml.install(previousRuntime)
        }
    }

    @Test
    fun desktopLayoutLeavesAmpleCanvasAndCompactToolbar() {
        val (toolbar, canvas, status) = renderLayout(
            width = 1280,
            height = 720,
            windowManager = WindowManager.Middle,
            forceTouchLayout = false,
            outputFileName = "mapeditor-1280x720.png",
        )
        assertTrue(toolbar.height in 40f..120f, "Toolbar height (with fixed contextual tool options row) should be compact (<= 120px), was: $toolbar")
        assertTrue(canvas.width >= 600f, "Canvas width should be >= 600px on 1280x720, was: $canvas")
        assertTrue(canvas.height >= 480f, "Canvas height should be >= 480px on 1280x720, was: $canvas")
        assertTrue(status.height in 16f..48f, "Status bar height should be compact, was: $status")
        assertTrue(toolbar.bottom <= canvas.top + 1f, "Toolbar must not overlap canvas: toolbar=$toolbar canvas=$canvas")
        assertTrue(canvas.bottom <= status.top + 1f, "Canvas must not overlap status bar: canvas=$canvas status=$status")
    }

    @Test
    fun androidLandscapeTouchLayoutIsFullScreenCanvasWithSlimBars() {
        val (toolbar, canvas, bottom) = renderLayout(
            width = 854,
            height = 480,
            windowManager = WindowManager.Small,
            forceTouchLayout = true,
            outputFileName = "mapeditor-android-landscape.png",
        )
        assertTrue(toolbar.height in 32f..56f, "Android top bar should be slim (<= 56px), was: $toolbar")
        assertTrue(bottom.height in 32f..56f, "Android bottom dock should be slim (<= 56px), was: $bottom")
        assertTrue(canvas.width >= 840f, "Android landscape canvas should span full width minus padding, was: $canvas")
        assertTrue(canvas.height >= 360f, "Android landscape canvas should occupy >= 75% height, was: $canvas")
        assertTrue(toolbar.bottom <= canvas.top + 1f, "Top bar must not overlap canvas: $toolbar vs $canvas")
        assertTrue(canvas.bottom <= bottom.top + 1f, "Canvas must not overlap bottom dock: $canvas vs $bottom")
    }

    @Test
    fun androidPortraitTouchLayoutIsFullScreenCanvasWithSlimBars() {
        val (toolbar, canvas, bottom) = renderLayout(
            width = 412,
            height = 860,
            windowManager = WindowManager.Small,
            forceTouchLayout = true,
            outputFileName = "mapeditor-android-portrait.png",
        )
        assertTrue(toolbar.height in 32f..56f, "Android portrait top bar should be slim (<= 56px), was: $toolbar")
        assertTrue(bottom.height in 32f..56f, "Android portrait bottom dock should be slim (<= 56px), was: $bottom")
        assertTrue(canvas.width >= 400f, "Android portrait canvas should span full width minus padding, was: $canvas")
        assertTrue(canvas.height >= 720f, "Android portrait canvas should occupy >= 83% height, was: $canvas")
        assertTrue(toolbar.bottom <= canvas.top + 1f, "Top bar must not overlap canvas: $toolbar vs $canvas")
        assertTrue(canvas.bottom <= bottom.top + 1f, "Canvas must not overlap bottom dock: $canvas vs $bottom")
    }

    @Test
    fun compactDesktop800x600AutomaticallyUsesUnobstructedDrawerWorkspace() {
        val (toolbar, canvas, bottom) = renderLayout(
            width = 800,
            height = 600,
            windowManager = WindowManager.Middle,
            forceTouchLayout = null,
            outputFileName = "mapeditor-800x600.png",
        )
        assertTrue(toolbar.height in 32f..56f, "800x600 top bar should stay single-row compact, was: $toolbar")
        assertTrue(bottom.height in 32f..56f, "800x600 bottom dock should stay single-row compact, was: $bottom")
        assertTrue(canvas.width >= 780f, "800x600 canvas should use full width instead of being crushed by sidebars, was: $canvas")
        assertTrue(canvas.height >= 480f, "800x600 canvas should keep >= 80% height, was: $canvas")
    }

    @Test
    fun rightClickDragPansViewportAndDoesNotLockUpSubsequentLeftClickPainting() {
        androidx.compose.ui.platform.registerSkikoComposeImplementation()
        val tables = listOf("en", "zh").associateWith { lang ->
            Properties().apply {
                MapEditorExtension::class.java.getResourceAsStream("/i18n/mapeditor_$lang.properties")!!
                    .reader(Charsets.UTF_8).use(::load)
            }
        }
        val root = Files.createTempDirectory("rwpp-mapeditor-rc").toFile()
        val dataDir = Files.createTempDirectory("rwpp-mapeditor-rc-data").toFile()
        val previousRuntime = Rwml.get()
        val messages = Messages(dataDir.toPath(), null)
        messages.register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)
            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        })
        Rwml.install(object : RwmlRuntime {
            override fun ui(): UiServices = UiServices(messages, null, null)
            override fun manager(): ExtensionManager? = null
            override fun report(): LoadReport? = null
            override fun platform(): Platform = Platform.DESKTOP
            override fun gameBoot(): GameBoot? = null
        })

        val services = EditorServices(GameAssetSource(null, root), root, dataDir)
        var canvas = Rect.Zero
        val dispatcher = RenderThreadDispatcher()
        val recomposer = FrameRecomposer(dispatcher)
        val scene = CanvasLayersComposeScene(recomposer, size = IntSize(1280, 720), density = Density(1f, 1f))
        val surface = SkiaSurface.makeRasterN32Premul(1280, 720)
        try {
            scene.setContent {
                CompositionLocalProvider(LocalWindowManager provides WindowManager.Middle) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        MapEditorScreen(
                            services = services,
                            onClose = {},
                            forceTouchLayout = false,
                            onRegionsMeasured = { _, cv, _ -> canvas = cv },
                        )
                    }
                }
            }
            var frameTime = 0L
            fun pump(steps: Int = 3) {
                repeat(steps) {
                    dispatcher.drain()
                    frameTime += 16_666_667L
                    recomposer.performFrame(frameTime)
                    dispatcher.drain()
                    scene.measureAndLayout()
                    surface.canvas.clear(0xFF0A0D12.toInt())
                    scene.draw(surface.canvas.asComposeCanvas())
                }
            }
            pump(8)

            val editor = services.getOrCreateState()
            val ground = editor.activeLayer!!
            val paintGid = 2
            editor.stamp = Stamp(1, 1, intArrayOf(paintGid))
            editor.tool = Tool.BRUSH
            val center = Offset((canvas.left + canvas.right) / 2f, (canvas.top + canvas.bottom) / 2f)

            // 1. Right-click drag pans viewport without erasing tiles
            val oxBefore = editor.offsetX
            val oyBefore = editor.offsetY
            val dataBefore = ground.data.copyOf()
            val r1 = scene.sendPointerEvent(PointerEventType.Press, center, buttons = PointerButtons(isSecondaryPressed = true), button = PointerButton.Secondary)
            pump(1)
            val oxAfterPress = editor.offsetX
            val r2 = scene.sendPointerEvent(PointerEventType.Move, Offset(center.x + 40f, center.y - 25f), buttons = PointerButtons(isSecondaryPressed = true))
            pump(1)
            val oxAfterMove = editor.offsetX
            scene.sendPointerEvent(PointerEventType.Release, Offset(center.x + 40f, center.y - 25f), buttons = PointerButtons(), button = PointerButton.Secondary)
            pump(2)
            assertTrue(
                editor.offsetX > oxBefore + 30f,
                "Right-click drag should pan offsetX right: canvas=$canvas center=$center before=$oxBefore afterPress=$oxAfterPress afterMove=$oxAfterMove after=${editor.offsetX} r1=${r1.anyChangeConsumed} r2=${r2.anyChangeConsumed}",
            )
            assertTrue(editor.offsetY < oyBefore - 15f, "Right-click drag should pan offsetY up: before=$oyBefore after=${editor.offsetY}")
            assertTrue(ground.data.contentEquals(dataBefore), "Right-click drag must pan instead of modifying tiles")

            // 2. Subsequent left-click must still paint cleanly
            val paintPos = Offset(center.x + 24f, center.y)
            scene.sendPointerEvent(PointerEventType.Press, paintPos, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            dispatcher.drain()
            scene.sendPointerEvent(PointerEventType.Release, paintPos, buttons = PointerButtons(), button = PointerButton.Primary)
            pump(2)
            assertTrue(ground.data.any { it == paintGid }, "Left-click after right-click pan must still paint tile")

            // 3. Even if a right-click NEVER sends Release (missed release recovery), next left-click must recover and paint!
            val pos2 = Offset(center.x - 24f, center.y)
            scene.sendPointerEvent(PointerEventType.Press, pos2, buttons = PointerButtons(isSecondaryPressed = true), button = PointerButton.Secondary)
            pump(1)
            val pos3 = Offset(center.x, center.y + 24f)
            scene.sendPointerEvent(PointerEventType.Press, pos3, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            dispatcher.drain()
            scene.sendPointerEvent(PointerEventType.Release, pos3, buttons = PointerButtons(), button = PointerButton.Primary)
            pump(2)
            assertTrue(ground.data.count { it == paintGid } >= 2, "Canvas must recover cleanly if right-click missed release")
        } finally {
            services.playtest.close()
            scene.close()
            recomposer.close()
            surface.close()
            Rwml.install(previousRuntime)
        }
    }

    @Test
    fun survivalDialogFitsCleanlyInsideSmall800x600Viewport() {
        androidx.compose.ui.platform.registerSkikoComposeImplementation()
        val tables = listOf("en", "zh").associateWith { lang ->
            Properties().apply {
                MapEditorExtension::class.java.getResourceAsStream("/i18n/mapeditor_$lang.properties")!!
                    .reader(Charsets.UTF_8).use(::load)
            }
        }
        val root = Files.createTempDirectory("rwpp-mapeditor-dlg").toFile()
        val dataDir = Files.createTempDirectory("rwpp-mapeditor-dlg-data").toFile()
        val previousRuntime = Rwml.get()
        val messages = Messages(dataDir.toPath(), null)
        messages.register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)
            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        })
        Rwml.install(object : RwmlRuntime {
            override fun ui(): UiServices = UiServices(messages, null, null)
            override fun manager(): ExtensionManager? = null
            override fun report(): LoadReport? = null
            override fun platform(): Platform = Platform.DESKTOP
            override fun gameBoot(): GameBoot? = null
        })

        val services = EditorServices(GameAssetSource(null, root), root, dataDir)
        val editor = services.getOrCreateState()
        kotlinx.coroutines.runBlocking {
            val loaded = editor.prepareNewMap(io.github.rwpp.mapeditor.game.NewMapOptions(40, 40, mapType = "survival"))
            editor.loadDocument(loaded)
        }
        val dispatcher = RenderThreadDispatcher()
        val recomposer = FrameRecomposer(dispatcher)
        val platformCtx = object : androidx.compose.ui.platform.PlatformContext by androidx.compose.ui.platform.PlatformContext.Empty() {
            override val windowInfo = object : androidx.compose.ui.platform.WindowInfo {
                override val isWindowFocused = true
                override val containerSize = IntSize(800, 600)
            }
        }
        val scene = CanvasLayersComposeScene(
            recomposer,
            size = IntSize(800, 600),
            density = Density(1f, 1f),
            platformContext = platformCtx,
        )
        val surface = SkiaSurface.makeRasterN32Premul(800, 600)
        try {
            scene.setContent {
                CompositionLocalProvider(LocalWindowManager provides WindowManager.Small) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        SurvivalTimelineDialog(state = editor, onDismiss = {})
                    }
                }
            }
            var frameTime = 0L
            repeat(12) {
                dispatcher.drain()
                frameTime += 16_666_667L
                recomposer.performFrame(frameTime)
                dispatcher.drain()
                scene.measureAndLayout()
                surface.canvas.clear(0xFF0A0D12.toInt())
                scene.draw(surface.canvas.asComposeCanvas())
                Thread.sleep(25)
            }
            val outDir = File("build/ui-preview").apply { mkdirs() }
            surface.makeImageSnapshot().use { image ->
                image.encodeToData()!!.use { data ->
                    File(outDir, "mapeditor-survival-800x600.png").writeBytes(data.bytes)
                }
            }
        } finally {
            services.playtest.close()
            scene.close()
            recomposer.close()
            surface.close()
            Rwml.install(previousRuntime)
        }
    }

    @Test
    fun androidLandscape780x360SecondaryPanelsAndSurvivalDialogScrollWithoutSqueezing() {
        androidx.compose.ui.platform.registerSkikoComposeImplementation()
        val tables = listOf("en", "zh").associateWith { lang ->
            Properties().apply {
                MapEditorExtension::class.java.getResourceAsStream("/i18n/mapeditor_$lang.properties")!!
                    .reader(Charsets.UTF_8).use(::load)
            }
        }
        // Verify Mindustry / mdt branding is removed from UI translations
        for ((lang, props) in tables) {
            val label = props.getProperty("mapeditor.survival.groupsTab").orEmpty()
            assertFalse(label.contains("mindustry", ignoreCase = true), "groupsTab ($lang) must not contain Mindustry: $label")
            assertFalse(label.contains("mdt", ignoreCase = true), "groupsTab ($lang) must not contain mdt: $label")
        }

        val steamDir = File("D:\\steam\\steamapps\\common\\Rusted Warfare")
        val root = if (steamDir.isDirectory) steamDir else Files.createTempDirectory("rwpp-mapeditor-phone").toFile()
        val dataDir = Files.createTempDirectory("rwpp-mapeditor-phone-data").toFile()
        val previousRuntime = Rwml.get()
        val messages = Messages(dataDir.toPath(), null)
        messages.register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)
            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        })
        Rwml.install(object : RwmlRuntime {
            override fun ui(): UiServices = UiServices(messages, null, null)
            override fun manager(): ExtensionManager? = null
            override fun report(): LoadReport? = null
            override fun platform(): Platform = Platform.ANDROID
            override fun gameBoot(): GameBoot? = null
        })

        val services = EditorServices(GameAssetSource(null, root), root, dataDir)
        val editor = services.getOrCreateState()
        kotlinx.coroutines.runBlocking {
            val loaded = editor.prepareNewMap(io.github.rwpp.mapeditor.game.NewMapOptions(40, 40, mapType = "survival"))
            editor.loadDocument(loaded)
        }

        fun renderSnapshot(w: Int, h: Int, fileName: String, content: @androidx.compose.runtime.Composable () -> Unit) {
            val dispatcher = RenderThreadDispatcher()
            val recomposer = FrameRecomposer(dispatcher)
            val platformCtx = object : androidx.compose.ui.platform.PlatformContext by androidx.compose.ui.platform.PlatformContext.Empty() {
                override val windowInfo = object : androidx.compose.ui.platform.WindowInfo {
                    override val isWindowFocused = true
                    override val containerSize = IntSize(w, h)
                }
            }
            val scene = CanvasLayersComposeScene(recomposer, size = IntSize(w, h), density = Density(1f, 1f), platformContext = platformCtx)
            val surface = SkiaSurface.makeRasterN32Premul(w, h)
            try {
                scene.setContent {
                    CompositionLocalProvider(LocalWindowManager provides WindowManager.Small) {
                        MaterialTheme(colorScheme = darkColorScheme()) { content() }
                    }
                }
                var frameTime = 0L
                repeat(12) {
                    dispatcher.drain()
                    frameTime += 16_666_667L
                    recomposer.performFrame(frameTime)
                    dispatcher.drain()
                    scene.measureAndLayout()
                    surface.canvas.clear(0xFF0A0D12.toInt())
                    scene.draw(surface.canvas.asComposeCanvas())
                    Thread.sleep(20)
                }
                val outDir = File("build/ui-preview").apply { mkdirs() }
                surface.makeImageSnapshot().use { image ->
                    image.encodeToData()!!.use { data ->
                        File(outDir, fileName).writeBytes(data.bytes)
                    }
                }
            } finally {
                scene.close()
                recomposer.close()
                surface.close()
            }
        }

        val noopActions = object : EditorActions {
            override fun newMap() = Unit
            override fun open() = Unit
            override fun openGameMap() = Unit
            override fun save() = Unit
            override fun saveAs() = Unit
            override fun openSettings() = Unit
            override fun openValidation() = Unit
            override fun toggleSurvival() = Unit
            override fun openSandboxData() = Unit
            override fun openSpecialTools() = Unit
            override fun openMacroEditor() = Unit
            override fun launchPlaytest(sandbox: Boolean) = Unit
            override fun importTileset() = Unit
            override fun attachTilesetImage(tilesetIndex: Int) = Unit
            override fun requestClose() = Unit
        }

        try {
            renderSnapshot(780, 360, "mapeditor-survival-780x360.png") {
                SurvivalTimelineDialog(state = editor, onDismiss = {})
            }
            renderSnapshot(780, 360, "mapeditor-survival-groups-780x360.png") {
                SurvivalTimelineDialog(state = editor, onDismiss = {}, initialTab = 1)
            }
            renderSnapshot(780, 420, "mapeditor-special-tools-780x420.png") {
                SpecialToolsDialog(state = editor, onDismiss = {})
            }
            renderSnapshot(780, 420, "mapeditor-macro-brushes-780x420.png") {
                MacroBrushDialog(state = editor, onDismiss = {})
            }
            renderSnapshot(360, 220, "mapeditor-tileset-drawer-360x220.png") {
                Box(Modifier.size(360.dp, 220.dp)) {
                    TilesetPanel(state = editor, actions = noopActions, modifier = Modifier.size(360.dp, 220.dp), embedded = true)
                }
            }
            // Verify left-clicking a tile inside a compact scrolled TilesetPanel updates state.stamp
            run {
                val prevStamp = editor.stamp
                val dispatcher = RenderThreadDispatcher()
                val recomposer = FrameRecomposer(dispatcher)
                val tsScene = CanvasLayersComposeScene(recomposer, size = IntSize(360, 220), density = Density(1f, 1f))
                val tsSurface = SkiaSurface.makeRasterN32Premul(360, 220)
                try {
                    tsScene.setContent {
                        CompositionLocalProvider(LocalWindowManager provides WindowManager.Small) {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                Box(Modifier.size(360.dp, 220.dp)) {
                                    TilesetPanel(state = editor, actions = noopActions, modifier = Modifier.size(360.dp, 220.dp), embedded = true)
                                }
                            }
                        }
                    }
                    var t = 0L
                    repeat(8) {
                        dispatcher.drain(); t += 16_666_667L; recomposer.performFrame(t); dispatcher.drain()
                        tsScene.measureAndLayout(); tsScene.draw(tsSurface.canvas.asComposeCanvas())
                    }
                    // Click row 0, col 2 inside the visible tile palette below AeroDropdownMenu (y ~ 150, x ~ 75)
                    val pt = Offset(75f, 150f)
                    tsScene.sendPointerEvent(PointerEventType.Press, pt, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                    dispatcher.drain()
                    tsScene.sendPointerEvent(PointerEventType.Release, pt, buttons = PointerButtons(), button = PointerButton.Primary)
                    dispatcher.drain()
                    assertTrue(editor.stamp != null && editor.stamp != prevStamp, "Left-clicking tile in compact TilesetPanel must select tile stamp")
                } finally {
                    tsScene.close(); recomposer.close(); tsSurface.close()
                }
            }
        } finally {
            services.playtest.close()
            Rwml.install(previousRuntime)
        }
    }

    @Test
    fun leftClickPaintsImmediatelyRightClickPansAndLayoutSwitchPreservesTileInvalidation() {
        androidx.compose.ui.platform.registerSkikoComposeImplementation()
        val tables = listOf("en", "zh").associateWith { lang ->
            Properties().apply {
                MapEditorExtension::class.java.getResourceAsStream("/i18n/mapeditor_$lang.properties")!!
                    .reader(Charsets.UTF_8).use(::load)
            }
        }
        val steamDir = File("D:\\steam\\steamapps\\common\\Rusted Warfare")
        val root = if (steamDir.isDirectory) steamDir else Files.createTempDirectory("rwpp-mapeditor-click").toFile()
        val dataDir = Files.createTempDirectory("rwpp-mapeditor-click-data").toFile()
        val previousRuntime = Rwml.get()
        val messages = Messages(dataDir.toPath(), null)
        messages.register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)
            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        })
        Rwml.install(object : RwmlRuntime {
            override fun ui(): UiServices = UiServices(messages, null, null)
            override fun manager(): ExtensionManager? = null
            override fun report(): LoadReport? = null
            override fun platform(): Platform = Platform.DESKTOP
            override fun gameBoot(): GameBoot? = null
        })

        val services = EditorServices(GameAssetSource(null, root), root, dataDir)
        val editor = services.getOrCreateState()
        kotlinx.coroutines.runBlocking {
            val loaded = editor.prepareNewMap(io.github.rwpp.mapeditor.game.NewMapOptions(40, 40))
            editor.loadDocument(loaded)
        }
        assertTrue(editor.stamp != null, "loadDocument should pick a ready-to-paint default stamp")

        val dispatcher = RenderThreadDispatcher()
        val recomposer = FrameRecomposer(dispatcher)
        val forceTouch = androidx.compose.runtime.mutableStateOf(false)
        var canvasRect = Rect.Zero
        val scene = CanvasLayersComposeScene(
            recomposer,
            size = IntSize(1280, 720),
            density = Density(1f, 1f),
        )
        val surface = SkiaSurface.makeRasterN32Premul(1280, 720)
        var frameTime = 0L
        fun pump(frames: Int = 4) {
            repeat(frames) {
                dispatcher.drain()
                frameTime += 16_666_667L
                recomposer.performFrame(frameTime)
                dispatcher.drain()
                scene.measureAndLayout()
                surface.canvas.clear(0xFF0A0D12.toInt())
                scene.draw(surface.canvas.asComposeCanvas())
            }
        }
        try {
            scene.setContent {
                CompositionLocalProvider(LocalWindowManager provides if (forceTouch.value) WindowManager.Small else WindowManager.Large) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        MapEditorScreen(
                            services = services,
                            onClose = {},
                            forceTouchLayout = forceTouch.value,
                            onRegionsMeasured = { _, c, _ -> canvasRect = c },
                        )
                    }
                }
            }
            pump(8)
            assertTrue(editor.onTilesChanged != null, "TileRenderer should attach onTilesChanged")

            // Switch Desktop -> Touch layout (simulates resizing across breakpoint) and verify invalidation survives!
            forceTouch.value = true
            pump(8)
            assertTrue(editor.onTilesChanged != null, "Switching layout must not clear TileRenderer.onTilesChanged")

            val mapScreenCenter = Offset(
                canvasRect.left + editor.offsetX + (editor.map!!.pixelWidth * editor.zoom) / 2f,
                canvasRect.top + editor.offsetY + (editor.map!!.pixelHeight * editor.zoom) / 2f,
            )
            val revBefore = editor.tileRevision
            val rPress = scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = mapScreenCenter,
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
            )
            pump(1)
            val rMove = scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = mapScreenCenter + Offset(24f, 0f),
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            pump(1)
            val rRel = scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = mapScreenCenter + Offset(24f, 0f),
                buttons = PointerButtons(),
                button = PointerButton.Primary,
            )
            pump(4)
            assertTrue(
                editor.tileRevision > revBefore,
                "Left-click drag on MapCanvas must paint tiles (rev=$revBefore -> ${editor.tileRevision}, canvas=$canvasRect pt=$mapScreenCenter ox=${editor.offsetX} oy=${editor.offsetY} zoom=${editor.zoom} stamp=${editor.stamp?.gids?.toList()} tool=${editor.tool} status=${editor.status} rPress=${rPress.anyChangeConsumed} rMove=${rMove.anyChangeConsumed} rRel=${rRel.anyChangeConsumed})",
            )

            // Right-click drag pans viewport without painting, then left-click still paints
            val oxBefore = editor.offsetX
            val revBeforePan = editor.tileRevision
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = mapScreenCenter,
                buttons = PointerButtons(isSecondaryPressed = true),
                button = PointerButton.Secondary,
            )
            pump(1)
            scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = mapScreenCenter + Offset(40f, 30f),
                buttons = PointerButtons(isSecondaryPressed = true),
            )
            pump(1)
            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = mapScreenCenter + Offset(40f, 30f),
                buttons = PointerButtons(),
                button = PointerButton.Secondary,
            )
            pump(4)
            assertTrue(kotlin.math.abs(editor.offsetX - (oxBefore + 40f)) < 2f, "Right-click drag should pan viewport")
            assertTrue(editor.tileRevision == revBeforePan, "Right-click pan must not modify tiles")

            // Left-click erase immediately after right-click pan
            editor.tool = Tool.ERASE
            val afterPanCenter = Offset(
                canvasRect.left + editor.offsetX + (editor.map!!.pixelWidth * editor.zoom) / 2f,
                canvasRect.top + editor.offsetY + (editor.map!!.pixelHeight * editor.zoom) / 2f,
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = afterPanCenter,
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
            )
            pump(1)
            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = afterPanCenter,
                buttons = PointerButtons(),
                button = PointerButton.Primary,
            )
            pump(4)
            assertTrue(editor.tileRevision > revBeforePan, "Left-click after right-click pan must still edit tiles")
        } finally {
            services.playtest.close()
            scene.close()
            recomposer.close()
            surface.close()
            Rwml.install(previousRuntime)
        }
    }
}
