/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

import io.github.rwml.api.Extension
import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwml.api.i18n.Messages
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.StartGameEvent
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.PlayerLeaveEvent
import io.github.rwpp.api.event.events.PlayerJoinEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.mode.GameMode
import io.github.rwpp.api.game.mode.GameModeContext
import io.github.rwpp.api.game.mode.GameModes
import io.github.rwpp.api.logging.logger
import java.util.Locale
import java.util.Properties

private val log = logger()

/** Shared lifecycle holder so the room mode can attach the same endpoint the extension owns. */
internal object DiplomacyBootstrap {
    fun start() {
        DiplomacyRuntime.endMatch()
        val game = appKoin.get<Game>()
        val room = game.gameRoom
        if (!room.rwppOptions.value.exclusive || !room.rwppOptions.value.rules.diplomacyEnabled || game.state.replay) return
        val network = com.corrodinggames.rts.gameFramework.GameEngine.getInstance().networkEngine
        if (!network.networked || network.isServer) {
            DiplomacyRuntime.Host(game).also {
                DiplomacyRuntime.setHost(it)
                it.rulesChanged()
                it.refreshTerritory(force = true)
            }
        } else DiplomacyRuntime.Client(game).also {
            DiplomacyRuntime.setClient(it)
            it.requestSync()
        }
    }
}

class DiplomacyExtension : Extension {
    override fun onLoad(context: ExtensionContext) {
        val owner = EventOwner(context)
        val tables = listOf("en", "zh").associateWith { language ->
            Properties().apply {
                checkNotNull(javaClassResource(language)).use { load(it) }
            }
        }
        owner.own(Rwml.get().ui().messages().register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)

            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        }))
        GameModes.register(DiplomacyMode(), owner)
        DiplomacyProtocol.install(owner)
        DiplomacyHooks.install(owner)
        owner.own(AutoCloseable { DiplomacyRuntime.endMatch() })
        GlobalEventChannel.filter(StartGameEvent::class).subscribeAlways(owner) { DiplomacyBootstrap.start() }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { DiplomacyRuntime.endMatch() }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { DiplomacyRuntime.endMatch() }
        GlobalEventChannel.filter(PlayerJoinEvent::class).subscribeAlways(owner) { event ->
            event.connection?.let { DiplomacyRuntime.hostOrNull()?.syncPeer(it) }
        }
        GlobalEventChannel.filter(PlayerLeaveEvent::class).subscribeAlways(owner) { event ->
            event.player?.let { DiplomacyRuntime.hostOrNull()?.forgetPlayer(it.teamId) }
        }
    }

    private fun javaClassResource(language: String) =
        DiplomacyExtension::class.java.getResourceAsStream("/i18n/diplomacy_$language.properties")?.reader(Charsets.UTF_8)
}

private class DiplomacyMode : GameMode {
    override val id = "rwpp:diplomacy"
    override val displayName get() = Rwml.get().ui().messages().text("rwpp.diplomacy.hud.actions")
    override val requiresHostAuthority = true
    override val requiresRwppRoom = true

    override fun onEnable(context: GameModeContext) {
        val room = context.gameRoom
        if (!room.isHost) return
        room.updateRwppRules { it.copy(diplomacyEnabled = true) }
        val handle = context.registerRoomFeature(DiplomacyRuntime.boardKey) { player, action ->
            DiplomacyRuntime.hostOrNull()?.onBoardAction(player, action)
        }
        DiplomacyRuntime.setFeature(handle)
    }

    override fun onDisable(context: GameModeContext) {
        DiplomacyRuntime.setFeature(null)
        DiplomacyRuntime.endMatch()
        val room = context.gameRoom
        if (!room.isHost) return
        runCatching { room.updateRwppRules { it.copy(diplomacyEnabled = false) } }
            .onFailure { log.info("Diplomacy stayed enabled because the match already started: ${it.message}") }
    }
}
