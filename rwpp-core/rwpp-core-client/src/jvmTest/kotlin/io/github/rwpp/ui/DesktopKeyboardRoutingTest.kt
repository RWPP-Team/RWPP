package io.github.rwpp.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import io.github.rwpp.api.ui.host.desktopComposeKeyEvent
import io.github.rwpp.api.ui.host.routeDesktopKeyboardInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopKeyboardRoutingTest {
    private val gameplayKeys = listOf(
        Key.Spacebar, Key.Tab, Key.Enter, Key.NumPadEnter,
        Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
        Key.MoveHome, Key.MoveEnd, Key.PageUp, Key.PageDown, Key.Insert, Key.Delete, Key.Backspace,
        Key.A, Key.M, Key.O, Key.C, Key.Zero, Key.One, Key.F1, Key.F8,
        Key.ShiftLeft, Key.CtrlLeft, Key.AltLeft, Key.Unknown,
    )

    @Test
    fun clickedHudControlsNeverSeeGameplayKeysOrTheirReleases() {
        var sceneCalls = 0
        var gameCalls = 0
        for (key in gameplayKeys) {
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                for (shift in listOf(false, true)) {
                    assertFalse(routeDesktopKeyboardInput(
                        event = desktopComposeKeyEvent(key, type, '\u0000', shift = shift),
                        gameInputBlocked = false,
                        textInputActive = false,
                        nativeOverlayHotkeysAllowed = true,
                        backKeyRoutable = false,
                        // Model a focused button/slider which would consume the event if called.
                        dispatchToScene = { sceneCalls++; true },
                        dispatchBack = { error("A gameplay key must not invoke Back") },
                        broadcastToGame = { gameCalls++ },
                    ), "Gameplay must keep $key / $type / shift=$shift")
                }
            }
        }
        assertEquals(0, sceneCalls, "The scene must never see reserved keys, even if it would return false")
        assertEquals(gameplayKeys.size * 4, gameCalls)
    }

    @Test
    fun activeTextInputKeepsTypingAndEditingKeysWithoutLeakingUnhandledHotkeys() {
        for (fromGame in listOf(false, true)) {
            var sceneCalls = 0
            var gameCalls = 0
            for (key in gameplayKeys) {
                assertTrue(routeDesktopKeyboardInput(
                    event = desktopComposeKeyEvent(key, KeyEventType.KeyDown, '\u0000'),
                    gameInputBlocked = false,
                    textInputActive = true,
                    nativeOverlayHotkeysAllowed = true,
                    backKeyRoutable = false,
                    forwardToGame = fromGame,
                    dispatchToScene = { sceneCalls++; false },
                    dispatchBack = { false },
                    broadcastToGame = { gameCalls++ },
                ))
            }
            assertEquals(gameplayKeys.size, sceneCalls)
            assertEquals(0, gameCalls, "An unhandled key in chat must not become a game hotkey")
        }
    }

    @Test
    fun menuAndBindingCaptureStillOwnTheirKeyboard() {
        var sceneCalls = 0
        var gameCalls = 0
        for (key in gameplayKeys) {
            assertTrue(routeDesktopKeyboardInput(
                event = desktopComposeKeyEvent(key, KeyEventType.KeyDown, '\u0000'),
                gameInputBlocked = true,
                textInputActive = false,
                nativeOverlayHotkeysAllowed = false,
                backKeyRoutable = false,
                dispatchToScene = { sceneCalls++; true },
                dispatchBack = { false },
                broadcastToGame = { gameCalls++ },
            ))
        }
        assertEquals(gameplayKeys.size, sceneCalls)
        assertEquals(0, gameCalls)
    }

    @Test
    fun staleAwtInputSessionCannotActivateButtonsOrDispatchBack() {
        for (key in gameplayKeys + Key.Escape) {
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                assertFalse(routeDesktopKeyboardInput(
                    event = desktopComposeKeyEvent(key, type, '\u0000'),
                    gameInputBlocked = true,
                    textInputActive = false,
                    nativeOverlayHotkeysAllowed = false,
                    backKeyRoutable = true,
                    forwardToGame = false,
                    dispatchToScene = { error("Retired IME event reached Compose") },
                    dispatchBack = { error("Retired IME event invoked Back") },
                    broadcastToGame = { error("IME must not introduce another native hotkey source") },
                ))
            }
        }
    }

    @Test
    fun escapeRetainsSceneBackAndGameplayPriority() {
        var backs = 0
        var gameCalls = 0
        for (sceneConsumes in listOf(true, false)) {
            val consumed = routeDesktopKeyboardInput(
                event = desktopComposeKeyEvent(Key.Escape, KeyEventType.KeyDown, '\u001b'),
                gameInputBlocked = false,
                textInputActive = false,
                nativeOverlayHotkeysAllowed = true,
                backKeyRoutable = false,
                dispatchToScene = { sceneConsumes },
                dispatchBack = { backs++; false },
                broadcastToGame = { gameCalls++ },
            )
            assertEquals(sceneConsumes, consumed)
        }
        assertEquals(1, backs)
        assertEquals(1, gameCalls)
    }
}
