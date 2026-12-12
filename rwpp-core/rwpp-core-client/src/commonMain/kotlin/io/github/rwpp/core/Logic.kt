/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.core

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.mod.Mod
import io.github.rwpp.RwppExtensionRuntime
import io.github.rwpp.api.Initialization
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.ModCheckEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.PlayerIds
import io.github.rwpp.api.io.SizeUtils
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.packets.ModPacket
import io.github.rwpp.api.net.packets.ModPackets
import io.github.rwpp.api.net.packets.ModTransferHost
import io.github.rwpp.api.net.registerPacketListener
import io.github.rwpp.api.server.ServerInfoResponder
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.reloadMods
import io.github.rwpp.modDir
import io.github.rwpp.ui.UI
import io.github.rwpp.api.ui.aero.BorderCard
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.widget.v2.*
import io.github.rwpp.api.ui.aero.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.*

//typealias TargetPositionWithUnits = Triple<Double, Double, List<GameUnit>>

object Logic : Initialization {
    private val modDownloadMutex = Mutex()
    private var modQueue: LinkedList<String>? = null
    private var requiredMods: List<String>? = null

    override fun init() {
        registerListeners()

        val owner = EventOwner(RwppExtensionRuntime.extensionContext)
        GlobalEventChannel.filter(ModCheckEvent::class).subscribeAlways(owner) { event ->
            val room = appKoin.get<Game>().gameRoom
            val option = room.option
            if (room.isHost || !option.canTransferMod) return@subscribeAlways
            val required = event.requiredMods
            // Compare with the same name that the transfer protocol uses. The file name and the
            // mod title differ for many mods; mixing the two used to report every mod as missing.
            val allMods = GameEngine.getInstance().modManager.refreshModList().filterIsInstance<Mod>()
            val available = allMods.map(ModTransferHost::displayName).toSet()
            val missingMods = required.filter { it !in available }
            // Only suppress the native mismatch report while a download is about to replace the
            // local mod table. When every named mod is already present, the native report is the
            // only check for a same-name mod with different contents. Cancelling it allowed a
            // client to start and reconnect with a different unit table, which desynchronises
            // every following frame and survives a resync save.
            if (missingMods.isNotEmpty()) event.cancel()
            GameScope.launch {
                if (room.isHost || room.option !== option) return@launch
                val net = appKoin.get<Net>()
                if (missingMods.isEmpty()) {
                    net.sendPacketToServer(ModPacket.RequestPacket())
                    allMods.forEach { mod ->
                        if (ModTransferHost.displayName(mod) in required) mod.disabled = false
                    }
                    reloadMods()
                    net.sendPacketToServer(ModPacket.ModReloadFinishPacket())
                } else {
                    modQueue = LinkedList(missingMods)
                    requiredMods = required
                    net.sendPacketToServer(
                        ModPacket.RequestPacket().apply { this.mods = missingMods.joinToString(",") })
                    showDownloadingDialog()
                    setDownloadingTitle(0)
                }
            }
        }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) {
            GameScope.launch {
                modQueue = null
                requiredMods = null
            }
        }

    }

    override fun onGameLoaded() {
        GameScope.launch {
            when (appKoin.get<Settings>().effectLimitForAllEffects) {
                "Zero" -> setEffectLimits(0)
                "Unlimited" -> setEffectLimits(Int.MAX_VALUE)
            }
        }
    }

    fun getNextPlayerId(): Int = PlayerIds.next()

    fun registerListeners() {
        val owner = EventOwner(RwppExtensionRuntime.extensionContext)
        val game = appKoin.get<Game>()
        val net = appKoin.get<Net>()
        ServerInfoResponder.install(owner, net, RwppClientServerInfo)
        net.registerPacketListener(owner, ModPackets.MOD_DATA) { _, packet ->
            val name = packet.name
            val data = packet.modBytes
            val index = packet.index
            GameScope.launch {
                modDownloadMutex.withLock {
                    val room = game.gameRoom
                    val queue = modQueue ?: return@withLock
                    val downloadSession = room.sessionToken
                    if (room.isHost || !room.option.canTransferMod) return@withLock
                    runCatching {
                        require(name.isNotBlank() && '/' !in name && '\\' !in name && ':' !in name) { "Invalid mod name" }
                        // Consume by name, not by queue head. The host now sends in the requested
                        // order, but a duplicate or delayed packet must not shift every later mod.
                        require(queue.remove(name)) { "Unexpected downloaded mod: $name" }
                        setDownloadingTitle(index + 1)
                        withContext(Dispatchers.IO) {
                            val target = File(modDir, "$name.rwmod")
                            check(target.absoluteFile.parentFile.let { it.isDirectory || it.mkdirs() }) {
                                "Cannot create the native mod directory"
                            }
                            target.writeBytes(data)
                        }
                        // The room may have disconnected while the file was being written.
                        if (modQueue !== queue) return@runCatching
                        if (queue.isEmpty()) {
                            val required = requiredMods ?: return@runCatching
                            GameEngine.getInstance().modManager.refreshModList().filterIsInstance<Mod>().forEach {
                                it.disabled = ModTransferHost.displayName(it) !in required
                            }
                            reloadMods()
                            val available = GameEngine.getInstance().modManager.refreshModList().filterIsInstance<Mod>()
                                .map(ModTransferHost::displayName)
                            require(required.all { it in available }) { "Required mods were not found" }
                            net.sendPacketToServer(ModPacket.ModReloadFinishPacket())
                            withContext(Dispatchers.Main) { UI.showDialog(null) }
                        }
                    }.onFailure {
                        if (modQueue === queue) {
                            room.disconnectIfSession(downloadSession, "Mod download failed.")
                            GameScope.launch(Dispatchers.Main) {
                                UI.showWarning(
                                    "Mod download failed: ${it.message}",
                                    true
                                )
                            }
                        }
                    }
                }
            }
            true
        }
    }

    private var receivingNetworkDialogTitle by mutableStateOf("")
    private var showNetworkDialog by mutableStateOf(false)

    private fun showDownloadingDialog() {
        GameScope.launch(Dispatchers.Main) {
            UI.showDialog { dismiss ->
                BorderCard(modifier = Modifier.size(500.dp)) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        LineSpinFadeLoaderIndicator(MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(
                            receivingNetworkDialogTitle,
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(20.dp)
                                .offset(y = 50.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }

    private fun setEffectLimits(limit: Int) {
        GameEngine.getInstance().effectEngine.apply {
            limitVerylow = limit
            limitLow = limit
            limitHigh = limit
            limitVeryhigh = limit
        }
    }

    private fun setDownloadingTitle(index: Int) {
        val totalSize = appKoin.get<Game>().gameRoom.option.allModsSize
        val modCount = requiredMods!!.size
        val title =
            "Downloading ${modQueue!!.peek()}. total: ${SizeUtils.byteToMB(totalSize.toLong())}. ($index/$modCount)"
        GameScope.launch(Dispatchers.Main) {
            receivingNetworkDialogTitle = title
            showNetworkDialog = true
        }
    }
}

//经过测试，分组效果不佳，暂时不使用
/*
fun onPathfindingOptimization(targetX: Float, targetY: Float, selectedUnits: List<GameUnit>): List<TargetPositionWithUnits> {
//        val leftX = selectedUnits.minOf { it.x }
//        val rightX = selectedUnits.maxOf { it.x }
//        val topY = selectedUnits.minOf { it.y }
//        val bottomY = selectedUnits.maxOf { it.y }
    // 简单距离迭代，计算每个单位到其他单位的距离，并将距离较短的单位放入同一组
    val groups = mutableListOf<TargetPositionWithUnits>()
    val unassignedUnits = selectedUnits.toMutableList()
    val maxDistance = 10
    while (unassignedUnits.isNotEmpty()) {
        val group = mutableListOf<GameUnit>()
        groups.add(Triple(targetX.toDouble(), targetY.toDouble(), group))
        group.add(unassignedUnits.removeAt(0))
        for (i in unassignedUnits.indices) {
            val unit = unassignedUnits[i]
            val distance = sqrt((unit.x - group.last().x) * (unit.x - group.last().x) + (unit.y - group.last().y) * (unit.y - group.last().y))
            if (distance <= maxDistance) {
                group.add(unassignedUnits.removeAt(i))
            }
        }
    }

    return groups
}*/
