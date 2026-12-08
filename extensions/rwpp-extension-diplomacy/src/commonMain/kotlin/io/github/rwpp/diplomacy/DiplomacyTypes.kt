/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

/** A diplomatic relation level between two native teams, ordered from worst to best. */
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

/** Extension-owned rules for a diplomacy match. Never embedded into core room options. */
data class DiplomacyRules(
    val alliancesEnabled: Boolean = true,
    /** When false, accepted alliances cannot be dissolved by either side. */
    val allianceDissolveEnabled: Boolean = true,
    val teamCap: TeamCapRule = TeamCapRule(),
    /** Vassals may only bind to a lord whose income leads theirs by this percentage. */
    val vassalEconomyGapPercent: Int = 25,
    val offerTtlTicks: Long = 30L * 60L * 10L,
    /** When false (default), non-aggression does not block unit passage; only building is restricted. */
    val blockPassage: Boolean = false,
    /** Seconds of public warning countdown before breaking a pact into war (0 = instant). */
    val warNoticeSeconds: Int = 15,
) {
    init {
        require(vassalEconomyGapPercent in 0..1_000)
        require(offerTtlTicks in 1..1_000_000)
        require(warNoticeSeconds in 0..60)
    }

    val warNoticeTicks: Long get() = warNoticeSeconds * 60L
}

data class Offer(
    val id: Long,
    val from: Int,
    val to: Int,
    val kind: OfferKind,
    /** Credits for [OfferKind.ECONOMY_TRANSFER] or share % for vassalage. */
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

/** Pending countdown before an active pact dissolves into open war. */
data class WarNotice(
    val left: Int,
    val right: Int,
    val initiator: Int,
    val expiresAtTick: Long,
)

/** Coordinated target marked by an alliance for its members. */
data class AllianceFocus(
    val groupId: Int,
    val targetTeam: Int,
    val setter: Int,
)

/** Relative military + economic strength estimate for balance-of-power display. */
data class PowerScore(
    val teamId: Int,
    val score: Int,
)

/** Compact diplomatic chronicle entry synced to clients. */
data class ChronicleEvent(
    val id: Long,
    val tick: Long,
    val key: String,
    val actor: Int,
    val target: Int,
    val value: Int = 0,
)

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
    val currentTick: Long = 0L,
    val rules: DiplomacyRules,
    val players: List<Int> = emptyList(),
    val pacts: List<PactChange>,
    val offers: List<Offer>,
    val vassalages: List<Vassalage>,
    val frozenTeams: Set<Int>,
    val capabilities: DiplomacyCapabilities,
    val warNotices: List<WarNotice> = emptyList(),
    val focusTargets: List<AllianceFocus> = emptyList(),
    val powerScores: List<PowerScore> = emptyList(),
    val hegemonTeams: Set<Int> = emptySet(),
    val chronicle: List<ChronicleEvent> = emptyList(),
)
