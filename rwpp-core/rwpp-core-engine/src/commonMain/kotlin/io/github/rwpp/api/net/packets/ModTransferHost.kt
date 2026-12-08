/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.net.packets

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.mod.Mod
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.command.CommandText
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.registerPacketListener
import io.github.rwpp.api.net.sendPacketToClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/** Sends missing mods to clients in the lobby. */
object ModTransferHost {
    const val MAX_ROOM_MOD_BYTES = 48 * 1024 * 1024
    private val transfers = Semaphore(2)
    private val activeTransfers =
        java.util.concurrent.ConcurrentHashMap.newKeySet<com.corrodinggames.rts.gameFramework.network.Connection>()
    private val readiness = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Team, Boolean>())

    internal fun hasPendingTransfers(players: List<Team>) = activeTransfers.isNotEmpty() || players.any { !isReady(it) }

    fun isReady(player: Team): Boolean = readiness[player] ?: true
    fun setReady(player: Team, ready: Boolean) {
        readiness[player] = ready
    }

    /** Protocol name for a mod. Many mods use a title that differs from their file name. */
    fun displayName(mod: Mod): String =
        mod.getTitle()?.takeIf(String::isNotBlank) ?: mod.name.orEmpty()

    fun install(owner: EventOwner, net: Net) {
        net.registerPacketListener(owner, ModPackets.MOD_REQUEST) { client, packet ->
            if (client == null || !activeTransfers.add(client)) return@registerPacketListener true
            val requested = packet.mods.split(',').map(String::trim).filter(String::isNotBlank).distinct()
            GameScope.launch {
                try {
                    val room = appKoin.get<Game>().gameRoom
                    if (!room.isHost) return@launch
                    val options = room.rwppOptions.value
                    if (!room.option.canTransferMod) {
                        if (options.exclusive && requested.isNotEmpty()) {
                            GameEngine.getInstance().networkEngine.sendKick(client, CommandText.text("rwpp.room.modTransfer.unavailable"))
                        }
                        return@launch
                    }
                    runCatching {
                        val player = room.getPlayerByClient(client) ?: return@runCatching
                        setReady(player, false)
                        val enabled = GameEngine.getInstance().modManager.refreshModList().filterIsInstance<Mod>()
                            .filter { it.isEnabled }
                        // The client consumes the stream as a queue, so send in exactly the
                        // requested order. A host-side file-system order used to reject valid
                        // transfers as soon as more than one mod was involved.
                        val sources = requested.map { name ->
                            val mod = checkNotNull(enabled.firstOrNull { displayName(it) == name }) { "Unavailable mod: $name" }
                            val path = checkNotNull(mod.sourcePath ?: mod.path) { "Missing path for mod: $name" }
                            name to File(path)
                        }
                        transfers.withPermit {
                            sources.forEachIndexed { index, (name, file) ->
                                if (!client.isOpen || !room.option.canTransferMod) return@withPermit
                                val separateTerrain = room.rwppOptions.value.aoiEnabled
                                var data = withContext(Dispatchers.IO) { modArchiveForTransfer(file, separateTerrain) }
                                // AOI can be enabled in the lobby while this archive is being read.
                                if (!separateTerrain && room.rwppOptions.value.aoiEnabled) {
                                    data = withContext(Dispatchers.IO) { modArchiveForTransfer(file, separateTerrain = true) }
                                }
                                if (!client.isOpen || !room.option.canTransferMod) return@withPermit
                                client.sendPacketToClient(ModPacket.ModPackPacket().apply {
                                    this.index = index
                                    this.name = name
                                    modBytes = data
                                })
                            }
                        }
                    }.onFailure {
                        if (it is CancellationException) throw it
                        logger().error("Mod transfer failed", it)
                        if (client.isOpen) {
                            GameEngine.getInstance().networkEngine.sendKick(client, CommandText.text("rwpp.room.modTransfer.failed"))
                        }
                    }
                } finally {
                    activeTransfers.remove(client)
                }
            }
            true
        }
        net.registerPacketListener(owner, ModPackets.MOD_READY) { client, _ ->
            GameScope.launch {
                val room = appKoin.get<Game>().gameRoom
                if (room.isHost && room.option.canTransferMod && client != null) {
                    room.getPlayerByClient(client)?.let { setReady(it, true) }
                }
            }
            true
        }
    }
}
