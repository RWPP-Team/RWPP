/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.host

import java.io.DataInputStream
import java.io.DataOutputStream

data class LobbyPlayer(
    val id: Int,
    val team: Int,
    val name: String,
    val isAi: Boolean = false,
    val allyTeam: Int = team,
    val aiDifficulty: Int = 0,
    val pingMillis: Int = -1,
)

data class LobbyState(
    val settings: RoomSettings,
    val players: List<LobbyPlayer>,
    val hostId: Int?,
    val started: Boolean,
    val revision: Long,
    val afkRequester: Int? = null,
    val afkSeconds: Int = 0,
    val serverId: String = "aoi-veil",
    val phase: RoomPhase = if (started) RoomPhase.MATCH else RoomPhase.LOBBY,
    /** Winner summary of the match that just ended. Null while no result is pending. */
    val result: String? = null,
    /** Seconds left before the room leaves its current phase. Zero when nothing is pending. */
    val countdown: Int = 0,
    /** Bumped on every phase change. The network layer rebuilds its room on a new epoch. */
    val epoch: Long = 0,
)

/** Only public room rules cross the connection. No credential or invitation is serialized. */
object LobbyCodec {
    fun write(out: DataOutputStream, state: LobbyState) {
        with(state.settings) {
            out.writeUTF(map)
            out.writeUTF(mapHash)
            out.writeInt(players)
            out.writeInt(port)
            out.writeInt(tickHz)
            out.writeInt(unitCap)
            out.writeInt(startingCredits)
            out.writeInt(startingUnits)
            out.writeInt(seed)
            allies.forEach(out::writeInt)
            out.writeInt(updateHz)
            out.writeInt(bandwidthKiB)
            out.writeInt(predictionMillis)
            out.writeBoolean(localSimulation)
            out.writeBoolean(clientFogDisabled)
            out.writeInt(aiDifficulty)
            out.writeFloat(incomeMultiplier)
            out.writeBoolean(noNukes)
            out.writeBoolean(sharedControl)
            out.writeInt(fogMode)
            out.writeBoolean(revealedMap)
        }
        out.writeInt(state.players.size)
        state.players.forEach {
            out.writeInt(it.id)
            out.writeInt(it.team)
            out.writeUTF(it.name)
            out.writeBoolean(it.isAi)
            out.writeInt(it.allyTeam)
            out.writeInt(it.aiDifficulty)
            out.writeInt(it.pingMillis)
        }
        out.writeInt(state.hostId ?: -1)
        out.writeBoolean(state.started)
        out.writeLong(state.revision)
        out.writeInt(state.afkRequester ?: -1)
        out.writeInt(state.afkSeconds)
        out.writeUTF(state.serverId)
        out.writeByte(state.phase.ordinal)
        out.writeBoolean(state.result != null)
        state.result?.let { out.writeUTF(it.take(256)) }
        out.writeInt(state.countdown)
        out.writeLong(state.epoch)
    }

    fun read(input: DataInputStream): LobbyState {
        val map = input.readUTF().also { require(it.length <= 512) }
        val hash = input.readUTF()
        val count = input.readInt().also { require(it in 2..100) }
        val port = input.readInt()
        val hz = input.readInt()
        val cap = input.readInt()
        val credits = input.readInt()
        val units = input.readInt()
        val seed = input.readInt()
        val allies = List(count) { input.readInt() }
        val settings = RoomSettings(
            map, hash, count, port, hz, cap, credits, units, seed, allies,
            input.readInt(), input.readInt(), input.readInt(), localSimulation = input.readBoolean(),
            clientFogDisabled = input.readBoolean(),
            aiDifficulty = input.readInt(),
            incomeMultiplier = input.readFloat(),
            noNukes = input.readBoolean(),
            sharedControl = input.readBoolean(),
            fogMode = input.readInt(),
            revealedMap = input.readBoolean(),
        )
        val size = input.readInt().also { require(it in 0..count) }
        val players = List(size) {
            LobbyPlayer(
                input.readInt(),
                input.readInt(),
                input.readUTF(),
                input.readBoolean(),
                input.readInt(),
                input.readInt(),
                input.readInt(),
            ).also {
                require(it.id in 0..199 && it.team in 0 until count && it.allyTeam in 0..99)
                require(if (it.isAi) it.id in 100..199 else it.id in 0..99)
                require(it.aiDifficulty in -2..3 && it.pingMillis in -1..300_000)
                require(it.name.toByteArray(Charsets.UTF_8).size in 1..64 && it.name.none(Char::isISOControl))
            }
        }
        require(players.map { it.id }.distinct().size == size)
        require(players.map { it.team }.distinct().size == size)
        val host = input.readInt().takeIf { it != -1 }
        require(host == null || players.any { it.id == host && !it.isAi })
        val started = input.readBoolean()
        val revision = input.readLong().also { require(it >= 0) }
        val requester = input.readInt().takeIf { it != -1 }
        val seconds = input.readInt().also { require(it in 0..30) }
        require(requester == null || players.any { it.id == requester && !it.isAi })
        val serverId = input.readUTF().also { require(it.length in 1..64 && it.none(Char::isISOControl)) }
        val phase = RoomPhase.entries[input.readByte().toInt().also { require(it in 0..2) }]
        val result = if (input.readBoolean()) {
            input.readUTF().also { require(it.length in 1..256 && it.none(Char::isISOControl)) }
        } else {
            null
        }
        val countdown = input.readInt().also { require(it in 0..300) }
        val epoch = input.readLong().also { require(it >= 0) }
        return LobbyState(
            settings, players, host, started, revision, requester, seconds, serverId,
            phase, result, countdown, epoch,
        )
    }
}
