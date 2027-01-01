/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License").
 */
package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.buildings.BuildQueueItem
import com.corrodinggames.rts.game.units.buildings.Factory
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.*
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue

private const val PERIOD = 60
private const val WINDOW = 6

// Log mask bits in field order: 1 units, 2 motion, 4 orders, 8 teams, 16 projectiles.
internal data class WorldDigest(val units: Long, val motion: Long, val orders: Long, val teams: Long, val shots: Long) {
    fun differences(other: WorldDigest): Int =
        (if (units != other.units) 1 else 0) or (if (motion != other.motion) 2 else 0) or
            (if (orders != other.orders) 4 else 0) or (if (teams != other.teams) 8 else 0) or
            (if (shots != other.shots) 16 else 0)
}

// A request contains only the frame and a host-issued ticket. A reply can never supply game state.
internal data class WorldCheck(val tick: Int, val ticket: Long, val digest: WorldDigest? = null)
internal object WorldCheckCodec : PayloadCodec<WorldCheck> {
    override fun encode(value: WorldCheck): ByteArray {
        val d = value.digest
        val out = ByteBuffer.allocate(if (d == null) 12 else 52).putInt(value.tick).putLong(value.ticket)
        if (d != null) out.putLong(d.units).putLong(d.motion).putLong(d.orders).putLong(d.teams).putLong(d.shots)
        return out.array()
    }

    override fun decode(payload: ByteArray): WorldCheck {
        require(payload.size == 12 || payload.size == 52)
        val input = ByteBuffer.wrap(payload)
        val tick = input.int
        require(tick > 0 && tick % PERIOD == 0)
        return WorldCheck(tick, input.long, if (!input.hasRemaining()) null else
            WorldDigest(input.long, input.long, input.long, input.long, input.long))
    }
}

internal class PeerWorldChecks {
    private val outstanding = arrayOfNulls<WorldCheck>(WINDOW)
    private var compared = -1
    private var previous = 0
    val differences get() = previous
    private var nextRecovery = 0L
    private var delay = 10L
    private var matches = 0
    fun sent(sample: WorldCheck) {
        outstanding[(sample.tick / PERIOD) % WINDOW] = sample
    }

    fun reset() {
        outstanding.fill(null)
        compared = -1
        previous = 0
        matches = 0
    }

    // Ignore duplicates, stale responses and reports for frames this peer was never sent.
    fun compare(reply: WorldCheck): Int? {
        val sample = outstanding[(reply.tick / PERIOD) % WINDOW] ?: return null
        if (reply.tick <= compared || sample.tick != reply.tick || sample.ticket != reply.ticket) return null
        val diff = sample.digest!!.differences(reply.digest ?: return null)
        val persistent = if (reply.tick - compared == PERIOD) previous and diff else 0
        compared = reply.tick
        previous = diff
        if (diff == 0) {
            if (++matches >= 10) delay = 10
        } else matches = 0
        return persistent
    }

    fun allowRecovery(now: Long): Boolean {
        if (nextRecovery != 0L && now - nextRecovery < 0) return false
        nextRecovery = now + delay * 1_000_000_000L
        delay = minOf(120L, delay * 2)
        return true
    }
}

/** Sample only completed simulation steps. Net callbacks never touch the world or run a save. */
internal object RoomWorldSync {
    val key = PayloadKey("rwpp:world-check", 1, PacketDirection.BIDIRECTIONAL, WorldCheckCodec, 52)
    private val log by lazy { logger() }
    private val trace = java.lang.Boolean.getBoolean("rwpp.sync.log")
    @Volatile private var active = false
    private lateinit var net: Net
    private val inbox = ArrayBlockingQueue<Pair<Connection, WorldCheck>>(256)
    private val checks = WeakHashMap<Connection, PeerWorldChecks>()
    private val history = arrayOfNulls<WorldCheck>(WINDOW)
    private val pending = arrayOfNulls<WorldCheck>(WINDOW)
    private var ticket = 0L
    private var lastTick = -1
    private var scheduledAt = -1
    private var lastSave = -1
    private var network = WeakReference<NetworkEngine>(null)
    private var server = WeakReference<Connection>(null)
    private var cooldown = 0L
    @Volatile private var resetRequested = false

    fun install(owner: EventOwner, transport: Net) {
        net = transport
        active = true
        net.payloadRegistry.register(owner, key) { peer, message ->
            if (active && peer != null && enabled(RwppRoomProtocol.movementOptions)) inbox.offer(peer to message)
        }
        // Owners close in reverse order. Stop the simulation hook before unregistering the route.
        owner.own(AutoCloseable {
            active = false
            clear()
        })
    }

    fun clear() {
        resetRequested = true
        inbox.clear()
    }

    internal fun enabled(options: RwppRoomOptions) = options.hybridSync && !options.aoiEnabled

    fun afterTick(engine: GameEngine) {
        if (!active || !enabled(RwppRoomProtocol.movementOptions)) return
        val n = engine.networkEngine ?: return
        if (!n.networked || !n.gameStarted || engine.replayEngine?.isPlayingReplay == true ||
            ProtectedSessionBridge.current.nativeHost || ProtectedSessionBridge.current.nativeGuest) return
        val tick = engine.simulationTick
        val client = if (n.isServer) null else n.clientConnection ?: return
        val changed = resetRequested || network.get() !== n || server.get() !== client || tick < lastTick
        if (changed || n.resyncCount != lastSave) {
            if (changed) {
                checks.clear()
                cooldown = 0
            } else checks.values.forEach { it.reset() }
            scheduledAt = -1
            resetRequested = false
            network = WeakReference(n)
            server = WeakReference(client)
            history.fill(null)
            pending.fill(null)
            lastSave = n.resyncCount
            lastTick = -1
            inbox.clear()
        }
        if (tick <= 0 || tick == lastTick) return
        lastTick = tick
        try {
            if (tick % PERIOD == 0) {
                val current = WorldCheck(tick, ++ticket, sampleWorld())
                if (n.isServer) {
                    val request = current.copy(digest = null)
                    for (p in n.connections) {
                        val peer = p as? Connection ?: continue
                        if (!eligible(n, peer)) continue
                        try {
                            net.sendPayloadToClient(peer, key, request)
                            checks.getOrPut(peer) { PeerWorldChecks() }.sent(current)
                        } catch (failure: Exception) {
                            log.debug("World check peer left", failure)
                        }
                    }
                } else {
                    val slot = tick / PERIOD % WINDOW
                    history[slot] = current
                    pending[slot]?.takeIf { it.tick == tick }?.let { reply(it, current) }
                    pending[slot] = null
                }
            }
            if (inbox.isEmpty()) return
            repeat(256) {
                val (peer, msg) = inbox.poll() ?: return
                if (n.isServer) {
                    if (!active) return
                    val state = checks[peer] ?: return@repeat
                    if (!eligible(n, peer) || !n.connections.contains(peer)) return@repeat
                    val mask = state.compare(msg) ?: return@repeat
                    if (trace) log.info("World check tick={} peer={} diff={} persistent={}",
                        msg.tick, peer.id, state.differences, mask)
                    if (mask == 0 || peer.resyncRequested || n.quickResyncPending) return@repeat
                    val now = System.nanoTime()
                    // Coalesce all affected players into one pending save. Never trust guest input
                    // to trigger unbounded global saves or to identify another player.
                    val joining = scheduledAt >= 0 && tick - scheduledAt < PERIOD
                    if (!joining && cooldown != 0L && now - cooldown < 0) return@repeat
                    if (!state.allowRecovery(now)) return@repeat
                    // Schedule a native save at the shared command barrier. Only the flagged peer
                    // receives the host save. The engine also rebuilds local caches on the other peers.
                    if (!joining) {
                        n.requestQuickResync()
                        scheduledAt = tick
                        cooldown = now + 5_000_000_000L
                    }
                    peer.resyncRequested = true
                    log.warn("Persistent world drift tick={} peer={} mask={}, queued authoritative resync",
                        msg.tick, peer.id, mask)
                } else if (peer === client && msg.digest == null) {
                    val slot = msg.tick / PERIOD % WINDOW
                    if (msg.tick > tick && msg.tick - tick <= PERIOD * WINDOW) pending[slot] = msg
                    else history[slot]?.takeIf { it.tick == msg.tick }?.let { reply(msg, it) }
                }
            }
        } catch (failure: Exception) {
            if (active) log.warn("RWPP world check failed at tick $tick", failure)
        }
    }

    private fun eligible(n: NetworkEngine, p: Connection) =
        p.connected && p.isOpen && !p.isRelay && p.player != null && RwppRoomProtocol.eligiblePeer(n, p)

    private fun reply(request: WorldCheck, local: WorldCheck) {
        if (active) net.sendPayloadToServer(key, request.copy(digest = local.digest))
    }

    // Mix each entity independently before summing. Reloading a save may reorder native lists.
    private fun mix(hash: Long, value: Long) = (hash xor value) * -7046029254386353131L
    private fun mix(hash: Long, value: Int) = mix(hash, value.toLong())
    private fun mix(hash: Long, value: Float) = mix(hash, value.toBits())
    private fun finish(hash: Long): Long {
        val a = mix(hash, hash ushr 31)
        return a xor (a ushr 27)
    }

    private fun sampleWorld(): WorldDigest {
        val list = GameUnit.unitList
        val items = list.items()
        var units = 0L
        var motion = 0L
        var orders = 0L
        for (i in 0 until list.size) {
            val u = items[i]
            val id = u.id
            var h = mix(id, u.team?.teamId ?: -1)
            h = mix(h, u.unitTypeInterface?.internalName?.hashCode() ?: 0)
            h = mix(mix(mix(h, u.hp), u.maxHp), u.shield)
            h = mix(mix(mix(h, u.buildProgress), u.ammo), u.energy)
            h = mix(h, u.transportedBy?.id ?: 0L)
            val turrets = u.turrets
            if (turrets != null) for (turret in turrets) {
                if (turret == null) continue
                h = mix(mix(h, turret.reloadTimer), turret.warmupTimer)
                h = mix(h, turret.target?.id ?: 0L)
            }
            units += finish(mix(h, if (u.dead) 1 else 0))
            h = mix(mix(mix(mix(id, u.x), u.y), u.height), u.angle)
            h = mix(mix(mix(h, u.speedX), u.speedY), u.moveThrottle)
            h = mix(mix(h, u.pendingPushX), u.pendingPushY)
            motion += finish(mix(h, if (u.reversing) 1 else 0))
            if (u !is OrderableUnit) continue
            h = mix(mix(id, u.attackTarget?.id ?: 0L), u.attackMode?.ordinal ?: -1)
            h = mix(mix(h, u.techLevel), u.pathNodesChecksum)
            val count = u.waypointCount
            h = mix(h, count)
            for (j in 0 until count) {
                val wp = u.getWaypoint(j) ?: continue
                h = mix(mix(h, wp.type?.ordinal ?: -1), wp.targetUnit?.id ?: 0L)
                h = mix(mix(h, wp.targetX), wp.targetY)
                h = mix(mix(h, wp.unitType?.internalName?.hashCode() ?: 0), wp.buildTechLevel)
            }
            if (u is Factory) {
                val queue = u.queuedItems
                h = mix(h, queue.size)
                for (index in queue.indices) {
                    val item = queue[index] as? BuildQueueItem ?: continue
                    h = mix(h, item.actionId?.id?.hashCode() ?: 0)
                    h = mix(mix(h, item.buildCount), item.progress)
                    h = mix(h, item.unitType?.internalName?.hashCode() ?: 0)
                }
            }
            orders += finish(h)
        }
        var teams = 0L
        for (i in 0 until Team.totalTeamSlots) {
            val team = Team.getTeam(i) ?: continue
            var h = mix(mix(i.toLong(), team.allyTeam), team.credits.toBits())
            h = mix(h, if (team.defeated) 1 else 0)
            teams += finish(mix(h, if (team.wipedOut) 1 else 0))
        }
        var shots = 0L
        for (obj in Projectile.allProjectiles) {
            val shot = obj as? Projectile ?: continue
            var h = mix(mix(shot.id, shot.sourceUnit?.id ?: 0L), shot.targetUnit?.id ?: 0L)
            h = mix(mix(mix(mix(h, shot.x), shot.y), shot.height), shot.lifeTimer)
            shots += finish(mix(mix(h, shot.targetX), shot.targetY))
        }
        return WorldDigest(units, motion, orders, teams, shots)
    }
}
