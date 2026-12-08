/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.latejoin

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.api.net.isRwppCommandCarrier
import io.github.rwpp.api.game.map.MapPreviewGenerationService
import io.github.rwpp.api.game.map.MapSpawnPosition
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

internal object LateJoinRuntime {
    @Volatile private var active: LateJoinSession? = null

    fun attach(session: LateJoinSession) {
        active = session
    }

    fun detach(session: LateJoinSession) {
        if (active === session) active = null
        session.close()
    }

    fun forNetwork(network: NetworkEngine?): LateJoinSession? =
        active?.takeIf { network != null && it.isRunning(network) }

    fun holdPacket(connection: Connection, packet: Packet): Boolean {
        val session = active ?: return false
        return when (packet.type) {
            10 -> session.isPending(connection) && !packet.isRwppCommandCarrier(fromServer = true)
            30 -> session.isPending(connection)
            35 -> session.isPending(connection) && !session.isReceivingSnapshot(connection)
            // In protocol 141+ the roster's first boolean follows the recipient team ID.
            // The initial full roster is needed before the peer can negotiate RWPP capabilities.
            115 -> connection.version >= 141 && packet.data?.getOrNull(Int.SIZE_BYTES) == 1.toByte() &&
                session.hasUnpublishedTeams()
            else -> false
        }
    }

    fun isPending(connection: Connection?): Boolean = connection != null && active?.isPending(connection) == true
}

internal class LateJoinSession(private val role: JoinRole, private val room: GameRoom) {
    private data class MapKey(val path: String, val type: GameSetupMapType)
    private data class SpawnCatalog(val key: MapKey, val positions: List<MapSpawnPosition>)

    private class Pending(val team: Team) {
        var nextStartAttemptNanos = System.nanoTime() + 250_000_000L
        var started = false
        @Volatile var published = false
        @Volatile var receivingSnapshot = false
    }

    private val pending = ConcurrentHashMap<Connection, Pending>()
    private var snapshotRoster = emptyList<Pending>()
    private var snapshotRecorded = false
    private val mapReader = MapPreviewGenerationService()
    private var mapReadJob: Job? = null
    private var reading: MapKey? = null
    @Volatile private var catalog: SpawnCatalog? = null

    fun isRunning(network: NetworkEngine): Boolean =
        network.networked && network.isServer && !network.singlePlayerServer &&
            network.gameStarted && !network.serverEndedGame && !room.rwppOptions.value.aoiEnabled

    fun rejectionReason(network: NetworkEngine): String? = when {
        network.gameSetup.lockedRoom -> lateJoinText("locked")
        role == JoinRole.OBSERVER && !network.gameSetup.allowSpectators -> lateJoinText("noSpectators")
        role == JoinRole.PLAYER && positions() == null -> lateJoinText("preparing")
        else -> null
    }

    fun refreshMap() {
        if (role != JoinRole.PLAYER) return
        val map = room.selectedMap
        val key = map.key()
        if (reading == key || catalog?.key == key) return
        mapReadJob?.cancel()
        reading = key
        mapReadJob = GameScope.launch {
            catalog = SpawnCatalog(key, mapReader.spawnPositions(map))
            reading = null
        }
    }

    private fun GameMap.key() = MapKey(enginePath, mapType)

    private fun positions(): List<MapSpawnPosition>? =
        catalog?.takeIf { it.key == room.selectedMap.key() }?.positions

    fun preferMapSeat(nativeSlot: Int): Int {
        if (role != JoinRole.PLAYER || nativeSlot < 0) return nativeSlot
        return positions().orEmpty().firstOrNull { it.slot in 0 until Team.maxTeamId && Team.getTeam(it.slot) == null }
            ?.slot ?: nativeSlot
    }

    fun reserve(network: NetworkEngine, team: Team) {
        val connection = network.connections.filterIsInstance<Connection>().firstOrNull { it.player === team } ?: return
        // Reserve a slot immediately so neither lobby rules nor defeat checks turn it into an active team.
        team.allyTeam = -3
        team.wipedOut = true
        team.credits = 0.0
        connection.resyncRequested = false
        pending[connection] = Pending(team)
    }

    fun isPending(connection: Connection): Boolean = pending.containsKey(connection)

    fun isReceivingSnapshot(connection: Connection): Boolean = pending[connection]?.receivingSnapshot == true

    fun hasUnpublishedTeams(): Boolean = pending.values.any { !it.published }

    fun clearPending() {
        pending.clear()
        snapshotRoster = emptyList()
        snapshotRecorded = false
    }

    fun close() {
        clearPending()
        mapReadJob?.cancel()
    }

    fun update(network: NetworkEngine) {
        if (pending.isEmpty() || GameEngine.getInstance()?.map?.mapLoaded != true) return
        val now = System.nanoTime()
        var snapshotNeeded = false
        for ((connection, join) in pending) {
            if (!connection.connected || !connection.isOpen || connection.player !== join.team) {
                pending.remove(connection, join)
                continue
            }
            val readiness = connection as? LateJoinReadyAccess ?: continue
            if (!join.started && now >= join.nextStartAttemptNanos) {
                join.nextStartAttemptNanos = now + 3_000_000_000L
                readiness.setLateJoinClientReady(false)
                join.started = network.sendStartGame(connection, true)
            }
            snapshotNeeded = snapshotNeeded || (join.started && readiness.lateJoinClientReady())
        }
        if (snapshotNeeded) network.requestQuickResync()
    }

    /** Runs at the native lockstep barrier immediately before the engine writes its resync save. */
    fun prepareSnapshot(network: NetworkEngine) {
        if (pending.isEmpty()) return
        val engine = GameEngine.getInstance() ?: return
        val ready = pending.entries.filter { (connection, join) ->
            join.started && connection.connected && connection.isOpen && connection.player === join.team &&
                (connection as? LateJoinReadyAccess)?.lateJoinClientReady() == true
        }.sortedBy { it.value.team.teamId }
        if (ready.isEmpty()) return
        snapshotRoster = pending.values.toList()
        snapshotRecorded = false
        for ((_, join) in ready) {
            if (role == JoinRole.PLAYER && !placeLateJoinBase(engine, network, join.team, positions().orEmpty())) {
                network.sendSystemMessage("${join.team.name}: ${lateJoinText("noSite")}")
            }
            join.receivingSnapshot = true
        }
        network.assignTeamDisplaySlots()
        network.markPlayerListDirty()
        // The native in-game roster updates only carry pings. Existing players need the same new
        // team and unit IDs from this snapshot before the next lockstep command is sent.
        for (connection in network.connections.filterIsInstance<Connection>()) {
            if (connection.connected && connection.isOpen && !connection.isRelay &&
                (!isPending(connection) || isReceivingSnapshot(connection))
            ) {
                connection.resyncRequested = true
            }
        }
    }

    fun recordSnapshot(network: NetworkEngine, data: ByteArray) {
        if (snapshotRoster.isEmpty() || snapshotRecorded) return
        val engine = GameEngine.getInstance() ?: return
        val tick = engine.simulationTick
        engine.replayEngine.recordResyncData(data, tick, tick, engine.gameTimeMillis, network.currentStepRate, 1f)
        snapshotRecorded = true
    }

    fun completeSnapshot() {
        if (snapshotRoster.isEmpty()) return
        val included = snapshotRoster
        snapshotRoster = emptyList()
        for (join in included) join.published = true
        pending.entries.removeIf { (_, join) -> join.receivingSnapshot }
    }
}
