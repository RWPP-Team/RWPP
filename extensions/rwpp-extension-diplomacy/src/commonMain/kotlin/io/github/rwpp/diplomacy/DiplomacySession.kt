/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import kotlin.math.roundToInt

/**
 * Host-authoritative diplomacy for one match. Guests never mutate this object; they only decode
 * snapshots produced by [snapshot]. Native effects are delegated through small adapter callbacks
 * so this class stays free of game-lib types and is testable without the engine.
 *
 * All access is synchronized: the game thread and the native network receive worker both reach it.
 */
internal class DiplomacySession(
    private val tick: () -> Long,
    private val players: () -> Set<Int>,
    private val income: (Int) -> Double,
    private val credits: (Int) -> Double,
    private val defeated: (Int) -> Boolean,
    private val applyAlliance: (members: List<Int>, groupId: Int?) -> Unit,
    private val applyEconomy: (from: Int, to: Int, amount: Double) -> Unit,
    private val transferArea: (rect: WorldRect, from: Int, to: Int) -> Int,
    private val setFrozen: (team: Int, frozen: Boolean) -> Unit,
    private val setSharedControl: (team: Int, enabled: Boolean) -> Unit,
    private val applyVassalAlliance: (lord: Int, vassal: Int) -> Unit = { _, _ -> },
    private val createAi: (owner: Int) -> Int?,
    initialAlliances: Map<Int, List<Int>> = emptyMap(),
    private val isAi: (Int) -> Boolean = { false },
    private val sandbox: () -> Boolean = { false },
    private val hasUnitsInArea: (WorldRect, Int) -> Boolean = { _, _ -> true },
    private val powerEvaluator: (Int) -> Int = { team -> (income(team).coerceAtLeast(0.0) * 10.0).roundToInt() },
    private val powerEvaluatorAll: ((Set<Int>) -> Map<Int, Int>)? = null,
) {
    private val lock = Any()
    private var revision = 0L
    private var nextOfferId = 1L
    private var nextChronicleId = 1L
    private val offers = LinkedHashMap<Long, Offer>()
    private val nonAggression = LinkedHashSet<Pair<Int, Int>>()
    private val groups = HashMap<Int, Int>()
    private val vassals = LinkedHashMap<Int, Vassalage>()
    private val frozen = HashSet<Int>()
    private val sharedControl = HashSet<Int>()
    private val handoverAi = HashMap<Int, Int>()
    private val warNotices = LinkedHashMap<Pair<Int, Int>, WarNotice>()
    private val focusTargets = HashMap<Int, AllianceFocus>()
    private val powerScores = HashMap<Int, Int>()
    private val chronicle = ArrayDeque<ChronicleEvent>()
    private val aiCooldownUntil = HashMap<Int, Long>()

    init {
        for ((group, members) in initialAlliances) for (member in members) groups[member] = group
    }

    var rules: DiplomacyRules = DiplomacyRules()
        private set

    fun updateRules(value: DiplomacyRules) = synchronized(lock) {
        rules = value
        revision++
        offers.values.removeAll { !stillValidLocked(it) }
    }

    // ---- Queries -------------------------------------------------------------------------

    fun pactOf(left: Int, right: Int): PactLevel = synchronized(lock) { pactLocked(left, right) }

    fun vassalageOf(team: Int): Vassalage? = synchronized(lock) { vassals[team] }

    fun lordOf(team: Int): Int? = synchronized(lock) { vassals[team]?.lord }

    fun isFrozen(team: Int): Boolean = synchronized(lock) { team in frozen }

    fun hasSharedControl(team: Int): Boolean = synchronized(lock) { team in sharedControl }

    fun isVassalLord(team: Int): Boolean = synchronized(lock) { vassals.values.any { it.lord == team } }

    fun isVassal(team: Int): Boolean = synchronized(lock) { team in vassals }

    fun groupIdOf(team: Int): Int? = synchronized(lock) { effectiveGroupLocked(team) }

    fun warNoticeBetween(left: Int, right: Int): WarNotice? = synchronized(lock) { warNotices[key(left, right)] }

    fun capabilities(team: Int): DiplomacyCapabilities = synchronized(lock) {
        val present = team in players()
        val allied = groups[team] != null || vassals.containsKey(team) || isLordLocked(team)
        DiplomacyCapabilities(
            canPropose = present && team !in vassals,
            canDeclareWar = present && team !in vassals,
            canTransferEconomy = present && allied,
            canRequestVassal = present && rules.alliancesEnabled && team !in vassals && !isLordLocked(team),
        )
    }

    fun snapshot(viewer: Int): DiplomacySnapshot = synchronized(lock) {
        val sortedPlayers = players().sorted()
        val pacts = pactListLocked(sortedPlayers)
        val vassalList = vassals.values.toList()
        val frozenSet = frozen.toSet()
        val notices = warNotices.values.toList()
        val scores = sortedPlayers.map { PowerScore(it, powerScores[it] ?: 0) }
        val hegemons = hegemonTeamsLocked(sortedPlayers)
        val logEntries = chronicle.toList()
        val now = tick()
        buildViewerSnapshotLocked(
            viewer, now, sortedPlayers, pacts, vassalList, frozenSet, notices, scores, hegemons, logEntries,
        )
    }

    /** Produces per-viewer snapshots for all [viewers] in one lock, computing shared tables once (O(N) vs O(N^2)). */
    fun snapshotsForViewers(viewers: List<Int>): Map<Int, DiplomacySnapshot> = synchronized(lock) {
        val sortedPlayers = players().sorted()
        val pacts = pactListLocked(sortedPlayers)
        val vassalList = vassals.values.toList()
        val frozenSet = frozen.toSet()
        val notices = warNotices.values.toList()
        val scores = sortedPlayers.map { PowerScore(it, powerScores[it] ?: 0) }
        val hegemons = hegemonTeamsLocked(sortedPlayers)
        val logEntries = chronicle.toList()
        val now = tick()
        val result = HashMap<Int, DiplomacySnapshot>(viewers.size)
        for (viewer in viewers) {
            result[viewer] = buildViewerSnapshotLocked(
                viewer, now, sortedPlayers, pacts, vassalList, frozenSet, notices, scores, hegemons, logEntries,
            )
        }
        result
    }

    private fun buildViewerSnapshotLocked(
        viewer: Int,
        now: Long,
        sortedPlayers: List<Int>,
        pacts: List<PactChange>,
        vassalList: List<Vassalage>,
        frozenSet: Set<Int>,
        notices: List<WarNotice>,
        scores: List<PowerScore>,
        hegemons: Set<Int>,
        logEntries: List<ChronicleEvent>,
    ): DiplomacySnapshot {
        val viewerGroup = effectiveGroupLocked(viewer)
        val present = viewer in sortedPlayers
        val allied = groups[viewer] != null || vassals.containsKey(viewer) || isLordLocked(viewer)
        val caps = DiplomacyCapabilities(
            canPropose = present && viewer !in vassals,
            canDeclareWar = present && viewer !in vassals,
            canTransferEconomy = present && allied,
            canRequestVassal = present && rules.alliancesEnabled && viewer !in vassals && !isLordLocked(viewer),
        )
        return DiplomacySnapshot(
            revision = revision,
            currentTick = now,
            rules = rules,
            players = sortedPlayers,
            pacts = pacts,
            offers = offers.values.filter { it.from == viewer || it.to == viewer },
            vassalages = vassalList,
            frozenTeams = frozenSet,
            capabilities = caps,
            warNotices = notices,
            focusTargets = if (viewerGroup == null) emptyList() else focusTargets.values.filter { it.groupId == viewerGroup },
            powerScores = scores,
            hegemonTeams = hegemons,
            chronicle = logEntries,
        )
    }

    fun allOffers(): List<Offer> = synchronized(lock) { offers.values.toList() }

    fun hasHandoverAi(actor: Int): Boolean = synchronized(lock) { actor in handoverAi }

    fun hasFrozenTeams(): Boolean = synchronized(lock) { frozen.isNotEmpty() }

    /** Exception-free legality check used by UI boards and AI loops (zero stack-trace overhead at 20+ players). */
    fun offerAllowed(from: Int, to: Int, kind: OfferKind): Boolean = synchronized(lock) {
        when (kind) {
            OfferKind.ALLIANCE -> canOfferAllianceLocked(from, to)
            OfferKind.NON_AGGRESSION -> canOfferCeasefireLocked(from, to)
            OfferKind.VASSALAGE -> canOfferVassalLocked(from, to, 25)
            else -> false
        }
    }

    // ---- Power balance & Periodic ticks --------------------------------------------------

    /** Recomputes power scores for all players; returns true if snapshot revision bumped. */
    fun refreshPowerScores(): Boolean = synchronized(lock) {
        var changed = false
        val active = players()
        val batchScores = powerEvaluatorAll?.invoke(active)
        for (team in active) {
            val next = if (defeated(team)) 0 else (batchScores?.get(team) ?: powerEvaluator(team)).coerceAtLeast(0)
            val prev = powerScores[team]
            if (prev == null || (prev == 0) != (next == 0) || kotlin.math.abs(next - prev) >= maxOf(25, prev / 50)) {
                powerScores[team] = next
                changed = true
            }
        }
        if (powerScores.keys.retainAll(active)) changed = true
        if (changed) revision++
        changed
    }

    /** Executes any expired war notices and cleans expired offers; returns list of newly started wars. */
    fun tickTimers(): List<Pair<Int, Int>> = synchronized(lock) {
        val now = tick()
        var dirty = false
        if (offers.values.removeAll { now > it.expiresAtTick }) dirty = true

        val triggeredWars = ArrayList<Pair<Int, Int>>()
        val iterator = warNotices.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val notice = entry.value
            if (now >= notice.expiresAtTick) {
                iterator.remove()
                executeImmediateWarLocked(notice.initiator, if (notice.initiator == notice.left) notice.right else notice.left)
                triggeredWars += notice.initiator to (if (notice.initiator == notice.left) notice.right else notice.left)
                dirty = true
            }
        }
        if (dirty) revision++
        triggeredWars
    }

    /**
     * Balance-oriented AI diplomacy: when a dominant hegemon bloc emerges, mid/weak AIs band
     * together with non-hegemon players/AIs to form counter-alliances.
     */
    fun tickAiDiplomacy(): List<Offer> = synchronized(lock) {
        if (!rules.alliancesEnabled || sandbox()) return@synchronized emptyList()
        val now = tick()
        val hegemons = hegemonTeamsLocked()
        if (hegemons.isEmpty()) return@synchronized emptyList()
        val active = players().filter { !defeated(it) && it !in vassals && it !in frozen }
        val underdogs = active.filter { it !in hegemons }
        if (underdogs.size < 2) return@synchronized emptyList()

        val created = ArrayList<Offer>()
        for (ai in underdogs) {
            if (!isAi(ai)) continue
            if (now < (aiCooldownUntil[ai] ?: 0L)) continue
            val candidate = underdogs.firstOrNull { other ->
                other != ai &&
                    pactLocked(ai, other) != PactLevel.ALLIANCE &&
                    offers.values.none { (it.from == ai && it.to == other) || (it.from == other && it.to == ai) } &&
                    runCatching { requireAllianceOffer(ai, other) }.isSuccess
            } ?: continue
            aiCooldownUntil[ai] = now + 60L * 45L
            propose(ai, candidate, OfferKind.ALLIANCE).getOrNull()?.let { created += it }
            break // At most one proactive offer per tick cycle to avoid spam.
        }
        created
    }

    // ---- Offers --------------------------------------------------------------------------

    fun propose(
        from: Int,
        to: Int,
        kind: OfferKind,
        amount: Int = 0,
        rect: WorldRect? = null,
        onAiDecision: (Boolean) -> Unit = {},
    ): Result<Offer> = synchronized(lock) {
        runCatching {
            expireLocked()
            require(from != to) { "A player cannot negotiate with itself." }
            require(from in players()) { "The proposer is not in this room." }
            require(to in players()) { "The recipient is not in this room." }
            require(from !in frozen) { "This team is frozen." }
            require(from !in vassals) { "A vassal cannot start new negotiations." }
            require(to !in vassals) { "A vassal cannot negotiate independently." }
            require(offers.values.none { it.from == from && it.to == to && it.kind == kind }) {
                "An identical offer is already pending."
            }
            when (kind) {
                OfferKind.ALLIANCE -> requireAllianceOffer(from, to)
                OfferKind.NON_AGGRESSION -> requireCeasefireOffer(from, to)
                OfferKind.VASSALAGE -> requireVassalOffer(from, to, amount)
                OfferKind.ECONOMY_TRANSFER -> {
                    require(amount > 0) { "A transfer needs a positive amount." }
                    require(pactLocked(from, to) == PactLevel.ALLIANCE) { "Only allies can transfer economy." }
                    require(credits(from) >= amount) { "Not enough credits for this transfer." }
                }

                OfferKind.SHARED_CONTROL ->
                    require(pactLocked(from, to) == PactLevel.ALLIANCE) { "Only allies can share control." }

                OfferKind.TERRITORY_TRANSFER -> {
                    require(rect != null) { "A territory transfer needs an area." }
                    require(defeated(to)) { "Only defeated players receive a vassalage handover offer." }
                    require(hasUnitsInArea(rect, from)) { "No units or buildings you own are inside the area." }
                    requireVassalOffer(from, to, amount)
                }
            }
            val now = tick()
            Offer(
                id = nextOfferId++,
                from = from,
                to = to,
                kind = kind,
                amount = amount,
                createdAtTick = now,
                expiresAtTick = now + rules.offerTtlTicks,
                rect = rect,
            ).also {
                offers[it.id] = it
                revision++
                if (isAi(to)) {
                    val accepted = sandbox() || acceptsAiOffer(it)
                    if (accepted) accept(it.id, to).getOrThrow() else reject(it.id, to)
                    onAiDecision(accepted)
                }
            }
        }
    }

    private fun acceptsAiOffer(offer: Offer): Boolean {
        val hegemons = hegemonTeamsLocked()
        val counterHegemon = hegemons.isNotEmpty() && offer.from !in hegemons && offer.to !in hegemons
        return when (offer.kind) {
            OfferKind.ECONOMY_TRANSFER, OfferKind.TERRITORY_TRANSFER -> true
            OfferKind.SHARED_CONTROL -> false
            OfferKind.NON_AGGRESSION -> counterHegemon ||
                income(offer.from) >= income(offer.to) ||
                enemyCount(offer.to) > 2

            OfferKind.ALLIANCE -> counterHegemon || (
                pactLocked(offer.from, offer.to) == PactLevel.NON_AGGRESSION &&
                    players().any { !defeated(it) && pactLocked(offer.from, it) == PactLevel.WAR && pactLocked(offer.to, it) == PactLevel.WAR }
                )

            OfferKind.VASSALAGE -> defeated(offer.to) || income(offer.to) * 2 <= income(offer.from)
        }
    }

    private fun enemyCount(team: Int): Int = players().count { !defeated(it) && pactLocked(team, it) == PactLevel.WAR }

    fun reject(offerId: Long, actor: Int): Boolean = synchronized(lock) {
        if (actor in frozen) return@synchronized false
        val offer = offers[offerId] ?: return@synchronized false
        if (offer.to != actor && offer.from != actor) return@synchronized false
        offers.remove(offerId)
        revision++
        true
    }

    fun accept(offerId: Long, actor: Int): Result<Unit> = synchronized(lock) {
        runCatching {
            expireLocked()
            val offer = offers[offerId] ?: throw IllegalArgumentException("The offer is no longer pending.")
            require(offer.to == actor) { "Only the recipient can accept this offer." }
            require(actor in players()) { "The recipient has left the room." }
            require(actor !in frozen) { "This team is frozen." }
            require(actor !in vassals) { "A vassal cannot accept offers independently." }
            require(stillValidLocked(offer)) { "The offer is no longer legal." }
            when (offer.kind) {
                OfferKind.NON_AGGRESSION -> {
                    val pair = key(offer.from, offer.to)
                    nonAggression += pair
                    warNotices.remove(pair)
                    recordChronicleLocked("rwpp.diplomacy.chronicle.nonAggression", offer.from, offer.to)
                }

                OfferKind.ALLIANCE -> {
                    mergeGroupLocked(offer.from, offer.to)
                    recordChronicleLocked("rwpp.diplomacy.chronicle.alliance", offer.from, offer.to)
                }

                OfferKind.VASSALAGE -> {
                    bindVassalLocked(offer.from, offer.to, offer.amount)
                    recordChronicleLocked("rwpp.diplomacy.chronicle.vassalage", offer.from, offer.to)
                }

                OfferKind.ECONOMY_TRANSFER -> applyEconomy(offer.from, offer.to, offer.amount.toDouble())
                OfferKind.SHARED_CONTROL -> {
                    sharedControl += offer.from
                    sharedControl += offer.to
                    setSharedControl(offer.from, true)
                    setSharedControl(offer.to, true)
                }

                OfferKind.TERRITORY_TRANSFER -> {
                    val area = offer.rect ?: error("The offer lost its area.")
                    require(transferArea(area, offer.from, offer.to) > 0) { "No units or buildings you own are inside the area." }
                    bindVassalLocked(offer.from, offer.to, offer.amount)
                    recordChronicleLocked("rwpp.diplomacy.chronicle.vassalage", offer.from, offer.to)
                }
            }
            offers.remove(offerId)
            offers.values.removeAll { !stillValidLocked(it) }
            revision++
            Unit
        }
    }

    /** Repeated handovers by the same donor reuse its dedicated AI for this match. */
    fun transferAreaToNewAi(actor: Int, rect: WorldRect): Result<Int> = synchronized(lock) {
        runCatching {
            require(actor in players()) { "The player is not in this room." }
            require(actor !in frozen && actor !in vassals) { "This team cannot hand over an area." }
            require(hasUnitsInArea(rect, actor)) { "No units or buildings you own are inside the area." }
            val ai = handoverAi.getOrPut(actor) {
                val created = createAi(actor) ?: throw IllegalStateException("No free team slot for a new AI.")
                val group = groups.getOrPut(actor) {
                    if (actor !in groups.values) actor else (0..Int.MAX_VALUE).first { it !in groups.values }
                }
                groups[created] = group
                applyAlliance(groupMembersLocked(group), group)
                created
            }
            require(ai in players() && isAi(ai)) { "The assigned AI is no longer in the room." }
            require(transferArea(rect, actor, ai) > 0) { "No units or buildings you own are inside the area." }
            revision++
            ai
        }
    }

    fun sendCredits(actor: Int, target: Int, percent: Int = 10): Result<Int> = synchronized(lock) {
        runCatching {
            require(percent in 1..50) { "Aid percent must be between 1 and 50." }
            require(actor != target && actor in players() && target in players()) { "Both teams must exist." }
            require(actor !in frozen && actor !in vassals) { "This team cannot send credits." }
            require(pactLocked(actor, target) == PactLevel.ALLIANCE) { "Only allies can send credits." }
            val amount = (credits(actor) * percent / 100.0).toInt()
            require(amount > 0) { "Not enough credits for this gift." }
            applyEconomy(actor, target, amount.toDouble())
            revision++
            amount
        }
    }

    fun setFocusTarget(actor: Int, target: Int): Result<Unit> = synchronized(lock) {
        runCatching {
            require(actor in players() && actor !in frozen) { "This team cannot set a focus target." }
            val group = effectiveGroupLocked(actor) ?: throw IllegalArgumentException("Only allied teams can mark a focus target.")
            if (target < 0) {
                focusTargets.remove(group)
            } else {
                require(target in players() && pactLocked(actor, target) != PactLevel.ALLIANCE) {
                    "Cannot focus an allied team."
                }
                focusTargets[group] = AllianceFocus(group, target, actor)
                recordChronicleLocked("rwpp.diplomacy.chronicle.focus", actor, target)
            }
            revision++
            Unit
        }
    }

    fun transferArea(actor: Int, target: Int, rect: WorldRect): Result<Int> = synchronized(lock) {
        runCatching {
            require(actor in players() && target in players()) { "Both parties must be in this room." }
            require(actor !in frozen) { "This team is frozen." }
            require(actor != target && actor !in vassals && pactLocked(actor, target) == PactLevel.ALLIANCE) {
                "Only an ally can receive a direct handover."
            }
            val moved = transferArea(rect, actor, target)
            require(moved > 0) { "No units or buildings you own are inside the area." }
            revision++
            moved
        }
    }

    // ---- Host actions --------------------------------------------------------------------

    /**
     * Initiates war or starts the configured war-notice countdown when breaking an active pact.
     * Returns `true` if war began immediately, `false` if a countdown notice was scheduled.
     */
    fun declareWar(from: Int, to: Int): Result<Boolean> = synchronized(lock) {
        runCatching {
            require(from != to && from in players() && to in players()) { "Both teams must exist." }
            require(from !in frozen) { "This team is frozen." }
            require(from !in vassals) { "A vassal cannot declare war." }
            require(vassals[to]?.lord != from) { "A lord cannot declare war on its own vassal." }
            val current = pactLocked(from, to)
            require(current != PactLevel.WAR) { "Already at war." }
            if (current == PactLevel.ALLIANCE) {
                require(rules.allianceDissolveEnabled) { "Alliances cannot be dissolved in this room." }
                require(!vassalPairLocked(from, to)) { "A vassal alliance cannot be dissolved." }
                val group = groups[from]
                if (group != null) {
                    val members = groupMembersLocked(group)
                    require(vassals.values.none { it.lord in members || it.vassal in members }) {
                        "An alliance that contains a vassal cannot be dissolved."
                    }
                }
            }
            val pair = key(from, to)
            if (rules.warNoticeTicks > 0L && !sandbox()) {
                require(pair !in warNotices) { "A war notice countdown is already active." }
                warNotices[pair] = WarNotice(pair.first, pair.second, from, tick() + rules.warNoticeTicks)
                recordChronicleLocked("rwpp.diplomacy.chronicle.warNotice", from, to, rules.warNoticeSeconds)
                revision++
                false
            } else {
                executeImmediateWarLocked(from, to)
                revision++
                true
            }
        }
    }

    fun setFrozen(actor: Int, target: Int, value: Boolean): Result<Unit> = synchronized(lock) {
        runCatching {
            val vassalage = vassals[target] ?: throw IllegalArgumentException("Only a vassal can be frozen.")
            require(actor !in frozen) { "This team is frozen." }
            require(vassalage.lord == actor) { "Only the lord can freeze its vassal." }
            if (value) frozen += target else frozen -= target
            vassals[target] = vassalage.copy(frozen = value)
            setSharedControl(target, !value && target in sharedControl)
            setFrozen(target, value)
            revision++
            Unit
        }
    }

    /** The vassal pays its configured share of its current income to the lord. */
    fun payVassalShare(vassal: Int): Result<Double> = synchronized(lock) {
        runCatching {
            val vassalage = vassals[vassal] ?: throw IllegalArgumentException("This team is not a vassal.")
            require(vassal !in frozen) { "A frozen vassal cannot pay." }
            val due = income(vassal).coerceAtLeast(0.0) * vassalage.economySharePercent / 100.0
            require(due > 0.0) { "The income share is zero." }
            require(credits(vassal) >= due) { "Not enough credits for this payment." }
            applyEconomy(vassal, vassalage.lord, due)
            revision++
            due
        }
    }

    /** Collects each vassal's configured income share; returns the number of vassals paid. */
    fun collectVassalTributes(): Int = synchronized(lock) {
        var paid = 0
        for (vassalage in vassals.values.toList()) {
            if (vassalage.frozen) continue
            val due = income(vassalage.vassal).coerceAtLeast(0.0) * vassalage.economySharePercent / 100.0
            if (due <= 0.0) continue
            val available = credits(vassalage.vassal)
            if (available <= 0.0) continue
            applyEconomy(vassalage.vassal, vassalage.lord, minOf(due, available))
            paid++
        }
        if (paid > 0) revision++
        paid
    }

    /** Host selects a new economy share for an existing vassalage. */
    fun setVassalShare(actor: Int, vassal: Int, percent: Int): Result<Unit> = synchronized(lock) {
        runCatching {
            val current = vassals[vassal] ?: throw IllegalArgumentException("This team is not a vassal.")
            require(current.lord == actor) { "Only the lord can change the share." }
            require(percent in 0..100) { "The share must be between 0 and 100." }
            vassals[vassal] = current.copy(economySharePercent = percent)
            revision++
            Unit
        }
    }

    // ---- Internal ------------------------------------------------------------------------

    private fun executeImmediateWarLocked(from: Int, to: Int) {
        val pair = key(from, to)
        warNotices.remove(pair)
        if (pactLocked(from, to) == PactLevel.ALLIANCE) {
            if (rules.allianceDissolveEnabled && !vassalPairLocked(from, to)) {
                runCatching { dissolveLocked(from, to) }
            }
        }
        nonAggression.remove(pair)
        recordChronicleLocked("rwpp.diplomacy.chronicle.war", from, to)
    }

    private fun pactLocked(left: Int, right: Int): PactLevel {
        if (left == right) return PactLevel.ALLIANCE
        if (vassals[left]?.lord == right || vassals[right]?.lord == left) return PactLevel.ALLIANCE
        val leftGroup = effectiveGroupLocked(left)
        if (leftGroup != null && leftGroup == effectiveGroupLocked(right)) return PactLevel.ALLIANCE
        val pair = key(left, right)
        if (pair in nonAggression) return PactLevel.NON_AGGRESSION
        return PactLevel.WAR
    }

    /** A vassal follows its lord's alliance, so a lord joining a group allies the vassal too. */
    private fun effectiveGroupLocked(team: Int): Int? {
        groups[team]?.let { return it }
        val lord = vassals[team]?.lord ?: return null
        return groups[lord]
    }

    private fun hegemonTeamsLocked(allPlayers: Collection<Int> = players()): Set<Int> {
        val active = allPlayers.filter { !defeated(it) }
        if (active.size < 3) return emptySet()
        // Group active players by alliance bloc (independent players form singleton blocs).
        val blocs = LinkedHashMap<Int, MutableList<Int>>()
        for (team in active) {
            val blocId = effectiveGroupLocked(team) ?: -(team + 1)
            blocs.getOrPut(blocId) { ArrayList() }.add(team)
        }
        if (blocs.size < 3) return emptySet()
        val total = active.sumOf { powerScores[it] ?: 0 }
        if (total <= 0) return emptySet()
        val ranked = blocs.values.map { members -> members to members.sumOf { powerScores[it] ?: 0 } }
            .sortedByDescending { it.second }
        val leader = ranked.first()
        val runnerUp = ranked[1]
        val leaderShare = leader.second.toDouble() / total
        return if (leaderShare >= 0.45 && leader.second >= (runnerUp.second * 1.35)) leader.first.toSet() else emptySet()
    }

    private fun recordChronicleLocked(key: String, actor: Int, target: Int, value: Int = 0) {
        chronicle.addFirst(ChronicleEvent(nextChronicleId++, tick(), key, actor, target, value))
        while (chronicle.size > 24) chronicle.removeLast()
    }

    private fun bindVassalLocked(lord: Int, vassal: Int, share: Int) {
        mergeGroupLocked(lord, vassal)
        vassals[vassal] = Vassalage(lord, vassal, share.coerceIn(0, 100), false)
        val group = groups[lord]
        if (group != null) applyAlliance(groupMembersLocked(group) + vassal, group)
        else applyVassalAlliance(lord, vassal)
        sharedControl += lord
        sharedControl += vassal
        setSharedControl(lord, true)
        setSharedControl(vassal, true)
        offers.values.removeAll { it.from == vassal || it.to == vassal }
        revision++
    }

    private fun canOfferCeasefireLocked(from: Int, to: Int): Boolean =
        pactLocked(from, to) == PactLevel.WAR && !soleEnemyPairLocked(from, to)

    private fun canOfferAllianceLocked(from: Int, to: Int): Boolean =
        rules.alliancesEnabled &&
            !defeated(from) && !defeated(to) &&
            pactLocked(from, to) != PactLevel.ALLIANCE &&
            !soleEnemyPairLocked(from, to) &&
            (sandboxAiRecipient(to) || capAllowsLocked(from, to))

    private fun canOfferVassalLocked(lord: Int, vassal: Int, share: Int): Boolean =
        rules.alliancesEnabled &&
            vassal !in vassals && !isLordLocked(vassal) && lord !in vassals &&
            share in 0..100 &&
            !soleEnemyPairLocked(lord, vassal) &&
            (sandboxAiRecipient(vassal) || defeated(vassal) || economyGapAllowsLocked(lord, vassal)) &&
            (sandboxAiRecipient(vassal) || capAllowsLocked(lord, vassal))

    private fun requireCeasefireOffer(from: Int, to: Int) {
        require(pactLocked(from, to) == PactLevel.WAR) { "Only enemies can sign a ceasefire." }
        require(!soleEnemyPairLocked(from, to)) { "The last remaining enemy cannot sign a ceasefire." }
    }

    private fun requireAllianceOffer(from: Int, to: Int) {
        require(rules.alliancesEnabled) { "Alliances are disabled in this room." }
        require(!defeated(from) && !defeated(to)) { "A defeated team can only become a vassal." }
        require(pactLocked(from, to) != PactLevel.ALLIANCE) { "The teams are already allied." }
        require(!soleEnemyPairLocked(from, to)) { "The last remaining enemy cannot be allied." }
        require(sandboxAiRecipient(to) || capAllowsLocked(from, to)) { "The alliance would exceed the room's team limit." }
    }

    private fun requireVassalOffer(lord: Int, vassal: Int, share: Int) {
        require(rules.alliancesEnabled) { "Alliances are disabled in this room." }
        require(vassal !in vassals && !isLordLocked(vassal) && lord !in vassals) {
            "A vassal cannot take a vassal or become one."
        }
        require(share in 0..100) { "The economy share must be between 0 and 100." }
        require(!soleEnemyPairLocked(lord, vassal)) { "The last remaining enemy cannot become a vassal." }
        require(sandboxAiRecipient(vassal) || defeated(vassal) || economyGapAllowsLocked(lord, vassal)) {
            "The vassal must be at least ${rules.vassalEconomyGapPercent}% poorer than the lord."
        }
        require(sandboxAiRecipient(vassal) || capAllowsLocked(lord, vassal)) { "The vassalage would exceed the room's team limit." }
    }

    private fun stillValidLocked(offer: Offer): Boolean {
        if (tick() > offer.expiresAtTick) return false
        if (offer.from !in players() || offer.to !in players()) return false
        if (offer.from in vassals || offer.to in vassals) return false
        return when (offer.kind) {
            OfferKind.ALLIANCE -> canOfferAllianceLocked(offer.from, offer.to)
            OfferKind.NON_AGGRESSION -> canOfferCeasefireLocked(offer.from, offer.to)
            OfferKind.VASSALAGE -> canOfferVassalLocked(offer.from, offer.to, offer.amount)
            OfferKind.ECONOMY_TRANSFER -> pactLocked(offer.from, offer.to) == PactLevel.ALLIANCE &&
                credits(offer.from) >= offer.amount
            OfferKind.SHARED_CONTROL -> pactLocked(offer.from, offer.to) == PactLevel.ALLIANCE
            OfferKind.TERRITORY_TRANSFER ->
                offer.rect?.let { hasUnitsInArea(it, offer.from) } == true &&
                defeated(offer.to) && canOfferVassalLocked(offer.from, offer.to, offer.amount)
        }
    }

    private fun expireLocked() {
        val now = tick()
        if (offers.values.removeAll { now > it.expiresAtTick }) revision++
    }

    private fun sandboxAiRecipient(to: Int) = sandbox() && isAi(to)

    /** When either side has exactly one active enemy left, that enemy cannot be pacified. */
    private fun soleEnemyPairLocked(from: Int, to: Int): Boolean {
        if (sandboxAiRecipient(to)) return false
        if (pactLocked(from, to) != PactLevel.WAR) return false
        if (defeated(from) || defeated(to)) return false
        val active = players().filterNot { defeated(it) }
        fun enemies(team: Int): Int = active.count { it != team && pactLocked(team, it) == PactLevel.WAR }
        return enemies(from) == 1 || enemies(to) == 1
    }

    private fun economyGapAllowsLocked(lord: Int, vassal: Int): Boolean {
        val required = rules.vassalEconomyGapPercent
        if (required <= 0) return true
        val lordIncome = income(lord).coerceAtLeast(0.0)
        val vassalIncome = income(vassal).coerceAtLeast(0.0)
        if (lordIncome <= 0.0 && vassalIncome <= 0.0) return true
        return vassalIncome * 100.0 <= lordIncome * (100 - required)
    }

    private fun capAllowsLocked(left: Int, right: Int): Boolean {
        val cap = rules.teamCap
        if (cap.mode == TeamCapMode.UNLIMITED) return true
        val merged = mergedMembersLocked(left, right)
        return when (cap.mode) {
            TeamCapMode.AVERAGE -> merged.size <= cap.averageCap(players().size)
            TeamCapMode.FIXED_PLAYERS -> merged.size <= cap.teamCount
            TeamCapMode.INCOME_SHARE -> {
                val total = players().sumOf { income(it).coerceAtLeast(0.0) }
                if (total <= 0.0) return true
                merged.sumOf { income(it).coerceAtLeast(0.0) } * cap.incomeDenominator <=
                    total * cap.incomeNumerator
            }

            TeamCapMode.UNLIMITED -> true
        }
    }

    private fun mergedMembersLocked(left: Int, right: Int): List<Int> {
        val leftGroup = groups[left]
        val rightGroup = groups[right]
        val members = players().filter {
            it == left || it == right ||
                (leftGroup != null && groups[it] == leftGroup) ||
                (rightGroup != null && groups[it] == rightGroup)
        }.toMutableSet()
        for (vassalage in vassals.values) if (vassalage.lord in members) members += vassalage.vassal
        return members.sorted()
    }

    private fun attachedVassalsLocked(group: Int): List<Int> =
        vassals.values.filter { it.lord in groupMembersLocked(group) }.map { it.vassal }.sorted()

    private fun mergeGroupLocked(left: Int, right: Int) {
        val leftGroup = groups[left]
        val rightGroup = groups[right]
        if (leftGroup != null && leftGroup == rightGroup) return
        val keep = listOfNotNull(leftGroup, rightGroup, left, right).min()
        val members = mergedMembersLocked(left, right)
        for (member in members) groups[member] = keep
        nonAggression.removeAll { (a, b) -> groups[a] == keep && groups[b] == keep }
        warNotices.keys.removeAll { (a, b) -> groups[a] == keep && groups[b] == keep }
        applyAlliance((groupMembersLocked(keep) + attachedVassalsLocked(keep)).distinct(), keep)
    }

    private fun dissolveLocked(left: Int, right: Int) {
        val group = groups[left] ?: return
        if (groups[right] != group) return
        val members = groupMembersLocked(group)
        require(vassals.values.none { it.lord in members || it.vassal in members }) {
            "An alliance that contains a vassal cannot be dissolved."
        }
        focusTargets.remove(group)
        for (member in members) groups.remove(member)
        for (member in members) {
            if (member in sharedControl && vassals[member] == null) {
                sharedControl.remove(member)
                setSharedControl(member, false)
            }
            if (vassals[member] == null) applyAlliance(listOf(member), null)
        }
        for (binding in vassals.values) {
            if (binding.lord in members) applyVassalAlliance(binding.lord, binding.vassal)
        }
    }

    private fun vassalPairLocked(left: Int, right: Int): Boolean =
        vassals[left]?.lord == right || vassals[right]?.lord == left

    private fun isLordLocked(team: Int): Boolean = vassals.values.any { it.lord == team }

    private fun groupMembersLocked(group: Int): List<Int> =
        players().filter { groups[it] == group }.sorted()

    private fun pactListLocked(ids: List<Int> = players().sorted()): List<PactChange> {
        val result = ArrayList<PactChange>()
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            val level = pactLocked(ids[i], ids[j])
            if (level != PactLevel.WAR) result += PactChange(ids[i], ids[j], level)
        }
        return result
    }

    private fun key(left: Int, right: Int): Pair<Int, Int> = minOf(left, right) to maxOf(left, right)
}
