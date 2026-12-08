/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("ArrayInDataClass")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.files.FileLoader
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.core.AssetSource
import io.github.rwpp.api.aoi.core.MapArchive
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.impl.RwppRoomHello
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.net.*
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import java.security.MessageDigest
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds

/** Stages the public terrain before native start. Packet 120 carries only the digest over the wire. */
internal object AoiRoomMaps {
    private const val HASH_BYTES = 32
    private const val HEADER_BYTES = HASH_BYTES + 2 * Int.SIZE_BYTES
    private const val NATIVE_MAP_OFFSET = 1 + Int.SIZE_BYTES
    private val bytesCodec = object : PayloadCodec<ByteArray> {
        override fun encode(value: ByteArray) = value
        override fun decode(payload: ByteArray) = payload
    }
    private val terrainKey = PayloadKey("rwpp:aoi-terrain", 1, PacketDirection.SERVER_TO_CLIENT,
        bytesCodec, MapArchive.CHUNK + HEADER_BYTES)
    private val acknowledgementKey = PayloadKey("rwpp:aoi-terrain-ack", 1, PacketDirection.CLIENT_TO_SERVER,
        bytesCodec, HASH_BYTES + 1)
    private data class Terrain(val bytes: ByteArray, val hash: ByteArray)
    private class Pending(val connection: Connection, val bytes: ByteArray, val hash: ByteArray) {
        var offset = 0
    }
    private lateinit var net: Net
    private lateinit var roomAssets: AssetSource
    private lateinit var dataDirectory: Path
    @Volatile private var host: Terrain? = null
    private val offered = WeakHashMap<Connection, Terrain>()
    private val acknowledgements = WeakHashMap<Connection, Boolean>()
    private var guestPending: Pending? = null
    private var guest: Pair<Connection, Terrain>? = null

    fun install(owner: EventOwner, assets: AssetSource, directory: Path) {
        net = appKoin.get()
        roomAssets = assets
        dataDirectory = directory
        net.payloadRegistry.register(owner, terrainKey, ::receivePart)
        net.payloadRegistry.register(owner, acknowledgementKey, ::acknowledge)
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { reset() }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { reset() }
    }

    fun validateVisibilityMap(input: InputStream) {
        val map = input.use { source ->
            val bytes = source.readRoomTmx()
            harden(DocumentBuilderFactory.newInstance()).newDocumentBuilder().parse(bytes.inputStream())
        }
        require(map.documentElement.tagName == "map")
        val groups = map.getElementsByTagName("objectgroup")
        for (index in 0 until groups.length) {
            val group = groups.item(index) as Element
            if (!group.getAttribute("name").equals("Triggers", ignoreCase = true)) continue
            val objects = group.getElementsByTagName("object")
            for (objectIndex in 0 until objects.length) {
                val obj = objects.item(objectIndex) as Element
                val name = obj.getAttribute("name")
                val properties = obj.getElementsByTagName("property")
                val rule = (0 until properties.length).asSequence().map { properties.item(it) as Element }
                    .firstOrNull { it.getAttribute("name").equals("type", ignoreCase = true) }
                    ?.let { it.getAttribute("value").ifBlank { it.textContent }.trim() }.orEmpty()
                if (name.equals("map_info", ignoreCase = true)) {
                    require(rule.isEmpty() || rule.equals("skirmish", ignoreCase = true)) {
                        AoiText.text("veil.nativeRoom.visibilitySkirmishOnly")
                    }
                    continue
                }
                val trigger = obj.getAttribute("type").ifBlank { obj.getAttribute("class") }.ifBlank { rule }
                require(trigger.isBlank() || trigger.equals("move", ignoreCase = true)) {
                    AoiText.text("veil.nativeRoom.visibilityTrigger", trigger)
                }
            }
        }
    }

    suspend fun prepare(network: NetworkEngine, originalMapPath: String, openMap: () -> InputStream) {
        val closedTerrain = withContext(Dispatchers.IO) {
            val originalDir = runCatching { Paths.get(FileLoader.convertAbstractPath(originalMapPath)).parent }.getOrNull()
            val assets = AssetSource { name ->
                roomAssets.read(name) ?: originalDir?.let { readLocalTileAsset(it, name.removePrefix("tilesets/")) }
            }
            openMap().use { source ->
                val original = source.readRoomTmx()
                val bytes = sanitize(original, assets)
                Terrain(bytes, digest(bytes))
            }
        }
        synchronized(this) {
            host = closedTerrain
            offered.clear()
            acknowledgements.clear()
        }
        withTimeout(30_000.milliseconds) {
            while (true) {
                check(network.networked && network.isServer && appKoin.get<Game>().gameRoom.rwppOptions.value.aoiEnabled)
                val peers = activePlayers(network)
                val ready = peers.map(::readyOrOffer)
                if (ready.all { it }) break
                delay(50.milliseconds)
            }
        }
    }

    fun readyForStart(network: NetworkEngine, peer: Connection?): Boolean {
        return when (network.gameSetup.mapType) {
            GameSetupMapType.skirmishMap -> true
            GameSetupMapType.customMap -> host != null &&
                if (peer != null) readyOrOffer(peer) else activePlayers(network).all { readyOrOffer(it) }
            else -> false
        }
    }

    private fun activePlayers(network: NetworkEngine) = network.connections.filterIsInstance<Connection>()
        .filter { it.connected && it.player != null }

    @Synchronized
    private fun readyOrOffer(peer: Connection): Boolean {
        val terrain = host ?: return false
        val engine = GameEngine.getInstance()
        // Match AoiUnitCatalog: relay-forwarded peers are represented by their parent connection,
        // so a relay room must not be judged by the direct-connection admission map.
        if (engine == null || !RwppRoomProtocol.eligiblePeer(engine.networkEngine, peer)) {
            // Same cause as an admission rejection: this peer never reported the current room
            // protocol version. State the requirement instead of a generic "not ready".
            engine?.networkEngine?.sendCommandError(
                AoiText.text("veil.nativeRoom.syncVersionMismatch", RwppRoomHello.VERSION.toString()), peer,
            )
            return false
        }
        if (acknowledgements[peer] == true) return true
        if (acknowledgements[peer] == false) {
            engine?.networkEngine?.sendSystemMessage(AoiText.text("veil.nativeRoom.terrainRejected"))
            return false
        }
        if (offered[peer] === terrain || !net.supportsPayload(peer, terrainKey)) return false
        offered[peer] = terrain
        GameScope.launch {
            runCatching {
                var offset = 0
                while (offset < terrain.bytes.size && peer.connected && host === terrain) {
                    val length = minOf(MapArchive.CHUNK, terrain.bytes.size - offset)
                    val part = ByteBuffer.allocate(HEADER_BYTES + length)
                        .put(terrain.hash).putInt(terrain.bytes.size).putInt(offset)
                        .put(terrain.bytes, offset, length).array()
                    net.sendPayloadToClient(peer, terrainKey, part)
                    offset += length
                    if (offset < terrain.bytes.size) delay(2.milliseconds)
                }
            }.onFailure {
                synchronized(this@AoiRoomMaps) {
                    if (host === terrain) acknowledgements[peer] = false
                }
            }
        }
        return false
    }

    @Synchronized
    private fun acknowledge(peer: Connection?, bytes: ByteArray) {
        if (peer == null || bytes.size != HASH_BYTES + 1 || bytes.last() !in 0..1) return
        val terrain = host ?: return
        if (offered[peer] === terrain && bytes.copyOf(HASH_BYTES).contentEquals(terrain.hash)) {
            acknowledgements[peer] = bytes.last() == 1.toByte()
        }
    }

    @Synchronized
    private fun receivePart(connection: Connection?, payload: ByteArray) {
        val peer = connection ?: return
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (network.isServer || network.clientConnection !== peer ||
            !appKoin.get<Game>().gameRoom.rwppOptions.value.aoiEnabled || payload.size <= HEADER_BYTES
        ) return
        val input = ByteBuffer.wrap(payload)
        val hash = ByteArray(HASH_BYTES).also { input.get(it) }
        val size = input.int
        val offset = input.int
        fun reply(ok: Boolean) {
            runCatching { net.sendPayloadToServer(acknowledgementKey, hash + byteArrayOf(if (ok) 1 else 0)) }
        }
        if (size !in 1..MapArchive.MAX_FILE || offset !in 0 until size ||
            input.remaining() != minOf(MapArchive.CHUNK, size - offset)
        ) { guestPending = null; reply(false); return }
        val incoming = if (offset == 0) {
            guest = null
            Pending(peer, ByteArray(size), hash).also { guestPending = it }
        } else guestPending
        if (incoming == null || incoming.connection !== peer || incoming.offset != offset ||
            incoming.bytes.size != size || !incoming.hash.contentEquals(hash)
        ) { guestPending = null; reply(false); return }
        val length = input.remaining()
        input.get(incoming.bytes, offset, length)
        incoming.offset += length
        if (incoming.offset != size) return
        guestPending = null
        val validated = runCatching {
            require(incoming.hash.contentEquals(digest(incoming.bytes)))
            sanitize(incoming.bytes, roomAssets)
        }.getOrNull()
        if (validated != null) guest = peer to Terrain(validated, hash)
        reply(validated != null)
    }

    /** Called inside the native packet writer, before a full custom map can enter an outgoing packet. */
    fun writeNativeReference(path: String, output: OutputNetStream) {
        val network = GameEngine.getInstance().networkEngine
        if (!network.isServer || !appKoin.get<Game>().gameRoom.rwppOptions.value.aoiEnabled) {
            NativeMap.writeMapStream(path, output)
            return
        }
        output.writeBytesWithLength(checkNotNull(host) { "AOI terrain was not prepared" }.hash)
    }

    @Synchronized
    fun restoreNativeMap(network: NetworkEngine, packet: Packet): Boolean {
        val raw = packet.data ?: return false
        if (raw.size < NATIVE_MAP_OFFSET || raw[0] != 0.toByte()) return false
        return when (ByteBuffer.wrap(raw, 1, Int.SIZE_BYTES).int) {
            GameSetupMapType.skirmishMap.ordinal -> true
            GameSetupMapType.customMap.ordinal -> {
                val staged = guest?.takeIf { it.first === network.clientConnection }?.second ?: return false
                val hashOffset = NATIVE_MAP_OFFSET + Int.SIZE_BYTES
                val suffix = hashOffset + HASH_BYTES
                if (raw.size < suffix || ByteBuffer.wrap(raw, NATIVE_MAP_OFFSET, Int.SIZE_BYTES).int != HASH_BYTES ||
                    !raw.copyOfRange(hashOffset, suffix).contentEquals(staged.hash)
                ) return false
                packet.data = ByteBuffer.allocate(hashOffset + staged.bytes.size + raw.size - suffix)
                    .put(raw, 0, NATIVE_MAP_OFFSET).putInt(staged.bytes.size).put(staged.bytes)
                    .put(raw, suffix, raw.size - suffix).array()
                true
            }
            else -> false
        }
    }

    @Synchronized
    fun reset() {
        host = null
        guest = null
        guestPending = null
        offered.clear()
        acknowledgements.clear()
    }

    private fun sanitize(original: ByteArray, assets: AssetSource): ByteArray {
        Files.createDirectories(dataDirectory)
        val source = Files.createTempFile(dataDirectory, "source-", ".tmx")
        val destination = source.resolveSibling(source.fileName.toString() + ".public.tmx")
        try {
            Files.write(source, original)
            TerrainMapSanitizer.sanitizeForRoom(source, destination, assets)
            require(Files.size(destination) in 1..MapArchive.MAX_FILE.toLong()) {
                "Public terrain exceeds the AOI map size limit"
            }
            return Files.readAllBytes(destination)
        } finally {
            Files.deleteIfExists(destination)
            Files.deleteIfExists(source)
        }
    }

    private fun readLocalTileAsset(root: Path, name: String): ByteArray? = runCatching {
        val realRoot = root.toRealPath()
        val resolved = realRoot.resolve(name).normalize()
        if (!resolved.startsWith(realRoot) || !Files.isRegularFile(resolved)) return null
        val file = resolved.toRealPath()
        if (!file.startsWith(realRoot) || Files.size(file) !in 1..MapArchive.MAX_FILE.toLong()) return null
        Files.readAllBytes(file)
    }.getOrNull()

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun InputStream.readRoomTmx(): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val length = read(buffer)
            if (length < 0) break
            require(output.size() + length <= MapArchive.MAX_FILE) { "Map exceeds the AOI terrain size limit" }
            output.write(buffer, 0, length)
        }
        require(output.size() > 0) { "The selected map is empty" }
        return output.toByteArray()
    }
}
