/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.latejoin

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwpp.api.net.isRwppCommandCarrier
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyExpressionValue
import kim.der.relaycn.asm.api.annotation.Redirect
import kim.der.relaycn.asm.api.annotation.Shift

private const val PACKET = "Lcom/corrodinggames/rts/gameFramework/network/Packet;"
private const val REGISTER = "processSystemPacket($PACKET)V"
private const val CONNECTION = "Lcom/corrodinggames/rts/gameFramework/network/Connection;"
private const val SEND = "com.corrodinggames.rts.gameFramework.network.Connection.sendPacket($PACKET)V"

// Match the native registration body before the API wraps it for connection error handling.
@AsmMixin("com/corrodinggames/rts/gameFramework/network/NetworkEngine", priority = 1050)
object LateJoinNetworkMixin {
    @ModifyExpressionValue(
        method = REGISTER,
        at = At(InjectionPoint.FIELD, target = "allowJoinInProgress:Z"),
        ordinal = 0,
        require = 1,
    )
    fun allowLateJoin(allowed: Boolean): Boolean = allowed || LateJoinRuntime.forNetwork(currentNetwork()) != null

    // This native branch is only consulted for new players. Reconnects already satisfy the
    // preceding condition and start immediately using their previous team.
    @ModifyExpressionValue(
        method = REGISTER,
        at = At(InjectionPoint.FIELD, target = "allowJoinInProgress:Z"),
        ordinal = 2,
        require = 1,
    )
    fun deferLateJoinStart(allowed: Boolean): Boolean = allowed && LateJoinRuntime.forNetwork(currentNetwork()) == null

    @ModifyExpressionValue(
        method = REGISTER,
        at = At(InjectionPoint.INVOKE, target = "com.corrodinggames.rts.game.Team.findFreeTeamId()I"),
        require = 1,
    )
    fun chooseSlot(slot: Int): Int = LateJoinRuntime.forNetwork(currentNetwork())?.preferMapSeat(slot) ?: slot

    @AsmInject(
        method = REGISTER,
        target = InjectionPoint.INVOKE,
        at = At(
            InjectionPoint.INVOKE,
            target = "com.corrodinggames.rts.gameFramework.network.NetworkCallbacks.onPlayerAdded(Lcom/corrodinggames/rts/game/Team;)V",
            shift = Shift.BEFORE,
        ),
        require = 1,
    )
    fun reserveSlot(team: Team?) {
        val network = currentNetwork() ?: return
        if (team != null) LateJoinRuntime.forNetwork(network)?.reserve(network, team)
    }

    @AsmInject(method = "update(F)V", target = InjectionPoint.TAIL, require = 1)
    fun advancePending(target: Any, delta: Float) {
        val network = target as NetworkEngine
        LateJoinRuntime.forNetwork(network)?.update(network)
    }

    @AsmInject(method = "performQuickResync()V", target = InjectionPoint.HEAD, require = 1)
    fun bindTeamsToSnapshot(target: Any) {
        val network = target as NetworkEngine
        LateJoinRuntime.forNetwork(network)?.prepareSnapshot(network)
    }

    @AsmInject(method = "sendResyncSaveToConnection(${CONNECTION}[BZZ)V", target = InjectionPoint.HEAD, require = 1)
    fun saveSnapshotForReplay(target: Any, connection: Connection?, data: ByteArray?, captureDebug: Boolean, debug: Boolean) {
        val network = target as NetworkEngine
        if (data != null && !debug) LateJoinRuntime.forNetwork(network)?.recordSnapshot(network, data)
    }

    @AsmInject(method = "performQuickResync()V", target = InjectionPoint.TAIL, require = 1)
    fun finishSnapshot(target: Any) {
        val network = target as NetworkEngine
        LateJoinRuntime.forNetwork(network)?.completeSnapshot()
    }

    @AsmInject(method = "processGamePacket($PACKET)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun ignoreCommandsBeforeSnapshot(info: CallbackInfo, target: Any, packet: Packet) {
        if (!LateJoinRuntime.isPending(packet.connection)) return
        if (packet.type == 35 || (packet.type == 20 && !packet.isRwppCommandCarrier(fromServer = false))) info.cancel()
    }

    @JvmStatic
    @Redirect(method = "sendPacketToAllClients($PACKET)V", target = SEND, require = 1)
    fun sendToPlayers(connection: Connection, packet: Packet) = sendWhenReady(connection, packet)

    @JvmStatic
    @Redirect(method = "sendPacketToAllIncludingRelay($PACKET)V", target = SEND, require = 1)
    fun sendIncludingRelay(connection: Connection, packet: Packet) = sendWhenReady(connection, packet)

    @JvmStatic
    @Redirect(method = "sendPacketOnConnection($CONNECTION$PACKET)V", target = SEND, require = 1)
    fun sendToPlayer(connection: Connection, packet: Packet) = sendWhenReady(connection, packet)
}

private fun sendWhenReady(connection: Connection, packet: Packet) {
    if (!LateJoinRuntime.holdPacket(connection, packet)) connection.sendPacket(packet)
}

interface LateJoinReadyAccess {
    fun lateJoinClientReady(): Boolean
    fun setLateJoinClientReady(value: Boolean)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/network/Connection")
@AddInterface(interfaces = ["io/github/rwpp/latejoin/LateJoinReadyAccess"])
object LateJoinConnectionMixin : LateJoinReadyAccess {
    @Accessor("clientReady")
    override fun lateJoinClientReady(): Boolean = error("Generated by ASM-Framework")

    @Accessor("clientReady")
    override fun setLateJoinClientReady(value: Boolean) {
        error("Generated by ASM-Framework")
    }
}
