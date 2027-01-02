/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License").
 */
package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.gameFramework.GameObject
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import java.nio.ByteBuffer

// The existing world-check route is capped at 52 bytes, including tick and ticket.
// A negative ticket asks for a compact index alongside the ordinary digest. Older
// peers just echo the ticket. They never receive the additional correction forms.
internal sealed interface WorldDetail {
    val size: Int
    fun write(out: ByteBuffer)
}

internal class WorldIndex(val bins: ByteArray = ByteArray(32)) : WorldDetail {
    init { require(bins.size == 32) }
    override val size get() = 44
    override fun write(out: ByteBuffer) { out.put(bins) }

    fun add(id: Long, value: Int, tick: Int) {
        val slot = bin(id)
        // Vary the fold each sample so a collision cannot permanently mask a mismatch.
        var h = (value xor tick) * -1640531527
        h = (h xor (h ushr 16)) * -2048144789
        bins[slot] = (bins[slot] + (h ushr 24)).toByte()
    }

    fun differs(other: WorldIndex, id: Long) = bins[bin(id)] != other.bins[bin(id)]
    private fun bin(id: Long) = id.hashCode() and 31
}

internal data class UnitSample(
    val id: Long, val identity: Int, val x: Float, val y: Float,
    val hp: Float, val shield: Float, val energy: Int, val ammo: Int,
) : WorldDetail {
    override val size get() = 48
    override fun write(out: ByteBuffer) {
        out.putLong(id).putInt(identity).putFloat(x).putFloat(y).putFloat(hp)
            .putFloat(shield).putInt(energy).putInt(ammo)
    }

    init {
        require(id > 0 && x.isFinite() && y.isFinite() && hp.isFinite() &&
            shield.isFinite())
    }

    companion object {
        fun identity(unit: GameUnit) =
            31 * (unit.unitTypeInterface?.internalName?.hashCode() ?: 0) + (unit.team?.teamId ?: -1)
    }
}

internal data class CreditSample(val team: Int, val credits: Double) : WorldDetail {
    override val size get() = 24
    override fun write(out: ByteBuffer) { out.putInt(team).putDouble(credits) }
    init { require(team >= 0 && credits.isFinite()) }
}

internal const val MAX_PATCHES = 16
internal const val MAX_SAMPLE_AGE = WORLD_PERIOD - 1

// A correction refers to a *past* common frame. Preserve subsequent damage, income
// and movement. Never roll an advancing client back to a stale coordinate.
internal fun corrected(live: Float, sampled: Float, host: Float): Float =
    if (sampled == host) live else if (live == sampled) host else live + (host - sampled)

internal class WorldSamples(val tick: Int) {
    val index = WorldIndex()
    private val units = LinkedHashMap<Long, UnitSample>()
    private val funds = LinkedHashMap<Int, CreditSample>()
    private val applied = HashSet<Long>()
    var ticket = 0L

    fun capture(u: GameUnit) {
        if (u.id <= 0 || u.dead || u.removed || u.hp <= 0f) return
        val sample = UnitSample(u.id, UnitSample.identity(u), u.x, u.y, u.hp, u.shield, u.energy, u.ammo)
        units[u.id] = sample
        index.add(u.id, sample.hashCode(), tick)
    }

    fun capture(team: Int, credits: Double) {
        val sample = CreditSample(team, credits)
        funds[team] = sample
        index.add(team.inv().toLong(), sample.hashCode(), tick)
    }

    fun changes(remote: WorldIndex, mask: Int, start: Int): List<WorldDetail> {
        val result = ArrayList<WorldDetail>(MAX_PATCHES)
        if (mask and 8 != 0) for ((id, sample) in funds) {
            if (index.differs(remote, id.inv().toLong())) result.add(sample)
            if (result.size == MAX_PATCHES) return result
        }
        if (mask and 3 != 0 && units.isNotEmpty()) {
            val offset = start.mod(units.size)
            var cursor = units.values.iterator()
            repeat(offset) { cursor.next() }
            repeat(units.size) {
                if (!cursor.hasNext()) cursor = units.values.iterator()
                val sample = cursor.next()
                if (index.differs(remote, sample.id)) result.add(sample)
                if (result.size == MAX_PATCHES) return result
            }
        }
        return result
    }

    fun apply(engine: RWGameEngine, check: WorldCheck): Boolean {
        if (check.ticket >= 0 || check.ticket != ticket || check.tick != tick ||
            engine.simulationTick - tick !in 0..MAX_SAMPLE_AGE || applied.size >= MAX_PATCHES) return false
        when (val host = check.detail) {
            is CreditSample -> {
                val old = funds[host.team] ?: return false
                if (!applied.add(host.team.inv().toLong()) || old == host) return false
                val team = Team.getTeam(host.team) ?: return false
                val updated = if (team.credits == old.credits) host.credits
                    else team.credits + (host.credits - old.credits)
                if (!updated.isFinite()) return false
                team.credits = updated
            }
            is UnitSample -> {
                val old = units[host.id] ?: return false
                if (!applied.add(host.id) || old == host || old.identity != host.identity) return false
                val u = GameObject.getUnitFromId(host.id, true) ?: return false
                if (u.dead || u.removed || u.hp <= 0f || UnitSample.identity(u) != host.identity) return false
                val oldX = u.x
                val oldY = u.y
                val x = corrected(oldX, old.x, host.x)
                val y = corrected(oldY, old.y, host.y)
                val hp = corrected(u.hp, old.hp, host.hp)
                val shield = corrected(u.shield, old.shield, host.shield)
                if (hp.isFinite() && hp > 0f) u.hp = hp
                if (shield.isFinite()) u.shield = shield
                if (u.energy == old.energy) u.energy = host.energy
                if (u.ammo == old.ammo) u.ammo = host.ammo
                if ((oldX != x || oldY != y) && x.isFinite() && y.isFinite()) {
                    u.x = x
                    u.y = y
                    engine.unitGeoIndex.updateUnitBucket(u)
                    ProtectedSessionBridge.current.smoothWorldCorrection(u, oldX, oldY)
                }
            }
            else -> return false
        }
        return true
    }
}
