/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.movement

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min

internal data class VanillaReverseUnit(
    val id: Long,
    val x: Float,
    val y: Float,
    val reverseSpeedPercentage: Float,
    val ignoresBody: Boolean,
)

internal data class VanillaReverseCommand(
    val unitIds: List<Long>,
    val targetX: Float,
    val targetY: Float,
    val queued: Boolean,
)

/**
 * Pure fallback planner used ONLY in mixed multiplayer rooms containing unmodded vanilla clients.
 *
 * Emits 100% standard `MOVE` orders matching vanilla `OrderableUnit.updateMoveThrottle` reverse
 * constraints:
 * - `reverseSpeedPercentage > 0.95`: native reverses at any distance even in groups -> 1 grouped MOVE.
 * - `0.40 < reverseSpeedPercentage <= 0.95`: native requires single-unit formation
 *   (`formationSlotCount <= 1 && inFormation`) and short distance/path-node hops -> individual
 *   queued MOVE waypoints spaced safely under each native distance tier.
 * - `<= 0.40` or body-ignoring: grouped into 1 ordinary MOVE so squad members are not left behind.
 */
internal object VanillaReverseMovePlanner {
    private const val UNRESTRICTED_THRESHOLD = 0.95f
    private const val TIER_HIGH_THRESHOLD = 0.87f
    private const val TIER_MID_THRESHOLD = 0.70f
    private const val TIER_LOW_THRESHOLD = 0.40f

    private const val STEP_HIGH = 400f
    private const val STEP_MID = 150f
    private const val STEP_LOW = 75f
    private const val MIN_MOVE_DISTANCE = 1f

    const val DEFAULT_MAX_COMMANDS = 32
    private const val MAX_HOPS_PER_UNIT = 12

    fun safeNativeReverseStep(reverseSpeedPercentage: Float): Float? = when {
        reverseSpeedPercentage > UNRESTRICTED_THRESHOLD -> null
        reverseSpeedPercentage > TIER_HIGH_THRESHOLD -> STEP_HIGH
        reverseSpeedPercentage > TIER_MID_THRESHOLD -> STEP_MID
        reverseSpeedPercentage > TIER_LOW_THRESHOLD -> STEP_LOW
        else -> 0f
    }

    fun plan(
        units: List<VanillaReverseUnit>,
        targetX: Float,
        targetY: Float,
        mapWidth: Float,
        mapHeight: Float,
        initialQueued: Boolean,
        maxCommands: Int = DEFAULT_MAX_COMMANDS,
    ): List<VanillaReverseCommand> {
        if (units.isEmpty() || !targetX.isFinite() || !targetY.isFinite() || maxCommands <= 0) return emptyList()
        val clampedTargetX = clampCoordinate(targetX, mapWidth)
        val clampedTargetY = clampCoordinate(targetY, mapHeight)

        val groupedIds = ArrayList<Long>()
        val restricted = ArrayList<Pair<VanillaReverseUnit, Float>>()

        for (unit in units) {
            if (!unit.x.isFinite() || !unit.y.isFinite()) continue
            val step = if (unit.ignoresBody) 0f else safeNativeReverseStep(unit.reverseSpeedPercentage)
            if (step == null || step <= 0f) {
                groupedIds += unit.id
            } else {
                restricted += unit to step
            }
        }

        val result = ArrayList<VanillaReverseCommand>()
        var remainingBudget = maxCommands
        if (groupedIds.isNotEmpty() && remainingBudget > 0) {
            result += VanillaReverseCommand(groupedIds, clampedTargetX, clampedTargetY, initialQueued)
            remainingBudget--
        }
        if (restricted.isEmpty() || remainingBudget <= 0) return result

        // Reserve one slot for overflow units if there are more restricted units than budget.
        val individualLimit = if (restricted.size > remainingBudget) {
            (remainingBudget - 1).coerceAtLeast(0)
        } else {
            restricted.size
        }
        val individualUnits = restricted.take(individualLimit)
        val overflowUnits = restricted.drop(individualLimit)

        if (individualUnits.isNotEmpty()) {
            val budgetForIndividuals = remainingBudget - if (overflowUnits.isNotEmpty()) 1 else 0
            val maxHopsPerUnit = (budgetForIndividuals / individualUnits.size).coerceIn(1, MAX_HOPS_PER_UNIT)
            var extraHops = budgetForIndividuals - maxHopsPerUnit * individualUnits.size

            for ((unit, step) in individualUnits) {
                val dx = clampedTargetX - unit.x
                val dy = clampedTargetY - unit.y
                val dist = hypot(dx, dy)
                if (dist < MIN_MOVE_DISTANCE) {
                    result += VanillaReverseCommand(listOf(unit.id), clampedTargetX, clampedTargetY, initialQueued)
                    continue
                }
                val neededHops = ceil(dist / step).toInt().coerceAtLeast(1)
                val allowedHops = if (neededHops > maxHopsPerUnit && extraHops > 0) {
                    val bonus = min(extraHops, min(neededHops, MAX_HOPS_PER_UNIT) - maxHopsPerUnit)
                    extraHops -= bonus
                    maxHopsPerUnit + bonus
                } else {
                    maxHopsPerUnit
                }
                val hopCount = min(neededHops, allowedHops)
                for (hop in 1..hopCount) {
                    val hopDist = if (hop == hopCount && neededHops <= allowedHops) dist else min(dist, hop * step)
                    val ratio = hopDist / dist
                    val px = clampCoordinate(unit.x + dx * ratio, mapWidth)
                    val py = clampCoordinate(unit.y + dy * ratio, mapHeight)
                    result += VanillaReverseCommand(
                        unitIds = listOf(unit.id),
                        targetX = px,
                        targetY = py,
                        queued = initialQueued || hop > 1,
                    )
                }
            }
        }

        if (overflowUnits.isNotEmpty()) {
            result += VanillaReverseCommand(
                unitIds = overflowUnits.map { it.first.id },
                targetX = clampedTargetX,
                targetY = clampedTargetY,
                queued = initialQueued,
            )
        }
        return result
    }

    private fun clampCoordinate(value: Float, extent: Float): Float {
        if (!extent.isFinite() || extent <= 1f) return value.coerceAtLeast(0f)
        return value.coerceIn(0f, extent - 1f)
    }
}
