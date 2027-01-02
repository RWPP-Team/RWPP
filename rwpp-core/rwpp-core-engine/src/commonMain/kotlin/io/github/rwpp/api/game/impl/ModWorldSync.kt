package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.PacketDirection
import io.github.rwpp.api.net.PayloadCodec
import io.github.rwpp.api.net.PayloadKey
import io.github.rwpp.api.logging.logger
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue

/**
 * Mod-only state correction for ordinary exclusive rooms. AOI never enables this route.
 * It carries compact custom-unit save fragments only after a per-unit hash mismatch.
 */
internal object ModWorldSync {
    private const val PERIOD = WORLD_PERIOD
    private const val MAX_RECORDS = 8
    private const val MAX_RECORD_BYTES = 48 * 1024
    // Keep the digest close to the full custom-unit set without approaching the
    // RCN payload limit. The actual correction batch remains capped at eight.
    private const val MAX_REPLY_RECORDS = 2048
    private const val REQUEST: Byte = 1
    private const val REPLY: Byte = 2
    private const val PATCH: Byte = 3
    private const val VERSION = 1

    private val codec = object : PayloadCodec<ByteArray> {
        override fun encode(value: ByteArray): ByteArray = value.also { require(it.size in 1..MAX_RECORD_BYTES + 4096) }
        override fun decode(payload: ByteArray): ByteArray = payload.also { require(it.size in 1..MAX_RECORD_BYTES + 4096) }
    }
    val key = PayloadKey("rwpp:mod-state", VERSION, PacketDirection.BIDIRECTIONAL, codec, MAX_RECORD_BYTES + 4096)

    private data class Record(val id: Long, val checksum: Int, val bytes: ByteArray, val hash: Long)
    private data class PeerState(var ticket: Long = 0, var tick: Int = -1, var lastPatchNanos: Long = 0)
    private data class Message(val peer: Connection, val bytes: ByteArray)

    private lateinit var net: Net
    private val peers = WeakHashMap<Connection, PeerState>()
    private val inbox = ArrayBlockingQueue<Message>(256)
    private var active = false
    private var currentTick = -1
    private var current = emptyMap<Long, Record>()
    private var guestTick = -1
    private var guestTicket = 0L
    private val trace = java.lang.Boolean.getBoolean("rwpp.sync.log")
    private val log by lazy { logger() }

    fun install(owner: io.github.rwpp.api.event.EventOwner, transport: Net) {
        net = transport
        active = true
        net.payloadRegistry.register(owner, key) { peer, payload ->
            if (active && peer != null) inbox.offer(Message(peer, payload.copyOf()))
        }
        owner.own(AutoCloseable {
            active = false
            inbox.clear()
            synchronized(peers) { peers.clear() }
            guestTick = -1
            guestTicket = 0L
        })
    }

    private fun enabled(engine: GameEngine): Boolean {
        val network = engine.networkEngine ?: return false
        if (!network.networked || !network.gameStarted || engine.replayEngine?.isPlayingReplay == true) return false
        val options = RwppRoomProtocol.movementOptions
        if (!options.hybridSync || options.aoiEnabled || !network.isServer && network.clientConnection == null) return false
        return engine.modManager.enabledMods.isNotEmpty() || network.modsEnabled ||
            ProtectedSessionBridge.current.hasMods(network)
    }

    fun afterTick(engine: GameEngine) {
        if (!active || !enabled(engine)) return
        val network = engine.networkEngine ?: return
        val tick = engine.simulationTick
        if (network.isServer && tick % PERIOD == 0) {
            currentTick = tick
            current = capture()
            synchronized(peers) {
                network.connections.filterIsInstance<Connection>().forEach { peer ->
                    if (!peer.connected || peer.isRelay || peer.player == null || !RwppRoomProtocol.eligiblePeer(network, peer)) return@forEach
                    val state = peers.getOrPut(peer) { PeerState() }
                    state.ticket++
                    state.tick = tick
                    if (trace) log.info("Mod state request tick={} units={} peer={}", tick, current.size, peer.id)
                    runCatching { net.sendPayloadToClient(peer, key, request(tick, state.ticket)) }
                }
            }
        }
        repeat(256) {
            val message = inbox.poll() ?: return@repeat
            if (network.isServer) handleHost(message) else handleGuest(engine as RWGameEngine, message)
        }
    }

    private fun request(tick: Int, ticket: Long): ByteArray = ByteBuffer.allocate(1 + 4 + 8)
        .put(REQUEST).putInt(tick).putLong(ticket).array()

    private fun capture(): Map<Long, Record> {
        val result = LinkedHashMap<Long, Record>()
        val list = com.corrodinggames.rts.game.units.Unit.unitList
        val items = list.items()
        for (index in 0 until list.size) {
            val unit = items[index] as? CustomUnit ?: continue
            if (unit.dead || unit.removed || unit.id <= 0) continue
            val bytes = runCatching {
                OutputNetStream().also { it.version = VERSION; unit.write(it) }.let { it.toByteArray() }
            }.getOrNull() ?: continue
            if (bytes.size > MAX_RECORD_BYTES) continue
            val checksum = unit.meta?.checksum ?: 0
            result[unit.id] = Record(unit.id, checksum, bytes, hash(bytes, checksum))
        }
        return result
    }

    private fun handleHost(message: Message) {
        val input = runCatching { ByteBuffer.wrap(message.bytes) }.getOrNull() ?: return
        if (input.remaining() < 1 || input.get() != REPLY) return
        if (input.remaining() < 4 + 8 + 8 + 2) return
        val tick = input.int
        val ticket = input.long
        val digest = input.long
        val count = input.short.toInt() and 0xffff
        if (count > MAX_REPLY_RECORDS || input.remaining() < count * 20) return
        val remote = HashMap<Long, Long>(count)
        repeat(count) { val id = input.long; input.int; remote[id] = input.long }
        val network = GameEngine.getInstance()?.networkEngine ?: return
        val peer = message.peer
        if (!peer.connected || !RwppRoomProtocol.eligiblePeer(network, peer)) return
        val state = synchronized(peers) { peers[peer] } ?: return
        if (state.tick != tick || state.ticket != ticket || tick != currentTick) return
        val localDigest = digest(current.values)
        if (localDigest == digest) return
        val changed = current.values.filter { record -> remote[record.id] != record.hash }.take(MAX_RECORDS)
        if (changed.isEmpty()) return
        val now = System.nanoTime()
        if (now - state.lastPatchNanos < 750_000_000L) return
        val payload = patch(tick, ticket, changed)
        state.lastPatchNanos = now
        if (trace) log.info("Mod state patch tick={} units={} bytes={} peer={}", tick, changed.size, payload.size, peer.id)
        runCatching { net.sendPayloadToClient(peer, key, payload) }
    }

    private fun handleGuest(engine: RWGameEngine, message: Message) {
        if (message.bytes.isEmpty()) return
        val input = ByteBuffer.wrap(message.bytes)
        when (input.get()) {
            REQUEST -> {
                if (input.remaining() < 12) return
                val tick = input.int
                val ticket = input.long
                if (tick <= 0 || engine.simulationTick - tick !in 0..PERIOD) return
                guestTick = tick
                guestTicket = ticket
                val records = capture()
                val limited = records.values.take(MAX_REPLY_RECORDS)
                val out = ByteBuffer.allocate(1 + 4 + 8 + 8 + 2 + limited.size * 20)
                    .put(REPLY).putInt(tick).putLong(ticket).putLong(digest(records.values)).putShort(limited.size.toShort())
                limited.forEach { out.putLong(it.id).putInt(it.checksum).putLong(it.hash) }
                if (trace) log.info("Mod state reply tick={} units={} bytes={}", tick, limited.size, out.position())
                runCatching { net.sendPayloadToServer(key, out.array()) }
            }
            PATCH -> applyPatch(engine, input)
        }
    }

    private fun patch(tick: Int, ticket: Long, records: List<Record>): ByteArray {
        val size = 1 + 4 + 8 + 2 + records.sumOf { 8 + 4 + 4 + it.bytes.size }
        require(size <= MAX_RECORD_BYTES + 4096)
        val out = ByteBuffer.allocate(size).put(PATCH).putInt(tick).putLong(ticket).putShort(records.size.toShort())
        records.forEach { out.putLong(it.id).putInt(it.checksum).putInt(it.bytes.size).put(it.bytes) }
        return out.array()
    }

    private fun applyPatch(engine: RWGameEngine, input: ByteBuffer) {
        if (input.remaining() < 4 + 8 + 2) return
        val tick = input.int
        val ticket = input.long
        if (guestTick != tick || guestTicket != ticket || engine.simulationTick - tick !in 0..PERIOD) return
        val count = input.short.toInt() and 0xffff
        if (count !in 1..MAX_RECORDS) return
        repeat(count) {
            if (input.remaining() < 16) return
            val id = input.long
            val checksum = input.int
            val length = input.int
            if (length !in 1..MAX_RECORD_BYTES || input.remaining() < length) return
            val bytes = ByteArray(length); input.get(bytes)
            val unit = com.corrodinggames.rts.gameFramework.GameObject.getUnitFromId(id, true) as? CustomUnit ?: return@repeat
            if (unit.dead || unit.removed || unit.meta?.checksum != checksum) return@repeat
            runCatching {
                val stream = InputNetStream(bytes).also { it.setVersion(VERSION) }
                unit.read(stream)
                engine.unitGeoIndex.updateUnitBucket(unit)
            }
        }
        if (trace) log.info("Mod state applied tick={} units={}", tick, count)
    }

    private fun digest(records: Collection<Record>): Long {
        var value = FNV_OFFSET
        records.sortedBy { it.id }.forEach { value = (value xor it.hash) * FNV_PRIME }
        return value
    }

    private fun hash(bytes: ByteArray, checksum: Int): Long {
        var value = FNV_OFFSET xor checksum.toLong()
        bytes.forEach { value = (value xor (it.toLong() and 0xff)) * FNV_PRIME }
        return value
    }

    private const val FNV_OFFSET: Long = -3750763034362895579L
    private const val FNV_PRIME: Long = 1099511628211L
}
