/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hud

import io.github.rwpp.mixin.hud.NativeEndGamePopupMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EndGameSummaryTest {

    @Test
    fun nativeEndGamePopupMixinSuppressesUpdatePaintAndStatsCreationWithoutSelfDescriptors() {
        val forbidden = setOf(
            "com.corrodinggames.rts.gameFramework.gui.EndGamePopup",
            "com.corrodinggames.rts.gameFramework.gui.PostBattleStatsInterface",
        )
        for (method in NativeEndGamePopupMixin::class.java.declaredMethods) {
            val referenced = method.parameterTypes.map { it.name } + method.returnType.name
            assertTrue(
                referenced.none { it in forbidden },
                "NativeEndGamePopupMixin.${method.name} must not expose target classes in JVM descriptor: $referenced",
            )
        }

        val target = "com/corrodinggames/rts/gameFramework/gui/EndGamePopup"
        val loader = javaClass.classLoader
        val source = loader.getResourceAsStream("$target.class")!!.use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(NativeEndGamePopupMixin::class.java)
            val node = ClassNode().also {
                ClassReader(AsmProcessor().transform(target, source, loader)).accept(it, 0)
            }

            fun invokesHook(methodName: String, desc: String, hookName: String): Boolean {
                val method = node.methods.firstOrNull { it.name == methodName && it.desc == desc } ?: return false
                return method.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
                    it.owner == "io/github/rwpp/mixin/hud/NativeEndGamePopupMixin" && it.name == hookName
                }
            }

            assertTrue(invokesHook("update", "(F)V", "suppressUpdate"))
            assertTrue(invokesHook("paint", "(F)V", "suppressPaint"))
            assertTrue(invokesHook("createStatsInterface", "()V", "suppressLegacyStatsInterface"))
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun visibilityOutcomeAndCampaignAdvanceRulesMatchNativeSemantics() {
        assertFalse(shouldShowEndGameSummary(victoryScreenShown = false, defeatScreenShown = false, skipEndGamePopup = false))
        assertTrue(shouldShowEndGameSummary(victoryScreenShown = true, defeatScreenShown = false, skipEndGamePopup = false))
        assertTrue(shouldShowEndGameSummary(victoryScreenShown = false, defeatScreenShown = true, skipEndGamePopup = false))
        assertFalse(shouldShowEndGameSummary(victoryScreenShown = true, defeatScreenShown = false, skipEndGamePopup = true))

        assertNull(resolveEndGameOutcome(victoryScreenShown = false, defeatScreenShown = false, isReplay = false, isObserver = false))
        assertEquals(
            EndGameOutcome.VICTORY,
            resolveEndGameOutcome(victoryScreenShown = true, defeatScreenShown = false, isReplay = false, isObserver = false),
        )
        assertEquals(
            EndGameOutcome.DEFEAT,
            resolveEndGameOutcome(victoryScreenShown = false, defeatScreenShown = true, isReplay = false, isObserver = false),
        )
        assertEquals(
            EndGameOutcome.REPLAY_FINISHED,
            resolveEndGameOutcome(victoryScreenShown = true, defeatScreenShown = false, isReplay = true, isObserver = false),
        )
        assertEquals(
            EndGameOutcome.OBSERVED_FINISHED,
            resolveEndGameOutcome(victoryScreenShown = true, defeatScreenShown = false, isReplay = false, isObserver = true),
        )

        // Campaign next level is only offered on non-multiplayer, non-replay victories with a next map.
        assertTrue(
            canAdvanceNextCampaignLevel(
                multiplayer = false,
                isReplay = false,
                victoryScreenShown = true,
                defeatScreenShown = false,
                nextMapPath = "maps/normal/l002;test.tmx",
            )
        )
        assertFalse(
            canAdvanceNextCampaignLevel(
                multiplayer = false,
                isReplay = false,
                victoryScreenShown = false,
                defeatScreenShown = true,
                nextMapPath = "maps/normal/l002;test.tmx",
            )
        )
        assertFalse(
            canAdvanceNextCampaignLevel(
                multiplayer = true,
                isReplay = false,
                victoryScreenShown = true,
                defeatScreenShown = false,
                nextMapPath = "maps/normal/l002;test.tmx",
            )
        )
        assertFalse(
            canAdvanceNextCampaignLevel(
                multiplayer = false,
                isReplay = true,
                victoryScreenShown = true,
                defeatScreenShown = false,
                nextMapPath = "maps/normal/l002;test.tmx",
            )
        )
        assertFalse(
            canAdvanceNextCampaignLevel(
                multiplayer = false,
                isReplay = false,
                victoryScreenShown = true,
                defeatScreenShown = false,
                nextMapPath = null,
            )
        )
    }

    @Test
    fun mergeHistorySeriesPointsSumsSteppedStreamsSafelyWhenLengthsDiffer() {
        val streamA = listOf(
            EndGameHistoryPoint(0, 100),
            EndGameHistoryPoint(5_000, 250),
            EndGameHistoryPoint(15_000, 400),
            EndGameHistoryPoint(30_000, 600),
        )
        // Stream B terminates much earlier than stream A (the exact case that loops in vanilla interpolation).
        val streamB = listOf(
            EndGameHistoryPoint(0, 50),
            EndGameHistoryPoint(10_000, 150),
        )

        val merged = mergeHistorySeriesPoints(listOf(streamA, streamB))
        assertEquals(
            listOf(
                EndGameHistoryPoint(0, 150),
                EndGameHistoryPoint(5_000, 300),
                EndGameHistoryPoint(10_000, 400),
                EndGameHistoryPoint(15_000, 550),
                EndGameHistoryPoint(30_000, 750),
            ),
            merged,
        )
    }

    @Test
    fun chartDatasetComputesBoundsRelativeSlicesAndStepLookup() {
        val s1 = EndGameHistorySeries(
            key = "p_0",
            label = "Alpha",
            colorArgb = 0xFF00FF00.toInt(),
            allyTeam = 0,
            isLocal = true,
            points = listOf(
                EndGameHistoryPoint(0, 0),
                EndGameHistoryPoint(10_000, 300),
                EndGameHistoryPoint(20_000, 600),
            ),
        )
        val s2 = EndGameHistorySeries(
            key = "p_1",
            label = "Bravo",
            colorArgb = 0xFFFF0000.toInt(),
            allyTeam = 1,
            isLocal = false,
            points = listOf(
                EndGameHistoryPoint(0, 0),
                EndGameHistoryPoint(10_000, 100),
                EndGameHistoryPoint(20_000, 200),
            ),
        )

        val dataset = buildEndGameChartDataset(EndGameChartMetric.TOTAL_VALUE, listOf(s1, s2))
        assertTrue(dataset.hasData)
        assertEquals(0, dataset.minValue)
        assertEquals(600, dataset.maxValue)
        assertEquals(20_000, dataset.maxTimeMs)
        assertEquals(300, s1.valueAtTime(15_000))
        assertEquals(100, s2.valueAtTime(15_000))

        // At t = 0 both are 0 -> zero fractions, never NaN.
        val slice0 = dataset.relativeSlices[dataset.sliceIndexAtTime(0)]
        assertEquals(0f, slice0.fractions[0])
        assertEquals(0f, slice0.fractions[1])
        assertFalse(slice0.fractions.any { it.isNaN() })

        // At t = 15s (slice at 10s): 300 vs 100 -> 0.75 vs 0.25.
        val slice15 = dataset.relativeSlices[dataset.sliceIndexAtTime(15_000)]
        assertTrue(abs(slice15.fractions[0] - 0.75f) < 1e-4f)
        assertTrue(abs(slice15.fractions[1] - 0.25f) < 1e-4f)
        assertTrue(abs(slice15.fractions.sum() - 1.0f) < 1e-4f)
    }

    @Test
    fun allianceAggregationExcludesSpectatorsAndFormatsValues() {
        val players = listOf(
            EndGamePlayerRow(
                teamId = 0, allyTeam = 0, allyLetter = "A", name = "P1", colorArgb = 0xFF00AAFF.toInt(),
                isLocal = true, isAI = false, isSpectator = false, eliminated = false,
                unitsKilled = 20, buildingsKilled = 5, experimentalsKilled = 1,
                unitsLost = 7, buildingsLost = 1, experimentalsLost = 0,
                credits = 1500.0, income = 85,
            ),
            EndGamePlayerRow(
                teamId = 1, allyTeam = 0, allyLetter = "A", name = "AI1", colorArgb = 0xFF00FFAA.toInt(),
                isLocal = false, isAI = true, isSpectator = false, eliminated = true,
                unitsKilled = 10, buildingsKilled = 2, experimentalsKilled = 0,
                unitsLost = 15, buildingsLost = 4, experimentalsLost = 1,
                credits = 200.0, income = 0,
            ),
            EndGamePlayerRow(
                teamId = 2, allyTeam = 1, allyLetter = "B", name = "Enemy", colorArgb = 0xFFFF4444.toInt(),
                isLocal = false, isAI = true, isSpectator = false, eliminated = true,
                unitsKilled = 22, buildingsKilled = 5, experimentalsKilled = 1,
                unitsLost = 30, buildingsLost = 7, experimentalsLost = 1,
                credits = 0.0, income = 0,
            ),
            EndGamePlayerRow(
                teamId = 3, allyTeam = 99, allyLetter = "SPEC", name = "Caster", colorArgb = 0xFF888888.toInt(),
                isLocal = false, isAI = false, isSpectator = true, eliminated = false,
                unitsKilled = 0, buildingsKilled = 0, experimentalsKilled = 0,
                unitsLost = 0, buildingsLost = 0, experimentalsLost = 0,
                credits = 0.0, income = 0,
            ),
        )

        val alliances = aggregateAllianceRows(players)
        assertEquals(2, alliances.size)
        val teamA = alliances[0]
        assertEquals(0, teamA.allyTeam)
        assertEquals(2, teamA.memberCount)
        assertFalse(teamA.eliminated)
        assertEquals(30, teamA.unitsKilled)
        assertEquals(7, teamA.buildingsKilled)
        assertEquals(1, teamA.experimentalsKilled)
        assertEquals(22, teamA.unitsLost)
        assertEquals(85, teamA.income)

        assertEquals("05:07", formatEndGameDuration(307_000L))
        assertEquals("1:02:03", formatEndGameDuration(3_723_000L))
        assertEquals("+\$1,250", formatEndGameMetricValue(EndGameChartMetric.INCOME, 1250))
        assertEquals("\$45,000", formatEndGameMetricValue(EndGameChartMetric.TOTAL_VALUE, 45000))
        assertEquals("+\$1.5k", formatEndGameCompactAxisValue(EndGameChartMetric.INCOME, 1500))
        assertEquals("\$2.5M", formatEndGameCompactAxisValue(EndGameChartMetric.TOTAL_VALUE, 2_500_000))
        assertEquals("∞", formatEndGameKdRatio(kills = 5, losses = 0))
        assertEquals("0.00", formatEndGameKdRatio(kills = 0, losses = 0))
        assertEquals("2.50", formatEndGameKdRatio(kills = 5, losses = 2))
    }
}
