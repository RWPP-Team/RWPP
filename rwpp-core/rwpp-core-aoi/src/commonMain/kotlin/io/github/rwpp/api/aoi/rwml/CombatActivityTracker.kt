/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

/** Last-damage fields sampled from one live native unit. */
internal data class CombatDamageObservation(val victimId: Long, val lastDamagedAt: Int, val attackerId: Long?)

internal data class CombatActivitySnapshot(
    val links: Set<Pair<Long, Long>>,
    val combatIds: Set<Long>,
    val attacks: Set<Pair<Long, Long>>,
)

/**
 * Retains only recent, observed fire relationships. A cached lastAttacker reference is accepted
 * as a new event only when lastDamagedAt advances after this tracker has seen the victim.
 */
internal class CombatActivityTracker(private val retentionTicks: Long = DEFAULT_RETENTION_TICKS) {
    private data class DamageState(val lastDamagedAt: Int, val attackerId: Long?)

    private val lastDamageByVictim = HashMap<Long, DamageState>()

    /** Expiry is exclusive, so an event is active for exactly [retentionTicks] ticks. */
    private val expiresAtTick = HashMap<Pair<Long, Long>, Long>()
    private val attacksExpireAtTick = HashMap<Pair<Long, Long>, Long>()

    init {
        require(retentionTicks > 0)
    }

    fun update(
        tick: Long,
        validIds: Set<Long>,
        observedFireLinks: Iterable<Pair<Long, Long>>,
        damageObservations: Iterable<CombatDamageObservation>,
        directFire: Iterable<Pair<Long, Long>> = emptyList(),
    ): CombatActivitySnapshot {
        require(tick >= 0)
        val valid = validIds.asSequence().filter { it > 0L }.toHashSet()
        lastDamageByVictim.keys.retainAll(valid)
        fun expire(timeline: MutableMap<Pair<Long, Long>, Long>) {
            timeline.entries.removeIf { (pair, expiry) ->
                expiry <= tick || pair.first !in valid || pair.second !in valid
            }
        }
        expire(expiresAtTick)
        expire(attacksExpireAtTick)

        damageObservations.forEach { observation ->
            if (observation.victimId !in valid) return@forEach
            val current = DamageState(observation.lastDamagedAt, observation.attackerId)
            val previous = lastDamageByVictim.put(observation.victimId, current)
            if (previous != null && previous.lastDamagedAt != current.lastDamagedAt) {
                current.attackerId?.takeIf { it in valid }?.let { attacker ->
                    retain(observation.victimId, attacker, tick, valid)
                    retainAttack(attacker, observation.victimId, tick, valid)
                }
            }
        }

        observedFireLinks.forEach { (source, target) -> retain(source, target, tick, valid) }
        directFire.forEach { (source, target) -> retainAttack(source, target, tick, valid) }

        val links = expiresAtTick.asSequence()
            .filter { (_, expiry) -> expiry > tick }
            .map { it.key }
            .sortedWith(PAIR_ORDER)
            .toCollection(LinkedHashSet())
        val combatIds = links.asSequence()
            .flatMap { sequenceOf(it.first, it.second) }
            .toSortedSet()
        return CombatActivitySnapshot(links, combatIds, attacksExpireAtTick.keys.toSet())
    }

    fun clear() {
        lastDamageByVictim.clear()
        expiresAtTick.clear()
        attacksExpireAtTick.clear()
    }

    private fun retain(left: Long, right: Long, tick: Long, valid: Set<Long>) {
        if (left <= 0L || right <= 0L || left == right || left !in valid || right !in valid) return
        val pair = if (left < right) left to right else right to left
        expiresAtTick[pair] = Math.addExact(tick, retentionTicks)
    }

    private fun retainAttack(source: Long, target: Long, tick: Long, valid: Set<Long>) {
        if (source == target || source !in valid || target !in valid) return
        attacksExpireAtTick[source to target] = Math.addExact(tick, retentionTicks)
    }

    private companion object {
        const val DEFAULT_RETENTION_TICKS = 120L
        val PAIR_ORDER = compareBy<Pair<Long, Long>> { it.first }.thenBy { it.second }
    }
}
