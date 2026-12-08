/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DiplomacySessionTest {
    private class Fixture(
        players: Set<Int> = setOf(1, 2, 3, 4),
        incomes: Map<Int, Double> = mapOf(1 to 400.0, 2 to 100.0, 3 to 100.0, 4 to 100.0),
        aiTeams: Set<Int> = emptySet(),
        sandbox: Boolean = false,
    ) {
        var now = 0L
        var roster = players
        val wallets = players.associateWith { 1_000.0 }.toMutableMap()
        val defeated = HashSet<Int>()
        val allianceCalls = ArrayList<Pair<List<Int>, Int?>>()
        val economyCalls = ArrayList<Triple<Int, Int, Double>>()
        val frozenCalls = ArrayList<Pair<Int, Boolean>>()
        val sharedCalls = ArrayList<Pair<Int, Boolean>>()
        var createdAi: Int? = null
        var nextAi = 9
        var hasUnits = true
        val transfers = mutableListOf<Pair<Int, Int>>()
        val aiRoster = aiTeams.toMutableSet()

        val session = DiplomacySession(
            tick = { now },
            players = { roster },
            income = { incomes[it] ?: 0.0 },
            credits = { wallets[it] ?: 0.0 },
            defeated = { it in defeated },
            applyAlliance = { members, group -> allianceCalls += members to group },
            applyEconomy = { from, to, amount ->
                wallets[from] = wallets.getValue(from) - amount
                wallets[to] = wallets.getValue(to) + amount
                economyCalls += Triple(from, to, amount)
            },
            transferArea = { _, from, to ->
                if (hasUnits) { transfers += Pair(from, to); 1 } else 0
            },
            setFrozen = { team, value -> frozenCalls += team to value },
            setSharedControl = { team, enabled -> sharedCalls += team to enabled },
            createAi = { owner ->
                val ai = nextAi++
                roster = roster + ai
                wallets[ai] = 0.0
                createdAi = ai
                aiRoster += ai
                ai
            },
            isAi = { it in aiRoster },
            sandbox = { sandbox },
            hasUnitsInArea = { _, _ -> hasUnits },
        )
    }

    @Test
    fun ceasefireAndAllianceRequireRecipientConsent() {
        val fixture = Fixture()
        val offer = fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
        assertEquals(PactLevel.WAR, fixture.session.pactOf(1, 2))
        assertTrue(fixture.session.accept(offer.id, 1).isFailure)
        fixture.session.accept(offer.id, 2).getOrThrow()
        assertEquals(PactLevel.NON_AGGRESSION, fixture.session.pactOf(1, 2))
        assertEquals(PactLevel.NON_AGGRESSION, fixture.session.pactOf(2, 1))

        val alliance = fixture.session.propose(2, 3, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(alliance.id, 3).getOrThrow()
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(2, 3))
        assertEquals(1, fixture.allianceCalls.size)
    }

    @Test
    fun identicalPendingOffersAreRejectedAndOffersExpire() {
        val fixture = Fixture()
        fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
        assertIs<IllegalArgumentException>(fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).exceptionOrNull())
        fixture.now = fixture.session.rules.offerTtlTicks + 1
        val later = fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
        fixture.session.accept(later.id, 2).getOrThrow()
        assertEquals(PactLevel.NON_AGGRESSION, fixture.session.pactOf(1, 2))
    }

    @Test
    fun lastRemainingEnemyCannotBePacified() {
        val fixture = Fixture(players = setOf(1, 2))
        assertTrue(fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).isFailure)
        assertTrue(fixture.session.propose(1, 2, OfferKind.ALLIANCE).isFailure)
        assertTrue(fixture.session.propose(1, 2, OfferKind.VASSALAGE).isFailure)
        // Three players: 1 has two enemies, so pacting with 2 is allowed.
        fixture.roster = setOf(1, 2, 3)
        fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
    }

    @Test
    fun vassalageRequiresEconomyGapAndBindsPermanently() {
        val fixture = Fixture()
        assertTrue(fixture.session.propose(3, 1, OfferKind.VASSALAGE).isFailure)
        val offer = fixture.session.propose(1, 2, OfferKind.VASSALAGE, amount = 20).getOrThrow()
        fixture.session.accept(offer.id, 2).getOrThrow()
        assertEquals(1, fixture.session.lordOf(2))
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(1, 2))
        assertTrue(fixture.session.declareWar(2, 1).isFailure)
        assertTrue(fixture.session.declareWar(1, 2).isFailure)
        fixture.session.updateRules(fixture.session.rules.copy(allianceDissolveEnabled = true))
        assertTrue(fixture.session.declareWar(1, 2).isFailure)
    }

    @Test
    fun defeatedPlayerCanBecomeVassalWithoutEconomyGap() {
        val fixture = Fixture(players = setOf(1, 2, 3), incomes = mapOf(1 to 100.0, 2 to 100.0, 3 to 100.0))
        fixture.defeated += 2
        val offer = fixture.session.propose(1, 2, OfferKind.VASSALAGE, amount = 0).getOrThrow()
        fixture.session.accept(offer.id, 2).getOrThrow()
        assertEquals(1, fixture.session.lordOf(2))
    }

    @Test
    fun frozenVassalCannotActAndLordControlsFreeze() {
        val fixture = Fixture()
        val offer = fixture.session.propose(1, 2, OfferKind.VASSALAGE, amount = 25).getOrThrow()
        fixture.session.accept(offer.id, 2).getOrThrow()
        assertTrue(fixture.session.setFrozen(3, 2, true).isFailure)
        fixture.session.setFrozen(1, 2, true).getOrThrow()
        assertTrue(fixture.session.isFrozen(2))
        assertEquals(2 to true, fixture.frozenCalls.last())
        assertTrue(fixture.session.declareWar(2, 3).isFailure)
        assertTrue(fixture.session.transferArea(2, 3, WorldRect(0f, 0f, 1f, 1f)).isFailure)
        assertEquals(2 to false, fixture.sharedCalls.last())
        assertEquals(0, fixture.session.collectVassalTributes())
        assertTrue(fixture.session.transferAreaToNewAi(2, WorldRect(0f, 0f, 1f, 1f)).isFailure)
        fixture.session.setFrozen(1, 2, false).getOrThrow()
        assertFalse(fixture.session.isFrozen(2))
        assertEquals(2 to true, fixture.sharedCalls.last())
        assertEquals(1, fixture.session.collectVassalTributes())
    }

    @Test
    fun economyTransferNeedsAllianceAndCredits() {
        val fixture = Fixture()
        assertTrue(fixture.session.propose(1, 2, OfferKind.ECONOMY_TRANSFER, amount = 50).isFailure)
        val alliance = fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(alliance.id, 2).getOrThrow()
        fixture.wallets[1] = 30.0
        assertTrue(fixture.session.propose(1, 2, OfferKind.ECONOMY_TRANSFER, amount = 50).isFailure)
        val transfer = fixture.session.propose(1, 2, OfferKind.ECONOMY_TRANSFER, amount = 25).getOrThrow()
        fixture.session.accept(transfer.id, 2).getOrThrow()
        assertEquals(5.0, fixture.wallets.getValue(1))
        assertEquals(1_025.0, fixture.wallets.getValue(2))
    }

    @Test
    fun vassalPaysConfiguredShareOfIncome() {
        val fixture = Fixture()
        val offer = fixture.session.propose(1, 2, OfferKind.VASSALAGE, amount = 40).getOrThrow()
        fixture.session.accept(offer.id, 2).getOrThrow()
        val paid = fixture.session.payVassalShare(2).getOrThrow()
        assertEquals(40.0, paid)
        assertEquals(960.0, fixture.wallets.getValue(2))
        assertEquals(1_040.0, fixture.wallets.getValue(1))
        fixture.session.setFrozen(1, 2, true).getOrThrow()
        assertTrue(fixture.session.payVassalShare(2).isFailure)
    }

    @Test
    fun averageTeamCapBlocksOversizedAlliance() {
        val fixture = Fixture(players = setOf(1, 2, 3, 4))
        fixture.session.updateRules(fixture.session.rules.copy(teamCap = TeamCapRule(TeamCapMode.AVERAGE, teamCount = 2)))
        // Cap is 2 players per team; 1+2 is fine.
        val first = fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(first.id, 2).getOrThrow()
        // 3+4 is fine.
        val second = fixture.session.propose(3, 4, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(second.id, 4).getOrThrow()
        // Merging the two pairs would create four members, exceeding the cap of two.
        assertTrue(fixture.session.propose(1, 3, OfferKind.ALLIANCE).isFailure)
    }

    @Test
    fun fixedPlayerCapDoesNotGrowWithRoster() {
        val fixture = Fixture(players = setOf(1, 2, 3, 4, 5, 6))
        val session = fixture.session
        session.updateRules(session.rules.copy(teamCap = TeamCapRule(TeamCapMode.FIXED_PLAYERS, teamCount = 2)))
        val offer = session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        session.accept(offer.id, 2).getOrThrow()
        assertTrue(session.propose(1, 3, OfferKind.ALLIANCE).isFailure)
    }

    @Test
    fun incomeShareCapUsesAuthoritativeIncome() {
        val fixture = Fixture(incomes = mapOf(1 to 300.0, 2 to 200.0, 3 to 500.0, 4 to 0.0))
        fixture.session.updateRules(
            fixture.session.rules.copy(
                teamCap = TeamCapRule(TeamCapMode.INCOME_SHARE, incomeNumerator = 1, incomeDenominator = 2),
            ),
        )
        // 1 and 2 together hold 500 of 1000, exactly 1/2.
        val offer = fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(offer.id, 2).getOrThrow()
        // Adding 3 would be 1000/1000, over the cap.
        assertTrue(fixture.session.propose(1, 3, OfferKind.ALLIANCE).isFailure)
    }

    @Test
    fun areaTransferToNewAiHasNoIncomeBonus() {
        val fixture = Fixture()
        val ai = fixture.session.transferAreaToNewAi(1, WorldRect(0f, 0f, 10f, 10f)).getOrThrow()
        assertEquals(9, ai)
        assertEquals(9, fixture.createdAi)
        assertEquals(0.0, fixture.wallets.getValue(ai))
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(1, ai))
        assertEquals(PactLevel.WAR, fixture.session.pactOf(3, ai))
        assertTrue(fixture.session.transferArea(1, 999, WorldRect(0f, 0f, 10f, 10f)).isFailure)
    }

    @Test
    fun emptyAreaDoesNotCreateAiAndRepeatHandoverReusesOnlyThatDonorsAi() {
        val fixture = Fixture()
        val area = WorldRect(0f, 0f, 10f, 10f)
        fixture.hasUnits = false
        assertTrue(fixture.session.transferAreaToNewAi(1, area).isFailure)
        assertEquals(null, fixture.createdAi)
        fixture.hasUnits = true
        assertEquals(9, fixture.session.transferAreaToNewAi(1, area).getOrThrow())
        assertEquals(9, fixture.session.transferAreaToNewAi(1, area).getOrThrow())
        assertEquals(10, fixture.session.transferAreaToNewAi(2, area).getOrThrow())
        assertEquals(listOf(1 to 9, 1 to 9, 2 to 10), fixture.transfers)
    }

    @Test
    fun sandboxAiAcceptsLastEnemyAllianceAndSharedControl() {
        val fixture = Fixture(players = setOf(1, 2), aiTeams = setOf(2), sandbox = true)
        fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.propose(1, 2, OfferKind.SHARED_CONTROL).getOrThrow()
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(1, 2))
        assertTrue(fixture.session.hasSharedControl(2))
        assertTrue(fixture.session.allOffers().isEmpty())
        assertTrue(fixture.session.propose(1, 2, OfferKind.ECONOMY_TRANSFER, amount = -5).isFailure)
    }

    @Test
    fun normalAiNeedsCeasefireBeforeAllianceAndDeclinesControl() {
        val fixture = Fixture(aiTeams = setOf(2))
        fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        assertEquals(PactLevel.WAR, fixture.session.pactOf(1, 2))
        fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
        assertEquals(PactLevel.NON_AGGRESSION, fixture.session.pactOf(1, 2))
        fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(1, 2))
        fixture.session.propose(1, 2, OfferKind.SHARED_CONTROL).getOrThrow()
        assertFalse(fixture.session.hasSharedControl(2))
        assertTrue(fixture.session.allOffers().isEmpty())
    }

    @Test
    fun newAiJoinsTheDonorsExistingAllies() {
        val fixture = Fixture()
        val offer = fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(offer.id, 2).getOrThrow()
        val ai = fixture.session.transferAreaToNewAi(2, WorldRect(0f, 0f, 10f, 10f)).getOrThrow()
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(1, ai))
        assertTrue(fixture.session.snapshot(3).pacts.any { it.left == 2 && it.right == ai && it.level == PactLevel.ALLIANCE })
    }

    @Test
    fun defeatedRecipientBecomesVassalOnAreaHandover() {
        val fixture = Fixture(players = setOf(1, 2, 3))
        fixture.defeated += 2
        val offer = fixture.session.propose(
            1, 2, OfferKind.TERRITORY_TRANSFER, amount = 10, rect = WorldRect(0f, 0f, 8f, 8f),
        ).getOrThrow()
        fixture.session.accept(offer.id, 2).getOrThrow()
        assertEquals(1, fixture.session.lordOf(2))
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(1, 2))
    }

    @Test
    fun sharedControlOnlyBetweenAllies() {
        val fixture = Fixture()
        assertTrue(fixture.session.propose(1, 2, OfferKind.SHARED_CONTROL).isFailure)
        val alliance = fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(alliance.id, 2).getOrThrow()
        val control = fixture.session.propose(1, 2, OfferKind.SHARED_CONTROL).getOrThrow()
        fixture.session.accept(control.id, 2).getOrThrow()
        assertEquals(listOf(1 to true, 2 to true), fixture.sharedCalls)
    }

    @Test
    fun danglingOfferIsDroppedWhenAnAllianceForms() {
        val fixture = Fixture()
        fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
        val alliance = fixture.session.allOffers().first { it.kind == OfferKind.ALLIANCE }
        fixture.session.accept(alliance.id, 2).getOrThrow()
        assertTrue(fixture.session.allOffers().none { it.kind == OfferKind.NON_AGGRESSION })
    }

    @Test
    fun snapshotFiltersOffersToOneViewer() {
        val fixture = Fixture(players = setOf(1, 2, 3))
        fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
        fixture.session.propose(2, 3, OfferKind.ALLIANCE).getOrThrow()
        assertEquals(1, fixture.session.snapshot(1).offers.size)
        assertEquals(2, fixture.session.snapshot(2).offers.size)
        assertEquals(0, fixture.session.snapshot(3).offers.count { it.from == 1 })
    }

    @Test
    fun defaultRulesAllowPassageAndUseWarNoticeCountdown() {
        val fixture = Fixture(players = setOf(1, 2, 3))
        assertFalse(fixture.session.rules.blockPassage)
        assertEquals(15, fixture.session.rules.warNoticeSeconds)
        val nap = fixture.session.propose(1, 2, OfferKind.NON_AGGRESSION).getOrThrow()
        fixture.session.accept(nap.id, 2).getOrThrow()
        assertEquals(PactLevel.NON_AGGRESSION, fixture.session.pactOf(1, 2))
        // Declaring war schedules a countdown notice first instead of instant ambush.
        assertFalse(fixture.session.declareWar(1, 2).getOrThrow())
        assertEquals(PactLevel.NON_AGGRESSION, fixture.session.pactOf(1, 2))
        assertTrue(fixture.session.warNoticeBetween(1, 2) != null)
        // Before expiry, still in non-aggression.
        fixture.now = 60L * 10L
        assertTrue(fixture.session.tickTimers().isEmpty())
        assertEquals(PactLevel.NON_AGGRESSION, fixture.session.pactOf(1, 2))
        // At expiry, war begins automatically.
        fixture.now = 60L * 15L
        assertEquals(listOf(1 to 2), fixture.session.tickTimers())
        assertEquals(PactLevel.WAR, fixture.session.pactOf(1, 2))
    }

    @Test
    fun allianceFocusAndQuickAidWork() {
        val fixture = Fixture(players = setOf(1, 2, 3))
        val alliance = fixture.session.propose(1, 2, OfferKind.ALLIANCE).getOrThrow()
        fixture.session.accept(alliance.id, 2).getOrThrow()
        // Quick 25% credit aid
        val sent = fixture.session.sendCredits(1, 2, 25).getOrThrow()
        assertEquals(250, sent)
        assertEquals(750.0, fixture.wallets.getValue(1))
        assertEquals(1_250.0, fixture.wallets.getValue(2))
        // Alliance focus target
        fixture.session.setFocusTarget(1, 3).getOrThrow()
        assertEquals(3, fixture.session.snapshot(2).focusTargets.single().targetTeam)
    }

    @Test
    fun dominantHegemonPromptsUnderdogAiToFormCounterAlliance() {
        val fixture = Fixture(
            players = setOf(1, 2, 3, 4),
            incomes = mapOf(1 to 1_000.0, 2 to 150.0, 3 to 150.0, 4 to 150.0),
            aiTeams = setOf(2, 3),
        )
        fixture.session.refreshPowerScores()
        val snapshot = fixture.session.snapshot(4)
        assertEquals(setOf(1), snapshot.hegemonTeams)
        val created = fixture.session.tickAiDiplomacy()
        assertTrue(created.isNotEmpty())
        assertEquals(PactLevel.ALLIANCE, fixture.session.pactOf(2, 3))
    }
}
