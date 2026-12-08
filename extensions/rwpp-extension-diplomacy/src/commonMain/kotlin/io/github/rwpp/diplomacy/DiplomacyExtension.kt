/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwml.api.Extension
import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.PlayerJoinEvent
import io.github.rwpp.api.event.events.PlayerLeaveEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.event.events.StartGameEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.mode.GameMode
import io.github.rwpp.api.game.mode.GameModeContext
import io.github.rwpp.api.game.mode.GameModes
import io.github.rwpp.api.game.mode.ModeLobbySetting
import io.github.rwpp.api.logging.logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.Properties
import kotlin.math.roundToInt

private val log = logger()

/** Host-owned diplomacy rules configured in the lobby. Guests require zero extension code. */
internal object DiplomacyLobbyConfig {
    private val lock = Any()
    private val revisionState = MutableStateFlow(0L)
    val revision: StateFlow<Long> = revisionState.asStateFlow()

    @Volatile
    var rules: DiplomacyRules = DiplomacyRules()
        private set

    fun update(transform: (DiplomacyRules) -> DiplomacyRules) {
        synchronized(lock) {
            val updated = transform(rules)
            if (updated == rules) return
            rules = updated
            revisionState.value++
        }
        DiplomacyRuntime.hostOrNull()?.rulesChanged()
    }
}

/**
 * Host-only match bootstrap. Remote guests never instantiate a diplomacy client runtime —
 * the core engine's pure-data channels replicate UI surfaces, map overlays, synced placement/ceasefire
 * rules, and selection feedback automatically to any RWPP client.
 */
internal object DiplomacyBootstrap {
    fun start() {
        DiplomacyRuntime.endMatch()
        val game = appKoin.get<Game>()
        val room = game.gameRoom
        if (!room.rwppOptions.value.exclusive || !room.rwppOptions.value.rules.diplomacyEnabled || game.state.replay) return
        val network = GameEngine.getInstance().networkEngine
        if (network.networked && !network.isServer) return
        DiplomacyRuntime.Host(game).also {
            DiplomacyRuntime.setHost(it)
            it.rulesChanged()
            it.refreshTerritory(force = true)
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
        owner.own(Rwml.get().ui().messages().register(object : io.github.rwml.api.i18n.Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)

            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        }))
        GameModes.register(DiplomacyMode(), owner)
        DiplomacyHooks.install(owner)
        owner.own(AutoCloseable { DiplomacyRuntime.endMatch() })
        GlobalEventChannel.filter(StartGameEvent::class).subscribeAlways(owner) { DiplomacyBootstrap.start() }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { DiplomacyRuntime.endMatch() }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { DiplomacyRuntime.endMatch() }
        GlobalEventChannel.filter(PlayerJoinEvent::class).subscribeAlways(owner) {
            DiplomacyRuntime.hostOrNull()?.publishNow(force = true)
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
    override val lobbySettingsRevision: StateFlow<Long> = DiplomacyLobbyConfig.revision

    override fun lobbySettings(room: GameRoom): List<ModeLobbySetting<*>> = listOf(
        ModeLobbySetting.Toggle(
            id = "alliances_enabled",
            label = "Allow alliances",
            labelKey = "rwpp.diplomacy.setting.alliances",
            read = { DiplomacyLobbyConfig.rules.alliancesEnabled },
            write = { on -> DiplomacyLobbyConfig.update { it.copy(alliancesEnabled = on) } },
        ),
        ModeLobbySetting.Toggle(
            id = "alliance_dissolve",
            label = "Allow leaving alliances",
            labelKey = "rwpp.diplomacy.setting.dissolve",
            visible = { DiplomacyLobbyConfig.rules.alliancesEnabled },
            read = { DiplomacyLobbyConfig.rules.allianceDissolveEnabled },
            write = { on -> DiplomacyLobbyConfig.update { it.copy(allianceDissolveEnabled = on) } },
        ),
        ModeLobbySetting.Choice(
            id = "team_cap_mode",
            label = "Alliance balance limit",
            labelKey = "rwpp.diplomacy.setting.teamCap",
            options = listOf("Balanced teams", "Income share", "Unlimited", "Fixed players"),
            optionKeys = listOf(
                "rwpp.diplomacy.setting.capAverage",
                "rwpp.diplomacy.setting.capIncome",
                "rwpp.diplomacy.setting.capUnlimited",
                "rwpp.diplomacy.setting.capFixed",
            ),
            visible = { DiplomacyLobbyConfig.rules.alliancesEnabled },
            read = { DiplomacyLobbyConfig.rules.teamCap.mode.ordinal },
            write = { idx ->
                val mode = TeamCapMode.entries.getOrElse(idx) { TeamCapMode.AVERAGE }
                DiplomacyLobbyConfig.update { it.copy(teamCap = it.teamCap.copy(mode = mode)) }
            },
        ),
        ModeLobbySetting.Slider(
            id = "team_cap_count",
            label = "Target alliance count",
            labelKey = "rwpp.diplomacy.setting.teamCount",
            min = 1f,
            max = 16f,
            step = 1f,
            formatValue = { it.roundToInt().toString() },
            visible = {
                DiplomacyLobbyConfig.rules.alliancesEnabled &&
                    (DiplomacyLobbyConfig.rules.teamCap.mode == TeamCapMode.AVERAGE ||
                        DiplomacyLobbyConfig.rules.teamCap.mode == TeamCapMode.FIXED_PLAYERS)
            },
            read = { DiplomacyLobbyConfig.rules.teamCap.teamCount.toFloat() },
            write = { v ->
                DiplomacyLobbyConfig.update { it.copy(teamCap = it.teamCap.copy(teamCount = v.roundToInt().coerceIn(1, 16))) }
            },
        ),
        ModeLobbySetting.Slider(
            id = "team_cap_income",
            label = "Max alliance income share",
            labelKey = "rwpp.diplomacy.setting.incomeShare",
            min = 0.05f,
            max = 1f,
            step = 0.05f,
            formatValue = { "${(it * 100).roundToInt()}%" },
            visible = {
                DiplomacyLobbyConfig.rules.alliancesEnabled &&
                    DiplomacyLobbyConfig.rules.teamCap.mode == TeamCapMode.INCOME_SHARE
            },
            read = {
                val cap = DiplomacyLobbyConfig.rules.teamCap
                cap.incomeNumerator.toFloat() / cap.incomeDenominator
            },
            write = { v ->
                val den = 20
                val num = (v * den).roundToInt().coerceIn(1, den)
                DiplomacyLobbyConfig.update { it.copy(teamCap = it.teamCap.copy(incomeNumerator = num, incomeDenominator = den)) }
            },
        ),
        ModeLobbySetting.Slider(
            id = "war_notice_seconds",
            label = "War notice countdown",
            labelKey = "rwpp.diplomacy.setting.warNoticeSeconds",
            min = 0f,
            max = 30f,
            step = 5f,
            formatValue = { "${it.roundToInt()}s" },
            read = { DiplomacyLobbyConfig.rules.warNoticeSeconds.toFloat() },
            write = { v -> DiplomacyLobbyConfig.update { it.copy(warNoticeSeconds = v.roundToInt().coerceIn(0, 60)) } },
        ),
        ModeLobbySetting.Toggle(
            id = "block_passage",
            label = "Block non-aggression passage",
            labelKey = "rwpp.diplomacy.setting.blockPassage",
            read = { DiplomacyLobbyConfig.rules.blockPassage },
            write = { on -> DiplomacyLobbyConfig.update { it.copy(blockPassage = on) } },
        ),
        ModeLobbySetting.Slider(
            id = "vassal_economy_gap",
            label = "Vassal income gap",
            labelKey = "rwpp.diplomacy.setting.economyGap",
            min = 0f,
            max = 100f,
            step = 5f,
            formatValue = { "${it.roundToInt()}%" },
            visible = { DiplomacyLobbyConfig.rules.alliancesEnabled },
            read = { DiplomacyLobbyConfig.rules.vassalEconomyGapPercent.toFloat() },
            write = { v -> DiplomacyLobbyConfig.update { it.copy(vassalEconomyGapPercent = v.roundToInt().coerceIn(0, 100)) } },
        ),
    )

    override fun onEnable(context: GameModeContext) {
        val room = context.gameRoom
        if (!room.isHost) return
        room.updateRwppRules { it.copy(diplomacyEnabled = true) }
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
