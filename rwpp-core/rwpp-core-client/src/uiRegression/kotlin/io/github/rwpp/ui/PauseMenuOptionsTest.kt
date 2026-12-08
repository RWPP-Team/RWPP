package io.github.rwpp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.rwpp.game.room.pauseMenuOptions
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PauseMenuOptionsTest {
    @Test
    fun localGameHasBriefingButNoNetworkCommands() {
        val options = pauseMenuOptions(multiplayer = false, host = true, defeated = false, victoryShown = false, replay = false, hasBriefing = true)
        assertFalse(options.chat); assertFalse(options.players); assertFalse(options.returnRoom); assertFalse(options.surrender)
        assertTrue(options.briefing)
    }

    @Test
    fun roomReturnIsHostOnlyAndSurrenderFollowsNativeDefeatAndVictoryFlags() {
        val host = pauseMenuOptions(multiplayer = true, host = true, defeated = false, victoryShown = false, replay = false, hasBriefing = true)
        assertTrue(host.chat); assertTrue(host.players); assertTrue(host.returnRoom); assertTrue(host.surrender)
        assertFalse(host.briefing)
        val client = pauseMenuOptions(multiplayer = true, host = false, defeated = false, victoryShown = false, replay = false, hasBriefing = false)
        assertTrue(client.chat); assertTrue(client.players); assertFalse(client.returnRoom); assertTrue(client.surrender)
        assertFalse(pauseMenuOptions(multiplayer = true, host = false, defeated = true, victoryShown = false, replay = false, hasBriefing = false).surrender)
        assertFalse(pauseMenuOptions(multiplayer = true, host = true, defeated = false, victoryShown = true, replay = false, hasBriefing = false).surrender)
        assertTrue(pauseMenuOptions(multiplayer = false, host = false, defeated = false, victoryShown = false, replay = true, hasBriefing = false).hideInterface)
    }

    @Test
    fun liveMultiplayerCanSaveLocallyAndSinglePlayerCanAlsoLoad() {
        val singlePlayer = pauseMenuOptions(multiplayer = false, host = false, defeated = false, victoryShown = false, replay = false, hasBriefing = false)
        assertTrue(singlePlayer.save)
        assertTrue(singlePlayer.load)
        for (host in listOf(false, true)) {
            val multiplayer = pauseMenuOptions(multiplayer = true, host = host, defeated = false, victoryShown = false, replay = false, hasBriefing = false)
            assertTrue(multiplayer.save)
            assertFalse(multiplayer.load)
        }
        val replay = pauseMenuOptions(multiplayer = false, host = false, defeated = false, victoryShown = false, replay = true, hasBriefing = false)
        assertFalse(replay.save)
        assertFalse(replay.load)
    }

    @Test
    fun onlyCurrentProductionIconAndPopupContentsKeepTheQuantityPanelOpen() {
        val popup = Rect(200f, 100f, 490f, 300f)
        assertFalse(queueDismissesForPoint(Offset(600f, 180f), popup, "tank", "tank"))
        assertFalse(queueDismissesForPoint(Offset(250f, 200f), popup, "tank", null))
        assertTrue(queueDismissesForPoint(Offset(600f, 180f), popup, "tank", "builder"))
        assertTrue(
            queueDismissesForPoint(Offset(600f, 450f), popup, "tank", null),
            "Blank space inside the console must dismiss"
        )
        assertTrue(queueDismissesForPoint(Offset(50f, 550f), popup, "tank", null))
    }

    @Test
    fun canvasDoesNotInvalidateForFreshCallbacksButDoesForVisibleProgress() {
        val first = CommandFrame(title = "Factory", buttons = listOf(CommandButton("Tank", activate = {})))
        val fresh = first.copy(buttons = listOf(CommandButton("Tank", activate = {})))
        assertTrue(sameCommandVisuals(first, fresh))
        assertFalse(sameCommandVisuals(first, fresh.copy(buttons = listOf(CommandButton("Tank", progress = 0.2f)))))
        assertFalse(sameCommandVisuals(first, fresh.copy(buttons = listOf(CommandButton("Tank", queued = 1)))))
        assertFalse(sameCommandVisuals(first, fresh.copy(buttons = listOf(CommandButton("Tank", canAdd = false)))))
    }
}
