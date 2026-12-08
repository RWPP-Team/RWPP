/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.game

import io.github.rwpp.api.game.map.MapEdges
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Networked RWPP rooms use hybrid synchronization. Local RWPP rooms use the native simulation. */
data class RwppRoomOptions @JvmOverloads constructor(
    val exclusive: Boolean = false,
    val aoiEnabled: Boolean = false,
    val mapEdges: MapEdges = MapEdges.Closed,
    val rules: RwppRoomRules = RwppRoomRules(),
    val localOnly: Boolean = false,
    val limitScriptedInput: Boolean = false,
) {
    init {
        require(!localOnly || exclusive) { "Local RWPP rooms must enable exclusive rules" }
        require(!aoiEnabled || hybridSync) { "AOI requires a networked RWPP room" }
        require(!limitScriptedInput || !localOnly) { "Input moderation requires a networked room" }
        require(mapEdges == MapEdges.Closed || exclusive && !aoiEnabled) { "Connected map edges require an RWPP room without AOI filtering" }
        require(exclusive || rules == RwppRoomRules()) { "Special rules require an RWPP exclusive room" }
    }
    val hybridSync: Boolean get() = exclusive && !localOnly
}

/** Rules enforced by the host and advertised to compatible clients. Unit names are native IDs. */
data class RwppRoomRules(
    val gameSpeed: Float = 1f,
    val recyclingDisabled: Boolean = false,
    val holdFireDisabled: Boolean = false,
    val bannedUnits: Set<String> = emptySet(),
    val recyclingDisabledUnits: Set<String> = emptySet(),
    val surrenderDisabled: Boolean = false,
    /** Optional diplomacy rules for exclusive RWPP matches. */
    val diplomacyEnabled: Boolean = false,
    val alliancesEnabled: Boolean = true,
    /** Whether an accepted alliance may later be dissolved by declaring war. */
    val allianceDissolveEnabled: Boolean = true,
    /** 0 = average, 1 = income share, 2 = unlimited, 3 = fixed players per team. */
    val teamCapMode: Int = 0,
    val teamCapTeams: Int = 2,
    val teamIncomeNumerator: Int = 1,
    val teamIncomeDenominator: Int = 2,
    /** A vassal must earn at most this percentage less than its lord. */
    val vassalEconomyGapPercent: Int = 25,
) {
    init {
        require(gameSpeed.isFinite() && gameSpeed >= 0f)
        validateUnits(bannedUnits)
        validateUnits(recyclingDisabledUnits)
        require(teamCapMode in 0..3)
        require(teamCapTeams in 1..16)
        require(teamIncomeDenominator > 0 && teamIncomeNumerator in 1..teamIncomeDenominator)
        require(vassalEconomyGapPercent in 0..1_000)
    }

    companion object {
        const val MAX_UNITS = 4_096
        private const val MAX_NAME_LENGTH = 180

        fun validateUnits(units: Set<String>) {
            require(units.size <= MAX_UNITS && units.all { it.isNotBlank() && it.length <= MAX_NAME_LENGTH }) {
                "The room unit list is too long"
            }
        }
    }
}

internal val ordinaryRwppRoomOptions = MutableStateFlow(RwppRoomOptions()).asStateFlow()
