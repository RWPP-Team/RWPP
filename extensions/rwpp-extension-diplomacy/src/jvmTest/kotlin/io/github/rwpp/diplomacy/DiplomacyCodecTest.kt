/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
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
        )
        assertEquals(rules, DiplomacyCodec.decodeRules(DiplomacyCodec.encodeRules(rules)))
    }

    @Test
    fun snapshotRoundTripKeepsOffersAndCapabilities() {
        val snapshot = DiplomacySnapshot(
            revision = 12,
            rules = DiplomacyRules(teamCap = TeamCapRule(TeamCapMode.AVERAGE, teamCount = 3)),
            pacts = listOf(PactChange(1, 2, PactLevel.ALLIANCE), PactChange(2, 3, PactLevel.NON_AGGRESSION)),
            offers = listOf(
                Offer(7, 1, 2, OfferKind.TERRITORY_TRANSFER, 5, 10, 20, WorldRect(1f, 2f, 3f, 4f)),
                Offer(8, 2, 1, OfferKind.ALLIANCE, 0, 11, 21),
            ),
            vassalages = listOf(Vassalage(1, 3, 25, true)),
            frozenTeams = setOf(3),
            capabilities = DiplomacyCapabilities(true, false, true, false),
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
