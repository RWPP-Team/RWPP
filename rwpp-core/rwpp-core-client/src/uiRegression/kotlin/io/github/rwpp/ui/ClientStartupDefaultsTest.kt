package io.github.rwpp.ui

import androidx.compose.runtime.Composable
import io.github.rwpp.config.HudComponentData
import io.github.rwpp.config.HudComponentDataList
import io.github.rwpp.config.Settings
import io.github.rwpp.logic.hud.initializeDefaultHud
import io.github.rwpp.logic.hud.REPLAY_CONTROLS_HUD_ID
import io.github.rwpp.api.ui.navigation.Screen
import io.github.rwpp.api.ui.navigation.ScreenNavigator
import io.github.rwpp.sound.Sounds
import org.koin.dsl.koinApplication
import kotlin.test.*

class ClientStartupDefaultsTest {
    private val defaultHudIds = listOf("hud_console_vertical", "telemetry", "chat", "events", "observer_statistics", REPLAY_CONTROLS_HUD_ID)

    @Test
    fun replayControlsAreSeededOnceAtTheirPreviousPosition() {
        val layout = HudComponentDataList(defaultsInitialized = true, modeDefaultsInitialized = true)
        initializeDefaultHud(layout)
        val controls = layout.hudComponentDataList.single { it.id == REPLAY_CONTROLS_HUD_ID }
        assertEquals(8f, controls.xDp)
        assertEquals(52f, controls.yDp)
        layout.hudComponentDataList.remove(controls)
        initializeDefaultHud(layout)
        assertTrue(layout.hudComponentDataList.none { it.id == REPLAY_CONTROLS_HUD_ID })
    }

    @Test
    fun emptyLegacyHudGetsUsableAeroControlsOnce() {
        val settings = Settings(hideOriginalHud = false)
        val layout = HudComponentDataList()
        initializeDefaultHud(layout)
        assertFalse(settings.hideOriginalHud, "A stored native-HUD choice must survive even an empty legacy layout")
        assertEquals(defaultHudIds, layout.hudComponentDataList.map { it.id })
        assertTrue(layout.hudComponentDataList.single { it.id == "telemetry" }.dockToConsole)
        settings.hideOriginalHud = false
        layout.hudComponentDataList.clear()
        initializeDefaultHud(layout)
        assertFalse(settings.hideOriginalHud, "A later explicit native HUD choice must survive")
        assertTrue(layout.hudComponentDataList.isEmpty())
    }

    @Test
    fun customHudLayoutIsPreserved() {
        val component = HudComponentData("telemetry", 42f, 18f)
        val layout = HudComponentDataList(mutableListOf(component))
        val settings = Settings(hideOriginalHud = false)
        initializeDefaultHud(layout)
        assertEquals(listOf(component), layout.hudComponentDataList.filterNot { it.id == REPLAY_CONTROLS_HUD_ID })
        assertFalse(settings.hideOriginalHud)
    }

    @Test
    fun previousConsoleKeepsItsSavedPanelList() {
        val console = HudComponentData("hud_console_vertical", 0f, 0f)
        val layout = HudComponentDataList(mutableListOf(console), defaultsInitialized = true)
        initializeDefaultHud(layout)
        initializeDefaultHud(layout)
        assertSame(console, layout.hudComponentDataList.single { it.id != REPLAY_CONTROLS_HUD_ID })
    }

    @Test
    fun consoleAndStatusDefaultGetsMessagesAndObserverOnce() {
        val console = HudComponentData("hud_console_vertical", 0f, 0f, relativeX = 1f, relativeY = 0f)
        val status = HudComponentData("telemetry", 0f, 0f, relativeX = 1f, relativeY = 0f, dockToConsole = true)
        val layout = HudComponentDataList(mutableListOf(console, status), defaultsInitialized = true)
        initializeDefaultHud(layout)
        initializeDefaultHud(layout)
        assertEquals(defaultHudIds, layout.hudComponentDataList.map { it.id })
        assertSame(console, layout.hudComponentDataList[0])
        assertSame(status, layout.hudComponentDataList[1])

        layout.hudComponentDataList.retainAll { it.id == "hud_console_vertical" || it.id == "telemetry" }
        initializeDefaultHud(layout)
        assertEquals(listOf(console, status), layout.hudComponentDataList)

        val custom = HudComponentDataList(mutableListOf(console.copy(relativeY = 0.2f), status), defaultsInitialized = true)
        initializeDefaultHud(custom)
        assertEquals(listOf("hud_console_vertical", "telemetry", REPLAY_CONTROLS_HUD_ID), custom.hudComponentDataList.map { it.id })
    }

    @Test
    fun messageHudDefaultGetsObserverAndKeepsSavedModePanels() {
        val special = HudComponentData("sandbox_editor", 28f, 90f)
        val stock = mutableListOf(
            HudComponentData("hud_console_vertical", 0f, 0f, relativeX = 1f, relativeY = 0f),
            HudComponentData("telemetry", 0f, 0f, relativeX = 1f, relativeY = 0f, dockToConsole = true),
            HudComponentData("chat", 0f, 0f, relativeX = 0.02f, relativeY = 0.28f),
            HudComponentData("events", 0f, 0f, relativeX = 0.5f, relativeY = 0.10f),
            special,
        )
        val layout = HudComponentDataList(stock, defaultsInitialized = true, messageDefaultsInitialized = true)
        initializeDefaultHud(layout)
        initializeDefaultHud(layout)
        assertEquals((defaultHudIds + "sandbox_editor").sorted(), layout.hudComponentDataList.map { it.id }.sorted())
        assertSame(special, layout.hudComponentDataList.single { it.id == special.id })
        layout.hudComponentDataList.removeAll { it.id == "observer_statistics" }
        initializeDefaultHud(layout)
        assertTrue(layout.hudComponentDataList.none { it.id == "observer_statistics" })
    }

    @Test
    fun upgradingStockLayoutUsesNewDefaultsAndKeepsCustomizedLayouts() {
        val oldComponents = listOf(
            "hud_console_vertical" to (1f to 0f),
            "telemetry" to (0.06f to 0.01f),
            "chat" to (0.02f to 0.28f),
            "events" to (0.5f to 0.10f),
            "quick_selection" to (0.02f to 0.98f),
            "unit_groups" to (0.48f to 0.98f),
            "observer_statistics" to (0.70f to 0.16f),
        ).map { (id, anchor) -> HudComponentData(id, 0f, 0f, relativeX = anchor.first, relativeY = anchor.second) }
        val stock = HudComponentDataList(oldComponents.map { it.copy() }.toMutableList(), defaultsInitialized = true)
        initializeDefaultHud(stock)
        assertEquals(defaultHudIds, stock.hudComponentDataList.map { it.id })
        assertTrue(stock.hudComponentDataList.single { it.id == "telemetry" }.dockToConsole)

        val customized = HudComponentDataList(oldComponents.toMutableList(), defaultsInitialized = true)
        customized.hudComponentDataList.first { it.id == "chat" }.scale = 1.25f
        initializeDefaultHud(customized)
        assertEquals(oldComponents, customized.hudComponentDataList.filterNot { it.id == REPLAY_CONTROLS_HUD_ID })
    }

    private class TestScreen : Screen {
        @Composable
        override fun Content() = Unit
    }

    @Test
    fun gameOnlyWindowReturnsToANonemptyMenuStack() {
        val app = koinApplication {}
        try {
            val menu = TestScreen()
            val navigator = ScreenNavigator(
                TestScreen(),
                app.koin.createScope("navigation-test", org.koin.core.qualifier.named("navigation-test"))
            )
            navigator.removeFrom(0, menu)
            assertSame(menu, navigator.current)
            assertEquals(1, navigator.backStack.size)
            assertFalse(navigator.pop())
            navigator.push(TestScreen())
            navigator.removeFrom(1, TestScreen())
            assertSame(menu, navigator.current)
        } finally {
            app.close()
        }
    }

    @Test
    fun buttonsHaveStableSoundHandlesBeforeEngineEvents() {
        assertNotNull(Sounds.select)
        assertSame(Sounds.select, Sounds.select)
        assertNotSame(Sounds.hover, Sounds.select)
        assertNotNull(Sounds.closePopup)
    }
}
