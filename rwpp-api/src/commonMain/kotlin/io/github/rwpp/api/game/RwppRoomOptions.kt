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
) {
    init {
        require(gameSpeed.isFinite() && gameSpeed >= 0f)
        validateUnits(bannedUnits)
        validateUnits(recyclingDisabledUnits)
    }

    internal companion object {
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
