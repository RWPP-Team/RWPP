/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DiplomacyCodecTest {
    @Test
    fun rulesRoundTrip() {
        val rules = DiplomacyRules(
            alliancesEnabled = false,
            allianceDissolveEnabled = false,
            teamCap = TeamCapRule(TeamCapMode.INCOME_SHARE, teamCount = 6, incomeNumerator = 3, incomeDenominator = 7),
            vassalEconomyGapPercent = 40,
            offerTtlTicks = 9_999,
            blockPassage = true,
            warNoticeSeconds = 25,
        )
        assertEquals(rules, DiplomacyCodec.decodeRules(DiplomacyCodec.encodeRules(rules)))
    }

    @Test
    fun snapshotRoundTripKeepsOffersAndCapabilities() {
        val snapshot = DiplomacySnapshot(
            revision = 12,
            currentTick = 1_234L,
            rules = DiplomacyRules(teamCap = TeamCapRule(TeamCapMode.AVERAGE, teamCount = 3)),
            players = listOf(1, 2, 3),
            pacts = listOf(
                PactChange(1, 2, PactLevel.ALLIANCE),
                PactChange(2, 3, PactLevel.NON_AGGRESSION),
            ),
            offers = listOf(
                Offer(7, 1, 2, OfferKind.TERRITORY_TRANSFER, 5, 10, 20, WorldRect(1f, 2f, 3f, 4f)),
                Offer(8, 2, 1, OfferKind.ALLIANCE, 0, 11, 21),
            ),
            vassalages = listOf(Vassalage(1, 3, 25, true)),
            frozenTeams = setOf(3),
            capabilities = DiplomacyCapabilities(true, false, true, false),
            warNotices = listOf(WarNotice(1, 2, 1, 2_134L)),
            focusTargets = listOf(AllianceFocus(1, 3, 1)),
            powerScores = listOf(PowerScore(1, 500), PowerScore(2, 400), PowerScore(3, 900)),
            hegemonTeams = setOf(3),
            chronicle = listOf(ChronicleEvent(1L, 1_200L, "rwpp.diplomacy.chronicle.alliance", 1, 2, 0)),
        )
        val decoded = DiplomacyCodec.decodeSnapshot(DiplomacyCodec.encodeSnapshot(snapshot))
        assertEquals(snapshot, decoded)
    }

    @Test
    fun requestRoundTripAndTruncationFail() {
        val request = DiplomacyRequest(DiplomacyOp.PROPOSE_AREA_TRANSFER, 1, 2, 0, 0, WorldRect(0f, 0f, 2f, 2f))
        val bytes = DiplomacyCodec.encodeRequest(request)
        assertEquals(request, DiplomacyCodec.decodeRequest(bytes))
        assertFailsWith<IllegalArgumentException> { DiplomacyCodec.decodeRequest(bytes.copyOf(bytes.size - 1)) }
        assertFailsWith<IllegalArgumentException> { DiplomacyCodec.decodeSnapshot(byteArrayOf(1, 2, 3)) }
        assertTrue(DiplomacyCodec.encodeRules(DiplomacyRules()).isNotEmpty())
    }
}
