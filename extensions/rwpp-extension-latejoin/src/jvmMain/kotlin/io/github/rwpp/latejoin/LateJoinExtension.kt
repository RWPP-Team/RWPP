/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.latejoin

import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwml.api.Extension
import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwml.api.i18n.Messages
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.MapLoadEvent
import io.github.rwpp.api.event.events.MapLoadPhase
import io.github.rwpp.api.event.events.PlayerJoinAttemptEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.event.events.RoomSetupAppliedEvent
import io.github.rwpp.api.game.mode.GameMode
import io.github.rwpp.api.game.mode.GameModeContext
import io.github.rwpp.api.game.mode.GameModes
import java.util.Locale
import java.util.Properties

class LateJoinExtension : Extension {
    override fun onLoad(context: ExtensionContext) {
        val owner = EventOwner(context)
        val tables = listOf("en", "zh").associateWith { language ->
            Properties().apply {
                checkNotNull(javaClassResource("/i18n/latejoin_$language.properties")).use { load(it) }
            }
        }
        owner.own(Rwml.get().ui().messages().register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)

            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        }))
        for (role in JoinRole.entries) GameModes.register(LateJoinMode(role), owner)
    }

    private fun javaClassResource(path: String) =
        LateJoinExtension::class.java.getResourceAsStream(path)?.reader(Charsets.UTF_8)
}

internal fun lateJoinText(key: String): String = Rwml.get().ui().messages().text("rwpp.latejoin.$key")

internal enum class JoinRole(val key: String) {
    OBSERVER("observer"),
    PLAYER("player"),
}

private class LateJoinMode(private val role: JoinRole) : GameMode {
    override val id = "rwpp:mid-game-${role.key}"
    override val displayName get() = lateJoinText(role.key)
    override val exclusiveGroup = "rwpp:mid-game-role"
    override val exclusiveGroupLabel get() = lateJoinText("group")
    override val exclusiveOptionLabel get() = lateJoinText("${role.key}.option")
    override val requiresHostAuthority = true
    override val requiresRwppRoom = true

    override fun onEnable(context: GameModeContext) {
        val session = LateJoinSession(role, context.gameRoom)
        LateJoinRuntime.attach(session)
        context.onClose { LateJoinRuntime.detach(session) }
        val owner = context.eventOwner
        GlobalEventChannel.filter(PlayerJoinAttemptEvent::class).subscribeAlways(owner) { event ->
            val network = currentNetwork()
            if (network != null && session.isRunning(network) && event.team == null && event.rejectionReason == null) {
                event.rejectionReason = session.rejectionReason(network)
            }
        }
        GlobalEventChannel.filter(RoomSetupAppliedEvent::class).subscribeAlways(owner) { session.refreshMap() }
        GlobalEventChannel.filter(MapLoadEvent::class).subscribeAlways(owner) { event ->
            if (event.phase == MapLoadPhase.LOADED) session.refreshMap()
        }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { session.clearPending() }
        session.refreshMap()
    }
}

internal fun currentNetwork(): NetworkEngine? =
    com.corrodinggames.rts.gameFramework.GameEngine.getInstance()?.networkEngine
