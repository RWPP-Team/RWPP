/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

/** A settlement level between two native teams, ordered from worst to best. */
enum class PactLevel { WAR, NON_AGGRESSION, ALLIANCE }

/** A request one player can send to another. Proposing is never authoritative by itself. */
enum class OfferKind {
    NON_AGGRESSION,
    ALLIANCE,
    VASSALAGE,
    ECONOMY_TRANSFER,
    SHARED_CONTROL,
    /** Give every unit and building inside [Offer.rect] to the recipient. */
    TERRITORY_TRANSFER,
}

/** How the host caps a single allied team. */
enum class TeamCapMode {
    /** Default: players are split evenly over [TeamCapRule.teamCount] teams. */
    AVERAGE,

    /** A team may hold at most the configured fraction of the room's combined income. */
    INCOME_SHARE,

    UNLIMITED,
    FIXED_PLAYERS,
}

/**
 * [teamCount] is the target team count in average mode and the player limit in fixed mode.
 * Income mode uses an exact fraction.
 */
data class TeamCapRule(
    val mode: TeamCapMode = TeamCapMode.AVERAGE,
    val teamCount: Int = 2,
    val incomeNumerator: Int = 1,
    val incomeDenominator: Int = 2,
) {
    init {
        require(teamCount in 1..16) { "The desired team count must be between 1 and 16." }
        require(incomeDenominator > 0 && incomeNumerator in 1..incomeDenominator) {
            "The income share must be a fraction in (0, 1]."
        }
    }

    /** The even split for [playerCount] players, never below one. */
    fun averageCap(playerCount: Int): Int = ((playerCount + teamCount - 1) / teamCount).coerceAtLeast(1)
}

data class DiplomacyRules(
    val alliancesEnabled: Boolean = true,
    /** When false, accepted alliances cannot be dissolved by either side. */
    val allianceDissolveEnabled: Boolean = true,
    val teamCap: TeamCapRule = TeamCapRule(),
    /** Vassals may only bind to a lord whose income leads theirs by this percentage. */
    val vassalEconomyGapPercent: Int = 25,
    val offerTtlTicks: Long = 30L * 60L * 10L,
) {
    init {
        require(vassalEconomyGapPercent in 0..1_000)
        require(offerTtlTicks in 1..1_000_000)
    }
}

data class Offer(
    val id: Long,
    val from: Int,
    val to: Int,
    val kind: OfferKind,
    /** Credits for [OfferKind.ECONOMY_TRANSFER]; share percentage for vassal economy. */
    val amount: Int,
    val createdAtTick: Long,
    val expiresAtTick: Long,
    /** Units and buildings inside this area change owner when the offer is accepted. */
    val rect: WorldRect? = null,
)

data class Vassalage(
    val lord: Int,
    val vassal: Int,
    /** Percentage of the vassal's income the lord can draw in each payment. */
    val economySharePercent: Int,
    val frozen: Boolean,
)

data class PactChange(val left: Int, val right: Int, val level: PactLevel)

/** A rectangular world area selected by the player for ownership transfer. */
data class WorldRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
        require(right > left && bottom > top)
    }

    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
}

/** What the host permits a player to do, recomputed from the authoritative state. */
data class DiplomacyCapabilities(
    val canPropose: Boolean,
    val canDeclareWar: Boolean,
    val canTransferEconomy: Boolean,
    val canRequestVassal: Boolean,
)

/** A snapshot delivered to one viewer. Offers are always filtered to that viewer. */
data class DiplomacySnapshot(
    val revision: Long,
    val rules: DiplomacyRules,
    val players: List<Int> = emptyList(),
    val pacts: List<PactChange>,
    val offers: List<Offer>,
    val vassalages: List<Vassalage>,
    val frozenTeams: Set<Int>,
    val capabilities: DiplomacyCapabilities,
)
