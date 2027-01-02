/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License").
 */
package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.RWGameEngine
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

internal const val WORLD_PERIOD = 60
private const val PERIOD = WORLD_PERIOD
private const val PATCHABLE = 1 or 2 or 8
private const val WINDOW = 6

// Log mask bits in field order: 1 units, 2 motion, 4 orders, 8 teams, 16 projectiles.
internal data class WorldDigest(val units: Long, val motion: Long, val orders: Long, val teams: Long, val shots: Long) {
    fun differences(other: WorldDigest): Int =
        (if (units != other.units) 1 else 0) or (if (motion != other.motion) 2 else 0) or
            (if (orders != other.orders) 4 else 0) or (if (teams != other.teams) 8 else 0) or
            (if (shots != other.shots) 16 else 0)
}

// Client replies are limited to digests and bin fingerprints. Only the host supplies corrections.
internal data class WorldCheck(val tick: Int, val ticket: Long, val digest: WorldDigest? = null, val detail: WorldDetail? = null)
internal object WorldCheckCodec : PayloadCodec<WorldCheck> {
    override fun encode(value: WorldCheck): ByteArray {
        val d = value.digest
        require(d == null || value.detail == null)
        val out = ByteBuffer.allocate(value.detail?.size ?: if (d == null) 12 else 52).putInt(value.tick).putLong(value.ticket)
        if (d != null) out.putLong(d.units).putLong(d.motion).putLong(d.orders).putLong(d.teams).putLong(d.shots)
        value.detail?.write(out)
        return out.array()
    }

    override fun decode(payload: ByteArray): WorldCheck {
        require(payload.size == 12 || payload.size == 52 ||
            payload.size == 44 || payload.size == 48 || payload.size == 24)
        val input = ByteBuffer.wrap(payload)
        val tick = input.int
        require(tick > 0 && tick % PERIOD == 0)
        val ticket = input.long
        if (payload.size == 12) return WorldCheck(tick, ticket)
        if (payload.size == 52) return WorldCheck(tick, ticket,
            WorldDigest(input.long, input.long, input.long, input.long, input.long))
        require(ticket < 0)
        val detail = when (payload.size) {
            44 -> WorldIndex(ByteArray(32).also { input.get(it) })
            24 -> CreditSample(input.int, input.double)
            else -> UnitSample(input.long, input.int, input.float, input.float, input.float, input.float, input.int, input.int)
        }
        return WorldCheck(tick, ticket, detail = detail)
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
    private var indexReply: WorldCheck? = null
    private var nextPatchTick = 0
    private var nextPatchTime = 0L
    private var patchedAt = -1

    // The native checksum is evaluated about half a checksum interval after sampling.
    // Only retire a historical mismatch covered by a patch AND a newer matching digest.
    fun patched(tick: Int) { patchedAt = tick }

    fun repaired(nativeFrame: Int) = patchedAt >= 0 && nativeFrame > 0 &&
        nativeFrame in (patchedAt - 2 * PERIOD)..(patchedAt + MAX_SAMPLE_AGE) &&
        compared > maxOf(nativeFrame, patchedAt) && previous == 0

    fun awaitingPatch(nativeFrame: Int, tick: Int) =
        nativeFrame > 0 && tick - nativeFrame in 0..(5 * PERIOD) &&
            tick - compared in 0..(2 * PERIOD) && previous and PATCHABLE != 0

    var cursor = 0
        private set

    fun receiveIndex(reply: WorldCheck) {
        val expected = outstanding[reply.tick / PERIOD % WINDOW] ?: return
        if (reply.tick > compared && reply.tick == expected.tick && reply.ticket < 0 &&
            reply.ticket == expected.ticket && reply.detail is WorldIndex) indexReply = reply
    }

    fun takeIndex(reply: WorldCheck, tick: Int, now: Long): WorldIndex? {
        val index = indexReply ?: return null
        if (reply.tick != compared || index.ticket != reply.ticket || index.tick != reply.tick ||
            tick - reply.tick !in 0..MAX_SAMPLE_AGE || tick < nextPatchTick ||
            (nextPatchTime != 0L && now - nextPatchTime < 0L)) return null
        indexReply = null
        nextPatchTick = tick + PERIOD
        nextPatchTime = now + 750_000_000L
        cursor += MAX_PATCHES
        return index.detail as WorldIndex
    }

    fun sent(sample: WorldCheck) {
        outstanding[(sample.tick / PERIOD) % WINDOW] = sample
    }

    fun reset() {
        outstanding.fill(null)
        indexReply = null
        patchedAt = -1
        nextPatchTick = 0
        nextPatchTime = 0L
        cursor = 0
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
    private var samples: WorldSamples? = null
    private var lastSave = -1
    private var network = WeakReference<NetworkEngine>(null)
    private var server = WeakReference<Connection>(null)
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

    // Called on the simulation thread. Explicit reconnect requests and unverified
    // peers always retain their native recovery path.
    fun deferNativeSave(n: NetworkEngine): Boolean {
        if (!active || !n.isServer || !n.gameStarted || resetRequested || network.get() !== n ||
            !enabled(RwppRoomProtocol.movementOptions) || n.resyncCount != lastSave) return false
        var waiting = false
        for (p in n.connections) {
            val peer = p as? Connection ?: continue
            if (peer.resyncRequested) return false
            if (!peer.desyncDetected) continue
            val state = checks[peer] ?: return false
            if (state.repaired(n.lastChecksumFrame)) {
                peer.desyncDetected = false
                if (trace) log.info("World patch confirmed for native frame={} peer={}", n.lastChecksumFrame, peer.id)
            } else if (state.awaitingPatch(n.lastChecksumFrame, lastTick)) {
                waiting = true
            } else return false
        }
        return waiting
    }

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
            } else checks.values.forEach { it.reset() }
            samples = null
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
                val frame = WorldSamples(tick)
                samples = frame
                val current = WorldCheck(tick, ++ticket, sampleWorld(frame))
                if (n.isServer) {
                    for (p in n.connections) {
                        val peer = p as? Connection ?: continue
                        if (!eligible(n, peer)) continue
                        try {
                            val state = checks.getOrPut(peer) { PeerWorldChecks() }
                            val check = if (state.differences and PATCHABLE != 0) current.copy(ticket = -current.ticket) else current
                            net.sendPayloadToClient(peer, key, check.copy(digest = null))
                            state.sent(check)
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
                    if (msg.detail != null) {
                        state.receiveIndex(msg)
                        return@repeat
                    }
                    val mask = state.compare(msg) ?: return@repeat
                    if (trace) log.info("World check tick={} peer={} diff={} persistent={}",
                        msg.tick, peer.id, state.differences, mask)
                    if (mask == 0 || peer.resyncRequested || n.quickResyncPending) return@repeat
                    val now = System.nanoTime()
                    val remote = state.takeIndex(msg, tick, now)
                    if (remote != null) {
                        val frame = samples?.takeIf { it.tick == msg.tick } ?: return@repeat
                        val changes = frame.changes(remote, mask, state.cursor)
                        for (sample in changes) net.sendPayloadToClient(peer, key, WorldCheck(msg.tick, msg.ticket, detail = sample))
                        if (changes.isNotEmpty()) state.patched(msg.tick)
                        if (trace) log.info("World patch tick={} peer={} candidates={}", msg.tick, peer.id, changes.size)
                    }
                    if (state.allowRecovery(now)) {
                        log.warn("Persistent world drift tick={} peer={} mask={}", msg.tick, peer.id, mask)
                    }
                } else if (peer === client && msg.digest == null) {
                    val slot = msg.tick / PERIOD % WINDOW
                    if (msg.detail != null) {
                        if (samples?.apply(engine as RWGameEngine, msg) == true && trace) {
                            log.info("World correction sample={} tick={}", msg.tick, tick)
                        }
                        return@repeat
                    }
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
        if (!active) return
        if (request.ticket < 0) {
            val frame = samples
            if (frame != null && frame.tick == request.tick && frame.ticket == 0L) {
                frame.ticket = request.ticket
                net.sendPayloadToServer(key, request.copy(detail = frame.index))
            }
        }
        net.sendPayloadToServer(key, request.copy(digest = local.digest))
    }

    // Mix each entity independently before summing. Reloading a save may reorder native lists.
    private fun mix(hash: Long, value: Long) = (hash xor value) * -7046029254386353131L
    private fun mix(hash: Long, value: Int) = mix(hash, value.toLong())
    private fun mix(hash: Long, value: Float) = mix(hash, value.toBits())
    private fun finish(hash: Long): Long {
        val a = mix(hash, hash ushr 31)
        return a xor (a ushr 27)
    }

    private fun sampleWorld(frame: WorldSamples): WorldDigest {
        val list = GameUnit.unitList
        val items = list.items()
        var units = 0L
        var motion = 0L
        var orders = 0L
        for (i in 0 until list.size) {
            val u = items[i]
            frame.capture(u)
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
            frame.capture(i, team.credits)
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
