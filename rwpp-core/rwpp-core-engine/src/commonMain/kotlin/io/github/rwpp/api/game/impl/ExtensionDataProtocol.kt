/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.PlayerLeaveEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.extension.*
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.rules.ScheduledSimMutation
import io.github.rwpp.api.game.rules.SyncedAreaGrid
import io.github.rwpp.api.game.rules.SyncedRoomRules
import io.github.rwpp.api.game.rules.SyncedRoomRulesState
import io.github.rwpp.api.game.rules.SyncedSimMutation
import io.github.rwpp.api.game.rules.TeamAllianceEntry
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.PacketDirection
import io.github.rwpp.api.net.PayloadCodec
import io.github.rwpp.api.net.PayloadKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.WeakHashMap
import kotlin.math.abs
import kotlinx.coroutines.launch

private val extProtoLog = logger()

internal data class SurfaceStateUpdate(val key: ExtensionSurfaceKey, val state: ExtensionSurfaceState?)
internal data class SurfaceActionMessage(val key: ExtensionSurfaceKey, val actionId: String)
internal data class MapOverlayUpdate(val id: String, val layer: MapOverlayLayer?)
internal data class SyncedRulesUpdate(val state: SyncedRoomRulesState?)

/**
 * Pure-data host-to-client synchronization channels for [ExtensionSurfaces], [MapOverlays],
 * [SelectionObserver], and [SyncedRoomRules].
 *
 * Allows host-authoritative gameplay modes to render rich Aero UI, world/minimap overlays, and
 * responsive placement/ceasefire rules on every RWPP client without requiring guests to install
 * any mode-specific extension.
 */
object ExtensionDataProtocol {
    private const val ACTION_RATE_LIMIT_NS = 120_000_000L
    private const val SELECTION_RATE_LIMIT_NS = 100_000_000L

    private val actionRateLimit = WeakHashMap<Connection, Long>()
    private val selectionRateLimit = WeakHashMap<Connection, Long>()
    private val syncedConnections = WeakHashMap<Connection, Boolean>()

    @Volatile
    private var lastSentSelection: LocalSelectionSnapshot? = null

    @Volatile
    private var lastSentSelectionNs: Long = 0L

    internal val surfaceStateKey = PayloadKey(
        "rwpp:ext-surface-state",
        1,
        PacketDirection.SERVER_TO_CLIENT,
        SurfaceStateUpdateCodec,
        maxPayloadBytes = 256 * 1024,
    )
    internal val surfaceActionKey = PayloadKey(
        "rwpp:ext-surface-action",
        1,
        PacketDirection.CLIENT_TO_SERVER,
        SurfaceActionCodec,
        maxPayloadBytes = 512,
    )
    internal val mapOverlayKey = PayloadKey(
        "rwpp:ext-map-overlay",
        2,
        PacketDirection.SERVER_TO_CLIENT,
        MapOverlayUpdateCodec,
        maxPayloadBytes = 512 * 1024,
    )
    internal val selectionKey = PayloadKey(
        "rwpp:ext-selection",
        1,
        PacketDirection.CLIENT_TO_SERVER,
        SelectionSnapshotCodec,
        maxPayloadBytes = 256,
    )
    internal val simRulesKey = PayloadKey(
        "rwpp:ext-sim-rules",
        1,
        PacketDirection.SERVER_TO_CLIENT,
        SyncedRulesUpdateCodec,
        maxPayloadBytes = 256 * 1024,
    )
    internal val simMutationKey = PayloadKey(
        "rwpp:ext-sim-mutation",
        1,
        PacketDirection.SERVER_TO_CLIENT,
        ScheduledSimMutationCodec,
        maxPayloadBytes = 16 * 1024,
    )

    fun install(owner: EventOwner) {
        val localTeamProvider: () -> Int = { GameEngine.getInstance()?.playerTeam?.teamId ?: 0 }
        ExtensionSurfaces.localTeamIdProvider = localTeamProvider
        MapOverlays.localTeamIdProvider = localTeamProvider
        SelectionObserver.localTeamIdProvider = localTeamProvider
        SyncedRoomRules.localTeamIdProvider = localTeamProvider

        ExtensionSurfaces.onHostPublish = { key, targetTeamId, resolveForTeam ->
            sendToPeers(targetTeamId) { peer, teamId ->
                sendSurface(peer, SurfaceStateUpdate(key, resolveForTeam(teamId)))
            }
        }
        ExtensionSurfaces.onHostClose = { key ->
            sendToPeers(null) { peer, _ ->
                sendSurface(peer, SurfaceStateUpdate(key, null))
            }
        }
        ExtensionSurfaces.onClientDispatch = { key, actionId ->
            sendClientSurfaceAction(key, actionId)
        }

        MapOverlays.onHostPublish = { id, targetTeamId, resolveForTeam ->
            sendToPeers(targetTeamId) { peer, teamId ->
                sendOverlay(peer, MapOverlayUpdate(id, resolveForTeam(teamId)))
            }
        }

        SyncedRoomRules.onHostPublish = { targetTeamId, resolveForTeam ->
            sendToPeers(targetTeamId) { peer, teamId ->
                sendRules(peer, SyncedRulesUpdate(resolveForTeam(teamId)))
            }
        }
        SyncedSimulationExecutor.install()
        SyncedSimulationExecutor.onHostBroadcast = { message ->
            sendToPeers(null) { peer, _ ->
                sendSimMutation(peer, message)
            }
        }

        SelectionObserver.remoteSyncNeededProvider = {
            val net = GameEngine.getInstance()?.networkEngine
            net != null && net.networked && !net.isServer && ExtensionSurfaces.surfaceKeys.value.isNotEmpty()
        }
        SelectionObserver.onLocalReported = { snapshot ->
            maybeSendGuestSelection(snapshot)
        }

        val net = appKoin.get<Net>()
        net.payloadRegistry.register(owner, surfaceStateKey) { connection, update ->
            if (!isAuthoritativeServerConnection(connection)) return@register
            ExtensionSurfaces.applyRemote(update.key, update.state)
        }
        net.payloadRegistry.register(owner, mapOverlayKey) { connection, update ->
            if (!isAuthoritativeServerConnection(connection)) return@register
            MapOverlays.applyRemote(update.id, update.layer)
        }
        net.payloadRegistry.register(owner, simRulesKey) { connection, update ->
            if (!isAuthoritativeServerConnection(connection)) return@register
            SyncedRoomRules.applyRemote(update.state)
        }
        net.payloadRegistry.register(owner, simMutationKey) { connection, message ->
            if (!isAuthoritativeServerConnection(connection)) return@register
            SyncedSimulationExecutor.receiveRemote(message)
        }
        net.payloadRegistry.register(owner, surfaceActionKey) { connection, msg ->
            val peer = connection ?: return@register
            val network = GameEngine.getInstance()?.networkEngine ?: return@register
            if (!network.isServer || !peer.connected || !RwppRoomProtocol.eligiblePeer(network, peer)) return@register
            val player = peer.player ?: return@register
            val now = System.nanoTime()
            val allowed = synchronized(actionRateLimit) {
                val prev = actionRateLimit[peer]
                if (prev != null && now - prev < ACTION_RATE_LIMIT_NS) false
                else {
                    actionRateLimit[peer] = now
                    true
                }
            }
            if (!allowed) return@register
            GameScope.launch {
                val room = appKoin.get<Game>().gameRoom
                if (peer.connected && peer.player === player && room.isHost && room.rwppOptions.value.exclusive) {
                    runCatching { ExtensionSurfaces.handleRemoteAction(player.teamId, msg.key, msg.actionId) }
                        .onFailure { extProtoLog.warn("Extension surface action failed for team ${player.teamId}", it) }
                }
            }
        }
        net.payloadRegistry.register(owner, selectionKey) { connection, snapshot ->
            val peer = connection ?: return@register
            val network = GameEngine.getInstance()?.networkEngine ?: return@register
            if (!network.isServer || !peer.connected || !RwppRoomProtocol.eligiblePeer(network, peer)) return@register
            val player = peer.player ?: return@register
            val now = System.nanoTime()
            val allowed = synchronized(selectionRateLimit) {
                val prev = selectionRateLimit[peer]
                if (prev != null && now - prev < SELECTION_RATE_LIMIT_NS) false
                else {
                    selectionRateLimit[peer] = now
                    true
                }
            }
            if (!allowed) return@register
            GameScope.launch {
                if (peer.connected && peer.player === player) {
                    val sanitized = sanitizeRemoteSelection(snapshot)
                    SelectionObserver.reportRemote(player.teamId, sanitized)
                }
            }
        }

        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { clearMatchState() }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { clearMatchState() }
        GlobalEventChannel.filter(PlayerLeaveEvent::class).subscribeAlways(owner) { event ->
            val id = event.player?.teamId ?: return@subscribeAlways
            ExtensionSurfaces.clearPlayer(id)
            MapOverlays.clearPlayer(id)
            SyncedRoomRules.clearPlayer(id)
            SelectionObserver.clearTeam(id)
        }
    }

    /** Sends all active hosted surfaces, overlays, and synced rules to an admitted peer. */
    fun sendSnapshot(connection: Connection) {
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (!network.isServer || !connection.connected || !RwppRoomProtocol.eligiblePeer(network, connection)) return
        val teamId = connection.player?.teamId ?: return
        synchronized(syncedConnections) { syncedConnections[connection] = true }
        for ((key, state) in ExtensionSurfaces.hostedSnapshotFor(teamId)) {
            sendSurface(connection, SurfaceStateUpdate(key, state))
        }
        for ((id, layer) in MapOverlays.hostedSnapshotFor(teamId)) {
            sendOverlay(connection, MapOverlayUpdate(id, layer))
        }
        SyncedRoomRules.hostedSnapshotFor(teamId)?.let { rules ->
            sendRules(connection, SyncedRulesUpdate(rules))
        }
        val currentTick = GameEngine.getInstance()?.simulationTick ?: 0
        for (mutation in SyncedSimulationExecutor.snapshotMessagesForPeer(currentTick)) {
            sendSimMutation(connection, mutation)
        }
    }

    /** Ensures late-negotiated peers receive an initial snapshot once payload support is ready. */
    fun ensurePeerSynced(connection: Connection) {
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(connection, surfaceStateKey)) return
        val already = synchronized(syncedConnections) { syncedConnections[connection] == true }
        if (!already) sendSnapshot(connection)
    }

    private fun clearMatchState() {
        ExtensionSurfaces.clearMatch()
        MapOverlays.clearMatch()
        SyncedRoomRules.clearMatch()
        SyncedSimulationExecutor.clearMatchState()
        RoomWorldSync.clear()
        SelectionObserver.clearRemote()
        lastSentSelection = null
        lastSentSelectionNs = 0L
        synchronized(syncedConnections) { syncedConnections.clear() }
    }

    private fun isAuthoritativeServerConnection(connection: Connection?): Boolean {
        val network = GameEngine.getInstance()?.networkEngine ?: return false
        val room = appKoin.get<Game>().gameRoom
        return !network.isServer && connection === network.clientConnection && room.rwppOptions.value.exclusive
    }

    private fun sendToPeers(targetTeamId: Int?, deliver: (Connection, Int) -> Unit) {
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (!network.isServer) return
        val room = appKoin.get<Game>().gameRoom
        if (!room.rwppOptions.value.exclusive) return
        for (candidate in network.connections) {
            val peer = candidate as? Connection ?: continue
            if (!peer.connected || !RwppRoomProtocol.eligiblePeer(network, peer)) continue
            val teamId = peer.player?.teamId ?: continue
            if (targetTeamId != null && teamId != targetTeamId) continue
            deliver(peer, teamId)
        }
    }

    private fun sendSurface(peer: Connection, update: SurfaceStateUpdate) {
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(peer, surfaceStateKey)) return
        runCatching { net.sendPayloadToClient(peer, surfaceStateKey, update) }
            .onFailure { extProtoLog.warn("Could not send extension surface ${update.key.id} to ${peer.player?.name}", it) }
    }

    private fun sendOverlay(peer: Connection, update: MapOverlayUpdate) {
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(peer, mapOverlayKey)) return
        runCatching { net.sendPayloadToClient(peer, mapOverlayKey, update) }
            .onFailure { extProtoLog.warn("Could not send map overlay ${update.id} to ${peer.player?.name}", it) }
    }

    private fun sendRules(peer: Connection, update: SyncedRulesUpdate) {
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(peer, simRulesKey)) return
        runCatching { net.sendPayloadToClient(peer, simRulesKey, update) }
            .onFailure { extProtoLog.warn("Could not send synced room rules to ${peer.player?.name}", it) }
    }

    private fun sendSimMutation(peer: Connection, message: ScheduledSimMutation) {
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(peer, simMutationKey)) return
        runCatching { net.sendPayloadToClient(peer, simMutationKey, message) }
            .onFailure { extProtoLog.warn("Could not send synced simulation mutation to ${peer.player?.name}", it) }
    }

    private fun sendClientSurfaceAction(key: ExtensionSurfaceKey, actionId: String): Boolean {
        val network = GameEngine.getInstance()?.networkEngine ?: return false
        if (!network.networked || network.isServer) return false
        val room = appKoin.get<Game>().gameRoom
        if (!room.rwppOptions.value.exclusive) return false
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(null, surfaceActionKey)) return false
        return runCatching { net.sendPayloadToServer(surfaceActionKey, SurfaceActionMessage(key, actionId)) }.isSuccess
    }

    private fun maybeSendGuestSelection(snapshot: LocalSelectionSnapshot) {
        val network = GameEngine.getInstance()?.networkEngine ?: return
        if (!network.networked || network.isServer) return
        val room = appKoin.get<Game>().gameRoom
        if (!room.rwppOptions.value.exclusive) return
        val net = appKoin.get<Net>()
        if (!net.supportsPayload(null, selectionKey)) return

        val prev = lastSentSelection
        val significant = prev == null ||
            prev.primaryExternalUnitId != snapshot.primaryExternalUnitId ||
            (prev.ownedUnitCount == 0) != (snapshot.ownedUnitCount == 0)
        val boundsMoved = prev == null ||
            prev.ownedUnitCount != snapshot.ownedUnitCount ||
            abs(prev.ownedLeft - snapshot.ownedLeft) >= 16f ||
            abs(prev.ownedTop - snapshot.ownedTop) >= 16f ||
            abs(prev.ownedRight - snapshot.ownedRight) >= 16f ||
            abs(prev.ownedBottom - snapshot.ownedBottom) >= 16f
        if (!significant && !boundsMoved) return

        val now = System.nanoTime()
        if (!significant && now - lastSentSelectionNs < SELECTION_RATE_LIMIT_NS) return
        lastSentSelection = snapshot
        lastSentSelectionNs = now
        runCatching { net.sendPayloadToServer(selectionKey, snapshot) }
    }

    private fun sanitizeRemoteSelection(snapshot: LocalSelectionSnapshot): LocalSelectionSnapshot {
        val map = GameEngine.getInstance()?.map
        val count = snapshot.ownedUnitCount.coerceIn(0, 10_000)
        if (count == 0) return LocalSelectionSnapshot(primaryExternalUnitId = snapshot.primaryExternalUnitId.coerceAtLeast(0L))
        var left = snapshot.ownedLeft
        var top = snapshot.ownedTop
        var right = snapshot.ownedRight
        var bottom = snapshot.ownedBottom
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite() || right <= left || bottom <= top) {
            return LocalSelectionSnapshot(primaryExternalUnitId = snapshot.primaryExternalUnitId.coerceAtLeast(0L))
        }
        if (map != null) {
            val width = (map.mapWidthInTiles * map.tileWidth).toFloat()
            val height = (map.mapHeightInTiles * map.tileHeight).toFloat()
            left = left.coerceIn(0f, width)
            top = top.coerceIn(0f, height)
            right = right.coerceIn(0f, width)
            bottom = bottom.coerceIn(0f, height)
            if (right <= left || bottom <= top) {
                return LocalSelectionSnapshot(primaryExternalUnitId = snapshot.primaryExternalUnitId.coerceAtLeast(0L))
            }
        }
        return LocalSelectionSnapshot(
            primaryExternalUnit = null,
            ownedUnitCount = count,
            ownedLeft = left,
            ownedTop = top,
            ownedRight = right,
            ownedBottom = bottom,
            primaryExternalUnitId = snapshot.primaryExternalUnitId.coerceAtLeast(0L),
        )
    }
}

// =================================================================================================
// Binary Codecs (strictly bounded, cross-platform JVM + Android)
// =================================================================================================

internal object SurfaceActionCodec : PayloadCodec<SurfaceActionMessage> {
    override fun encode(value: SurfaceActionMessage): ByteArray = encodeBytes {
        writeBoundedString(value.key.id, 80)
        writeBoundedString(value.actionId, 96)
    }

    override fun decode(payload: ByteArray): SurfaceActionMessage = decodeBytes(payload) {
        val key = ExtensionSurfaceKey(readBoundedString(80))
        val actionId = readBoundedString(96)
        require(actionId.isNotBlank()) { "Blank action id" }
        SurfaceActionMessage(key, actionId)
    }
}

internal object SelectionSnapshotCodec : PayloadCodec<LocalSelectionSnapshot> {
    override fun encode(value: LocalSelectionSnapshot): ByteArray = encodeBytes {
        writeLong(value.primaryExternalUnitId)
        writeInt(value.ownedUnitCount)
        writeFloat(value.ownedLeft)
        writeFloat(value.ownedTop)
        writeFloat(value.ownedRight)
        writeFloat(value.ownedBottom)
    }

    override fun decode(payload: ByteArray): LocalSelectionSnapshot = decodeBytes(payload) {
        val externalId = readLong()
        val count = readInt()
        require(count in 0..10_000) { "Invalid owned unit count: $count" }
        val left = readFloat()
        val top = readFloat()
        val right = readFloat()
        val bottom = readFloat()
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) { "Non-finite selection bounds" }
        LocalSelectionSnapshot(
            primaryExternalUnit = null,
            ownedUnitCount = count,
            ownedLeft = left,
            ownedTop = top,
            ownedRight = right,
            ownedBottom = bottom,
            primaryExternalUnitId = externalId,
        )
    }
}

internal object SurfaceStateUpdateCodec : PayloadCodec<SurfaceStateUpdate> {
    private const val MAX_STR = 512
    private const val MAX_KEY = 128

    override fun encode(value: SurfaceStateUpdate): ByteArray = encodeBytes {
        writeBoundedString(value.key.id, 80)
        val s = value.state
        writeBoolean(s != null)
        if (s != null) {
            writeBoundedString(s.hudLabel, MAX_STR)
            writeNullableString(s.hudLabelKey, MAX_KEY)
            writeBoolean(s.launcher != null)
            s.launcher?.let { writeLauncher(it) }
            writeList(s.notifications, 32) { writeNotification(it) }
            writeBoolean(s.unitStrip != null)
            s.unitStrip?.let { writeUnitStrip(it) }
            writeBoolean(s.dialog != null)
            s.dialog?.let { writeDialog(it) }
        }
    }

    override fun decode(payload: ByteArray): SurfaceStateUpdate = decodeBytes(payload) {
        val key = ExtensionSurfaceKey(readBoundedString(80))
        val state = if (readBoolean()) {
            val hudLabel = readBoundedString(MAX_STR)
            val hudLabelKey = readNullableString(MAX_KEY)
            val launcher = if (readBoolean()) readLauncher() else null
            val notifications = readList(32) { readNotification() }
            val unitStrip = if (readBoolean()) readUnitStrip() else null
            val dialog = if (readBoolean()) readDialog() else null
            ExtensionSurfaceState(hudLabel, hudLabelKey, launcher, notifications, unitStrip, dialog)
        } else null
        SurfaceStateUpdate(key, state)
    }

    private fun DataOutputStream.writeAction(a: SurfaceAction) {
        writeBoundedString(a.id, 96)
        writeBoundedString(a.label, MAX_STR)
        writeNullableString(a.labelKey, MAX_KEY)
        writeNullableInt(a.accentColorArgb)
        writeBoolean(a.enabled)
    }

    private fun DataInputStream.readAction() = SurfaceAction(
        id = readBoundedString(96),
        label = readBoundedString(MAX_STR),
        labelKey = readNullableString(MAX_KEY),
        accentColorArgb = readNullableInt(),
        enabled = readBoolean(),
    )

    private fun DataOutputStream.writeToggle(t: SurfaceToggle) {
        writeBoundedString(t.id, 96)
        writeBoundedString(t.label, MAX_STR)
        writeNullableString(t.labelKey, MAX_KEY)
        writeBoolean(t.checked)
        writeNullableInt(t.accentColorArgb)
    }

    private fun DataInputStream.readToggle() = SurfaceToggle(
        id = readBoundedString(96),
        label = readBoundedString(MAX_STR),
        labelKey = readNullableString(MAX_KEY),
        checked = readBoolean(),
        accentColorArgb = readNullableInt(),
    )

    private fun DataOutputStream.writeSegment(seg: BarSegment) {
        writeBoundedString(seg.label, MAX_STR)
        writeNullableString(seg.labelKey, MAX_KEY)
        writeFloat(seg.fraction)
        writeInt(seg.colorArgb)
    }

    private fun DataInputStream.readSegment() = BarSegment(
        label = readBoundedString(MAX_STR),
        labelKey = readNullableString(MAX_KEY),
        fraction = readFloat(),
        colorArgb = readInt(),
    )

    private fun DataOutputStream.writeLauncher(l: HudLauncher) {
        writeBoundedString(l.title, MAX_STR)
        writeNullableString(l.titleKey, MAX_KEY)
        writeInt(l.badgeCount)
        writeNullableInt(l.alertColorArgb)
        writeList(l.miniBar, 32) { writeSegment(it) }
        writeNullableString(l.hotkeyHint, 32)
    }

    private fun DataInputStream.readLauncher() = HudLauncher(
        title = readBoundedString(MAX_STR),
        titleKey = readNullableString(MAX_KEY),
        badgeCount = readInt().coerceIn(0, 9_999),
        alertColorArgb = readNullableInt(),
        miniBar = readList(32) { readSegment() },
        hotkeyHint = readNullableString(32),
    )

    private fun DataOutputStream.writeNotification(n: HudNotificationCard) {
        writeBoundedString(n.id, 96)
        writeInt(n.accentColorArgb)
        writeBoundedString(n.title, MAX_STR)
        writeNullableString(n.titleKey, MAX_KEY)
        writeBoundedString(n.subtitle, MAX_STR)
        writeNullableString(n.subtitleKey, MAX_KEY)
        writeNullableFloat(n.progress)
        writeList(n.actions, 16) { writeAction(it) }
    }

    private fun DataInputStream.readNotification() = HudNotificationCard(
        id = readBoundedString(96),
        accentColorArgb = readInt(),
        title = readBoundedString(MAX_STR),
        titleKey = readNullableString(MAX_KEY),
        subtitle = readBoundedString(MAX_STR),
        subtitleKey = readNullableString(MAX_KEY),
        progress = readNullableFloat(),
        actions = readList(16) { readAction() },
    )

    private fun DataOutputStream.writeUnitStrip(u: HudUnitStrip) {
        writeLong(u.unitId)
        writeInt(u.accentColorArgb)
        writeBoundedString(u.title, MAX_STR)
        writeBoundedString(u.status, MAX_STR)
        writeNullableString(u.statusKey, MAX_KEY)
        writeList(u.actions, 16) { writeAction(it) }
        writeBoundedString(u.openPanelLabel, MAX_STR)
        writeNullableString(u.openPanelLabelKey, MAX_KEY)
    }

    private fun DataInputStream.readUnitStrip() = HudUnitStrip(
        unitId = readLong(),
        accentColorArgb = readInt(),
        title = readBoundedString(MAX_STR),
        status = readBoundedString(MAX_STR),
        statusKey = readNullableString(MAX_KEY),
        actions = readList(16) { readAction() },
        openPanelLabel = readBoundedString(MAX_STR),
        openPanelLabelKey = readNullableString(MAX_KEY),
    )

    private fun DataOutputStream.writeRow(r: PanelRow) {
        writeBoundedString(r.id, 96)
        writeNullableInt(r.accentColorArgb)
        writeBoundedString(r.title, MAX_STR)
        writeNullableString(r.titleKey, MAX_KEY)
        writeBoundedString(r.badge, MAX_STR)
        writeNullableString(r.badgeKey, MAX_KEY)
        writeNullableInt(r.badgeColorArgb)
        writeBoundedString(r.subtitle, MAX_STR)
        writeNullableString(r.subtitleKey, MAX_KEY)
        writeList(r.actions, 24) { writeAction(it) }
        writeBoolean(r.collapsibleActions)
        writeBoolean(r.initiallyExpanded)
    }

    private fun DataInputStream.readRow() = PanelRow(
        id = readBoundedString(96),
        accentColorArgb = readNullableInt(),
        title = readBoundedString(MAX_STR),
        titleKey = readNullableString(MAX_KEY),
        badge = readBoundedString(MAX_STR),
        badgeKey = readNullableString(MAX_KEY),
        badgeColorArgb = readNullableInt(),
        subtitle = readBoundedString(MAX_STR),
        subtitleKey = readNullableString(MAX_KEY),
        actions = readList(24) { readAction() },
        collapsibleActions = readBoolean(),
        initiallyExpanded = readBoolean(),
    )

    private fun DataOutputStream.writeBlock(b: PanelBlock) {
        when (b) {
            is PanelBlock.SegmentedBarBlock -> {
                writeByte(1)
                writeBoundedString(b.id, 96)
                writeBoundedString(b.title, MAX_STR)
                writeNullableString(b.titleKey, MAX_KEY)
                writeBoundedString(b.notice, MAX_STR)
                writeNullableString(b.noticeKey, MAX_KEY)
                writeNullableInt(b.noticeColorArgb)
                writeList(b.segments, 64) { writeSegment(it) }
            }
            is PanelBlock.SectionCardBlock -> {
                writeByte(2)
                writeBoundedString(b.id, 96)
                writeNullableInt(b.accentColorArgb)
                writeBoundedString(b.title, MAX_STR)
                writeNullableString(b.titleKey, MAX_KEY)
                writeBoundedString(b.subtitle, MAX_STR)
                writeNullableString(b.subtitleKey, MAX_KEY)
                writeBoundedString(b.badge, MAX_STR)
                writeNullableString(b.badgeKey, MAX_KEY)
                writeNullableInt(b.badgeColorArgb)
                writeList(b.headerActions, 16) { writeAction(it) }
                writeList(b.rows, 128) { writeRow(it) }
                writeList(b.footerActions, 32) { writeAction(it) }
            }
            is PanelBlock.NoticeBlock -> {
                writeByte(3)
                writeBoundedString(b.id, 96)
                writeBoundedString(b.text, MAX_STR)
                writeNullableString(b.textKey, MAX_KEY)
                writeNullableInt(b.accentColorArgb)
            }
            is PanelBlock.FeedBlock -> {
                writeByte(4)
                writeBoundedString(b.id, 96)
                writeBoundedString(b.title, MAX_STR)
                writeNullableString(b.titleKey, MAX_KEY)
                writeList(b.entries, 128) { e ->
                    writeBoundedString(e.id, 96)
                    writeBoundedString(e.timestamp, 32)
                    writeBoundedString(e.text, MAX_STR)
                    writeNullableInt(e.colorArgb)
                }
            }
        }
    }

    private fun DataInputStream.readBlock(): PanelBlock = when (val tag = readUnsignedByte()) {
        1 -> PanelBlock.SegmentedBarBlock(
            id = readBoundedString(96),
            title = readBoundedString(MAX_STR),
            titleKey = readNullableString(MAX_KEY),
            notice = readBoundedString(MAX_STR),
            noticeKey = readNullableString(MAX_KEY),
            noticeColorArgb = readNullableInt(),
            segments = readList(64) { readSegment() },
        )
        2 -> PanelBlock.SectionCardBlock(
            id = readBoundedString(96),
            accentColorArgb = readNullableInt(),
            title = readBoundedString(MAX_STR),
            titleKey = readNullableString(MAX_KEY),
            subtitle = readBoundedString(MAX_STR),
            subtitleKey = readNullableString(MAX_KEY),
            badge = readBoundedString(MAX_STR),
            badgeKey = readNullableString(MAX_KEY),
            badgeColorArgb = readNullableInt(),
            headerActions = readList(16) { readAction() },
            rows = readList(128) { readRow() },
            footerActions = readList(32) { readAction() },
        )
        3 -> PanelBlock.NoticeBlock(
            id = readBoundedString(96),
            text = readBoundedString(MAX_STR),
            textKey = readNullableString(MAX_KEY),
            accentColorArgb = readNullableInt(),
        )
        4 -> PanelBlock.FeedBlock(
            id = readBoundedString(96),
            title = readBoundedString(MAX_STR),
            titleKey = readNullableString(MAX_KEY),
            entries = readList(128) {
                FeedEntry(
                    id = readBoundedString(96),
                    timestamp = readBoundedString(32),
                    text = readBoundedString(MAX_STR),
                    colorArgb = readNullableInt(),
                )
            },
        )
        else -> throw IllegalArgumentException("Unknown PanelBlock tag: $tag")
    }

    private fun DataOutputStream.writeDialog(d: PanelDialogSpec) {
        writeBoundedString(d.title, MAX_STR)
        writeNullableString(d.titleKey, MAX_KEY)
        writeBoundedString(d.subtitle, MAX_STR)
        writeBoolean(d.headerToggle != null)
        d.headerToggle?.let { writeToggle(it) }
        writeList(d.tabs, 16) { tab ->
            writeBoundedString(tab.id, 96)
            writeBoundedString(tab.title, MAX_STR)
            writeNullableString(tab.titleKey, MAX_KEY)
            writeList(tab.blocks, 64) { writeBlock(it) }
        }
    }

    private fun DataInputStream.readDialog() = PanelDialogSpec(
        title = readBoundedString(MAX_STR),
        titleKey = readNullableString(MAX_KEY),
        subtitle = readBoundedString(MAX_STR),
        headerToggle = if (readBoolean()) readToggle() else null,
        tabs = readList(16) {
            PanelTab(
                id = readBoundedString(96),
                title = readBoundedString(MAX_STR),
                titleKey = readNullableString(MAX_KEY),
                blocks = readList(64) { readBlock() },
            )
        },
    )
}

internal object MapOverlayUpdateCodec : PayloadCodec<MapOverlayUpdate> {
    private const val MAX_AREAS = 4_096
    private const val MAX_BORDERS = 16_384
    private const val MAX_CELLS = 262_144

    override fun encode(value: MapOverlayUpdate): ByteArray = encodeBytes {
        writeBoundedString(value.id, 80)
        val layer = value.layer
        writeBoolean(layer != null)
        if (layer != null) {
            writeList(layer.areas, MAX_AREAS) { a ->
                writeFloat(a.left)
                writeFloat(a.top)
                writeFloat(a.right)
                writeFloat(a.bottom)
                writeInt(a.colorArgb)
                writeFloat(a.alpha)
                writeBoolean(a.onlyWhenPlacing)
            }
            writeList(layer.borders, MAX_BORDERS) { b ->
                writeFloat(b.x1)
                writeFloat(b.y1)
                writeFloat(b.x2)
                writeFloat(b.y2)
                writeInt(b.colorArgb)
                writeBoolean(b.dashed)
                writeBoolean(b.onlyWhenPlacing)
            }
            val grid = layer.minimapGrid
            writeBoolean(grid != null)
            if (grid != null) {
                val total = grid.columns * grid.rows
                require(total in 1..MAX_CELLS) { "Minimap grid exceeds limit: $total" }
                writeFloat(grid.cellSize)
                writeShort(grid.columns)
                writeShort(grid.rows)
                writeFloat(grid.worldAlpha)
                writeRleInts(grid.cellColorsArgb)
            }
        }
    }

    override fun decode(payload: ByteArray): MapOverlayUpdate = decodeBytes(payload) {
        val id = readBoundedString(80)
        require(id.isNotBlank()) { "Blank overlay id" }
        val layer = if (readBoolean()) {
            val areas = readList(MAX_AREAS) {
                WorldAreaOverlay(
                    left = readFiniteFloat(),
                    top = readFiniteFloat(),
                    right = readFiniteFloat(),
                    bottom = readFiniteFloat(),
                    colorArgb = readInt(),
                    alpha = readFiniteFloat().coerceIn(0f, 1f),
                    onlyWhenPlacing = readBoolean(),
                )
            }
            val borders = readList(MAX_BORDERS) {
                WorldBorderSegment(
                    x1 = readFiniteFloat(),
                    y1 = readFiniteFloat(),
                    x2 = readFiniteFloat(),
                    y2 = readFiniteFloat(),
                    colorArgb = readInt(),
                    dashed = readBoolean(),
                    onlyWhenPlacing = readBoolean(),
                )
            }
            val minimapGrid = if (readBoolean()) {
                val cellSize = readFiniteFloat()
                val columns = readUnsignedShort()
                val rows = readUnsignedShort()
                val worldAlpha = readFiniteFloat().coerceIn(0f, 1f)
                val total = columns.toLong() * rows.toLong()
                require(columns > 0 && rows > 0 && total in 1..MAX_CELLS) { "Invalid minimap grid: ${columns}x$rows" }
                val colors = readRleInts(total.toInt())
                MinimapGridOverlay(cellSize, columns, rows, colors, worldAlpha)
            } else null
            MapOverlayLayer(areas, borders, minimapGrid)
        } else null
        MapOverlayUpdate(id, layer)
    }

    private fun DataOutputStream.writeRleInts(values: IntArray) {
        val len = values.size
        var runCount = 0
        var i = 0
        while (i < len) {
            val v = values[i]
            var count = 1
            while (i + count < len && values[i + count] == v && count < 65_535) count++
            runCount++
            i += count
        }
        writeInt(runCount)
        i = 0
        while (i < len) {
            val v = values[i]
            var count = 1
            while (i + count < len && values[i + count] == v && count < 65_535) count++
            writeShort(count)
            writeInt(v)
            i += count
        }
    }

    private fun DataInputStream.readRleInts(expectedSize: Int): IntArray {
        val runCount = readInt()
        require(runCount in 0..expectedSize) { "Invalid RLE run count: $runCount" }
        val out = IntArray(expectedSize)
        var pos = 0
        repeat(runCount) {
            val count = readUnsignedShort()
            require(count > 0 && pos + count <= expectedSize) { "RLE overflow" }
            val v = readInt()
            out.fill(v, pos, pos + count)
            pos += count
        }
        require(pos == expectedSize) { "RLE size mismatch: $pos != $expectedSize" }
        return out
    }
}

internal object SyncedRulesUpdateCodec : PayloadCodec<SyncedRulesUpdate> {
    private const val MAX_PAIRS = 1_024
    private const val MAX_CELLS = 262_144

    override fun encode(value: SyncedRulesUpdate): ByteArray = encodeBytes {
        val s = value.state
        writeBoolean(s != null)
        if (s != null) {
            writeList(s.ceasefirePairs, MAX_PAIRS) { (a, b) ->
                writeByte(a)
                writeByte(b)
            }
            val grid = s.areaGrid
            writeBoolean(grid != null)
            if (grid != null) {
                val total = grid.columns * grid.rows
                require(total in 1..MAX_CELLS) { "Area grid exceeds limit: $total" }
                writeFloat(grid.cellSize)
                writeShort(grid.columns)
                writeShort(grid.rows)
                writeBoolean(grid.blocksMovement)
                writeRleBytes(grid.blockedCells)
            }
        }
    }

    override fun decode(payload: ByteArray): SyncedRulesUpdate = decodeBytes(payload) {
        val state = if (readBoolean()) {
            val pairs = readList(MAX_PAIRS) {
                readUnsignedByte() to readUnsignedByte()
            }
            val grid = if (readBoolean()) {
                val cellSize = readFiniteFloat()
                val columns = readUnsignedShort()
                val rows = readUnsignedShort()
                val blocksMovement = readBoolean()
                val total = columns.toLong() * rows.toLong()
                require(columns > 0 && rows > 0 && total in 1..MAX_CELLS) { "Invalid area grid: ${columns}x$rows" }
                val cells = readRleBytes(total.toInt())
                SyncedAreaGrid(cellSize, columns, rows, cells, blocksMovement)
            } else null
            SyncedRoomRulesState(pairs, grid)
        } else null
        SyncedRulesUpdate(state)
    }

    private fun DataOutputStream.writeRleBytes(values: ByteArray) {
        val len = values.size
        var runCount = 0
        var i = 0
        while (i < len) {
            val v = values[i]
            var count = 1
            while (i + count < len && values[i + count] == v && count < 65_535) count++
            runCount++
            i += count
        }
        writeInt(runCount)
        i = 0
        while (i < len) {
            val v = values[i]
            var count = 1
            while (i + count < len && values[i + count] == v && count < 65_535) count++
            writeShort(count)
            writeByte(v.toInt())
            i += count
        }
    }

    private fun DataInputStream.readRleBytes(expectedSize: Int): ByteArray {
        val runCount = readInt()
        require(runCount in 0..expectedSize) { "Invalid RLE run count: $runCount" }
        val out = ByteArray(expectedSize)
        var pos = 0
        repeat(runCount) {
            val count = readUnsignedShort()
            require(count > 0 && pos + count <= expectedSize) { "RLE overflow" }
            val v = readByte()
            out.fill(v, pos, pos + count)
            pos += count
        }
        require(pos == expectedSize) { "RLE size mismatch: $pos != $expectedSize" }
        return out
    }
}

internal object ScheduledSimMutationCodec : PayloadCodec<ScheduledSimMutation> {
    private const val MAX_ENTRIES = 64

    override fun encode(value: ScheduledSimMutation): ByteArray = encodeBytes {
        writeInt(value.targetTick)
        writeLong(value.sequence)
        when (val op = value.mutation) {
            is SyncedSimMutation.SetTeamAlliances -> {
                writeByte(1)
                writeList(op.entries, MAX_ENTRIES) { entry ->
                    writeShort(entry.teamId)
                    writeInt(entry.allyTeam)
                    writeBoolean(entry.explicitAllyTeam)
                }
            }
            is SyncedSimMutation.TransferCredits -> {
                writeByte(2)
                writeShort(op.fromTeam)
                writeShort(op.toTeam)
                writeDouble(op.amount)
            }
            is SyncedSimMutation.TransferUnitsInArea -> {
                writeByte(3)
                writeShort(op.fromTeam)
                writeShort(op.toTeam)
                writeFloat(op.left)
                writeFloat(op.top)
                writeFloat(op.right)
                writeFloat(op.bottom)
            }
            is SyncedSimMutation.SetSharedControl -> {
                writeByte(4)
                writeShort(op.teamId)
                writeBoolean(op.enabled)
            }
            is SyncedSimMutation.SetTeamFrozen -> {
                writeByte(5)
                writeShort(op.teamId)
                writeBoolean(op.frozen)
            }
        }
    }

    override fun decode(payload: ByteArray): ScheduledSimMutation = decodeBytes(payload) {
        val targetTick = readInt()
        require(targetTick >= -1) { "Invalid targetTick: $targetTick" }
        val sequence = readLong()
        require(sequence >= 0L) { "Invalid sequence: $sequence" }
        val mutation = when (val tag = readUnsignedByte()) {
            1 -> SyncedSimMutation.SetTeamAlliances(
                readList(MAX_ENTRIES) {
                    val teamId = readShort().toInt()
                    val allyTeam = readInt()
                    val explicit = readBoolean()
                    require(teamId in 0..255) { "Invalid teamId: $teamId" }
                    TeamAllianceEntry(teamId, allyTeam, explicit)
                },
            )
            2 -> {
                val fromTeam = readShort().toInt()
                val toTeam = readShort().toInt()
                val amount = readDouble()
                require(fromTeam in 0..255 && toTeam in 0..255) { "Invalid credit transfer teams: $fromTeam->$toTeam" }
                require(amount.isFinite() && amount >= 0.0) { "Invalid credit transfer amount: $amount" }
                SyncedSimMutation.TransferCredits(fromTeam, toTeam, amount)
            }
            3 -> {
                val fromTeam = readShort().toInt()
                val toTeam = readShort().toInt()
                val left = readFiniteFloat()
                val top = readFiniteFloat()
                val right = readFiniteFloat()
                val bottom = readFiniteFloat()
                require(fromTeam in 0..255 && toTeam in 0..255) { "Invalid unit transfer teams: $fromTeam->$toTeam" }
                require(right >= left && bottom >= top) { "Invalid area bounds" }
                SyncedSimMutation.TransferUnitsInArea(fromTeam, toTeam, left, top, right, bottom)
            }
            4 -> {
                val teamId = readShort().toInt()
                val enabled = readBoolean()
                require(teamId in 0..255) { "Invalid teamId: $teamId" }
                SyncedSimMutation.SetSharedControl(teamId, enabled)
            }
            5 -> {
                val teamId = readShort().toInt()
                val frozen = readBoolean()
                require(teamId in 0..255) { "Invalid teamId: $teamId" }
                SyncedSimMutation.SetTeamFrozen(teamId, frozen)
            }
            else -> throw IllegalArgumentException("Unknown SyncedSimMutation tag: $tag")
        }
        ScheduledSimMutation(targetTick, sequence, mutation)
    }
}

// =================================================================================================
// Shared Binary Stream Helpers
// =================================================================================================

private inline fun encodeBytes(write: DataOutputStream.() -> Unit): ByteArray {
    val buffer = ByteArrayOutputStream()
    DataOutputStream(buffer).use(write)
    return buffer.toByteArray()
}

private inline fun <T> decodeBytes(payload: ByteArray, read: DataInputStream.() -> T): T =
    DataInputStream(ByteArrayInputStream(payload)).use { input ->
        read(input).also { require(input.available() == 0) { "Trailing bytes in payload" } }
    }

private fun DataOutputStream.writeBoundedString(value: String, maxLen: Int) {
    val clipped = if (value.length <= maxLen) value else value.take(maxLen)
    writeUTF(clipped)
}

private fun DataInputStream.readBoundedString(maxLen: Int): String {
    val s = readUTF()
    require(s.length <= maxLen) { "String exceeds limit $maxLen" }
    return s
}

private fun DataOutputStream.writeNullableString(value: String?, maxLen: Int) {
    writeBoolean(value != null)
    if (value != null) writeBoundedString(value, maxLen)
}

private fun DataInputStream.readNullableString(maxLen: Int): String? =
    if (readBoolean()) readBoundedString(maxLen) else null

private fun DataOutputStream.writeNullableInt(value: Int?) {
    writeBoolean(value != null)
    if (value != null) writeInt(value)
}

private fun DataInputStream.readNullableInt(): Int? =
    if (readBoolean()) readInt() else null

private fun DataOutputStream.writeNullableFloat(value: Float?) {
    writeBoolean(value != null)
    if (value != null) writeFloat(value)
}

private fun DataInputStream.readNullableFloat(): Float? =
    if (readBoolean()) readFiniteFloat() else null

private fun DataInputStream.readFiniteFloat(): Float {
    val f = readFloat()
    require(f.isFinite()) { "Non-finite float in payload" }
    return f
}

private inline fun <T> DataOutputStream.writeList(items: List<T>, maxCount: Int, writeItem: DataOutputStream.(T) -> Unit) {
    val limited = if (items.size <= maxCount) items else items.take(maxCount)
    writeShort(limited.size)
    for (item in limited) writeItem(item)
}

private inline fun <T> DataInputStream.readList(maxCount: Int, readItem: DataInputStream.() -> T): List<T> {
    val count = readUnsignedShort()
    require(count <= maxCount) { "List size $count exceeds limit $maxCount" }
    return List(count) { readItem() }
}
