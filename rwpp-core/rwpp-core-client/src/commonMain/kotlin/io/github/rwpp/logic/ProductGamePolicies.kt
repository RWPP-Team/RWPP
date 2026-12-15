/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic

import com.corrodinggames.rts.game.units.buildings.FactoryInterface
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.utility.FastArrayList
import io.github.rwpp.RwppExtensionRuntime
import io.github.rwpp.api.Initialization
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.EventPriority
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.*
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.chat.shouldClearChatAfterGameQuit
import io.github.rwpp.game.hud.OverflowProductionQueue
import io.github.rwpp.ui.UI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.core.annotation.Single

/** RWPP policy registered against shared native hooks once, for both hosts. */
@Single(binds = [Initialization::class])
class ProductGamePolicies(
    private val settings: Settings,
) : Initialization {
    private val commandUnits by lazy {
        CommandControllerCommand::class.java.getDeclaredField("units").apply { isAccessible = true }
    }

    override fun init() {
        val owner = EventOwner(RwppExtensionRuntime.extensionContext)
        val rulesFeedback = GameScope.launch(Dispatchers.Main) {
            val room = appKoin.get<Game>().gameRoom
            val defaults = RwppRoomRules()
            var last = defaults
            room.rwppOptions.collect { options ->
                val rules = options.rules
                if (options.exclusive && !room.isHost && rules != last) {
                    val fields = roomRuleSummary(rules)
                    val message = if (fields.isEmpty()) readI18n("rwpp.multiplayer.room.rulesReset")
                    else readI18n("rwpp.multiplayer.room.rulesActive", fields.joinToString(" · "))
                    UI.onReceiveChatMessage("", message, -1)
                    val network = GameEngine.getInstance()?.networkEngine
                    if (network?.gameStarted == true) NetworkEngine.showGameMessage(null, message)
                }
                last = if (options.exclusive) rules else defaults
            }
        }
        owner.own(AutoCloseable { rulesFeedback.cancel() })
        GlobalEventChannel.filter(LocalCommandTransportEvent::class).subscribeAlways(owner) {
            OverflowProductionQueue.onTransport(it)
        }
        GlobalEventChannel.filter(ReloadModEvent::class).subscribeAlways(owner) {
            // Pending recipes may refer to textures disposed by the native mod loader.
            io.github.rwpp.graphics.ActionImages.clear()
        }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) {
            // The connection is gone; flush waiting orders now so a later rejoin can restore them.
            OverflowProductionQueue.persistForDisconnect()
            io.github.rwpp.ui.ChatMute.clear()
            UI.clearChatMessages()
        }
        // A reconnect resync replaces the map and every unit; waiting orders are re-bound after
        // the authoritative snapshot lands. A map reload covers the leave-and-rejoin flow.
        GlobalEventChannel.filter(PersistenceLoadedEvent::class).subscribeAlways(owner) { event ->
            if (event.request.reason == PersistenceReason.NETWORK_SNAPSHOT) {
                OverflowProductionQueue.scheduleRestore()
            }
        }
        GlobalEventChannel.filter(MapLoadEvent::class).subscribeAlways(owner) { event ->
            if (event.phase == MapLoadPhase.LOADED) OverflowProductionQueue.scheduleRestore()
        }
        GlobalEventChannel.filter(QuitGameEvent::class).subscribeAlways(owner) {
            val network = runCatching { GameEngine.getInstance().networkEngine }
                .getOrNull()
            if (network == null || shouldClearChatAfterGameQuit(
                    networked = network.networked,
                    singlePlayerServer = network.singlePlayerServer,
                    gameStarted = network.gameStarted,
                )
            ) {
                UI.clearChatMessages()
            }
        }
        GlobalEventChannel.filter(ChatMessageEvent::class)
            .subscribeAlways(owner, priority = EventPriority.HIGH) { chat ->
                if (chat.origin == ChatOrigin.RECEIVE) {
                    val players = appKoin.get<Game>().gameRoom.getPlayers()
                    if (io.github.rwpp.ui.ChatMute.filters(chat, players)) chat.cancel()
                }
            }
        // allPathsReady() runs only while a locally created command waits in
        // networkPendingCommands, before that command is serialised. The sorted order therefore
        // travels inside the command packet; receivers never re-sort it. CommandControllerCommand
        // is shared with the native HUD, so the policy must not touch received commands.
        GlobalEventChannel.filter(CommandPathsReadyEvent::class).subscribeAlways(owner) { event ->
            val command = event.command
            if (!settings.enhancedReinforceTroops || command.actionId.id == "-1") return@subscribeAlways
            val units = commandUnits.get(command) as? FastArrayList ?: return@subscribeAlways
            if (units.size < 2) return@subscribeAlways
            // Factories with deferred orders are already loaded even when their native queue is
            // short; include those orders so new production does not pile onto the same factory.
            val sorted = units.sortedBy { raw ->
                val unit = raw as? GameUnit
                ((unit as? FactoryInterface)?.queuedItems?.size ?: 0) +
                        (unit?.let(OverflowProductionQueue::pendingCountForFactory) ?: 0)
            }
            commandUnits.set(command, FastArrayList(sorted))
        }
        GlobalEventChannel.filter(ChatMessageEvent::class)
            .subscribeAlways(owner, priority = EventPriority.MONITOR) { chat ->
                if (chat.origin != ChatOrigin.RECEIVE || chat.isCancelled) return@subscribeAlways
                val sender = chat.sender
                val message = chat.message
                val color = chat.color
                val transcriptGeneration = UI.currentChatTranscriptGeneration
                GameScope.launch(Dispatchers.Main) {
                    UI.onReceiveChatMessage(sender, message, color, transcriptGeneration)
                }
            }
    }
}

private fun roomRuleSummary(rules: RwppRoomRules): List<String> = buildList {
    if (rules.gameSpeed != 1f) add(readI18n("rwpp.multiplayer.room.ruleSpeed", rules.gameSpeed))
    if (rules.recyclingDisabled) add(readI18n("rwpp.multiplayer.room.disableRecycling"))
    else if (rules.recyclingDisabledUnits.isNotEmpty()) {
        add(readI18n("rwpp.multiplayer.room.ruleRecyclingUnits", summarizeUnitIds(rules.recyclingDisabledUnits)))
    }
    if (rules.holdFireDisabled) add(readI18n("rwpp.multiplayer.room.disableHoldFire"))
    if (rules.surrenderDisabled) add(readI18n("rwpp.multiplayer.room.disableSurrender"))
    if (rules.bannedUnits.isNotEmpty()) add(readI18n("rwpp.multiplayer.room.ruleBannedUnits", summarizeUnitIds(rules.bannedUnits)))
}

private fun summarizeUnitIds(units: Set<String>): String = units.sorted().take(12).joinToString(", ") +
    if (units.size > 12) " (+${units.size - 12})" else ""
