/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.mixin.network

import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwpp.api.game.impl.NativeReconnectSupport
import io.github.rwpp.api.game.impl.RoomWorldSync
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.Redirect
import kim.der.relaycn.asm.api.annotation.WrapMethod
import kim.der.relaycn.asm.api.annotation.WrapOperation
import java.util.concurrent.ConcurrentLinkedQueue

private const val PACKET = "Lcom/corrodinggames/rts/gameFramework/network/Packet;"
private const val CONNECTION = "Lcom/corrodinggames/rts/gameFramework/network/Connection;"
private const val PROCESS_SYSTEM_PACKET = "processSystemPacket($PACKET)V"

// Run at priority 1040 so processSystemPacket hooks target the native registration body
// before NativeReconnectPacketScopeMixin (1030) and ClientSessionSafetyMixin (1000) wrap it.
@AsmMixin("com/corrodinggames/rts/gameFramework/network/NetworkEngine", priority = 1040)
object NativeReconnectNetworkMixin {
    @AsmInject(method = "updateDesyncTimers(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun waitForLocalCorrection(callback: CallbackInfo, target: Any, delta: Float) {
        if (RoomWorldSync.deferNativeSave(target as NetworkEngine)) callback.cancel()
    }

    @AsmInject(method = "reconnectToServer()Z", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun reconnectToServer(callback: CallbackInfo, target: Any) {
        callback.setReturnValue(NativeReconnectSupport.reconnectToServer(target as NetworkEngine))
    }

    @AsmInject(
        method = "startJoinServerThread(Ljava/util/ArrayList;Z)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun startJoinServerThread(callback: CallbackInfo, target: Any, servers: ArrayList<*>?, showError: Boolean) {
        if (NativeReconnectSupport.startJoinServerThread(target as NetworkEngine, servers, showError)) {
            callback.cancel()
        }
    }

    @AsmInject(method = "disconnect(Ljava/lang/String;)V", target = InjectionPoint.HEAD, require = 1)
    fun clearReconnectOnDisconnect(target: Any, reason: String?) {
        NativeReconnectSupport.onDisconnect(target as NetworkEngine)
    }

    @AsmInject(method = "resetNetworkState(Z)V", target = InjectionPoint.TAIL, require = 1)
    fun clearReconnectOnReset(target: Any, keepTeams: Boolean) {
        NativeReconnectSupport.onResetNetworkState(target as NetworkEngine)
    }

    @JvmStatic
    @WrapOperation(
        method = PROCESS_SYSTEM_PACKET,
        at = At(
            InjectionPoint.INVOKE,
            target = "com.corrodinggames.rts.gameFramework.network.NetworkCallbacks.onPlayerJoined(${CONNECTION}Ljava/lang/String;Ljava/lang/String;)V",
        ),
        require = 1,
    )
    fun captureSupersededPlayerConnections(
        callbacks: Any,
        connection: Connection?,
        name: String?,
        previousName: String?,
        original: Operation<Unit>,
    ) {
        NativeReconnectSupport.captureSupersededConnectionsInsideLock(connection)
        original.call(callbacks, connection, name, previousName)
    }

    @AsmInject(method = "prepareClientsForResync()V", target = InjectionPoint.TAIL, require = 1)
    fun clearQuickResyncLatchAfterFullResyncPrep(target: Any) {
        NativeReconnectSupport.onPrepareClientsForResync(target as NetworkEngine)
    }

    @AsmInject(method = "update(F)V", target = InjectionPoint.TAIL, require = 1)
    fun recoverStalledReconnectResync(target: Any, delta: Float) {
        NativeReconnectSupport.onServerUpdate(target as NetworkEngine)
    }
}

// Wraps processSystemPacket after all priority >= 1000 body injections (including NetworkEventMixin)
// so superseded connections captured inside teamsLock are closed outside teamsLock and scopes unwind in finally.
@AsmMixin("com/corrodinggames/rts/gameFramework/network/NetworkEngine", priority = 950)
object NativeReconnectPacketScopeMixin {
    @WrapMethod(method = PROCESS_SYSTEM_PACKET, require = 1)
    fun scopeSystemPacket(packet: Packet, original: Operation<Unit>) {
        NativeReconnectSupport.wrapSystemPacket(packet.connection) {
            original.call(packet)
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/network/NewConnectionRunnable")
object NativeReconnectAcceptMixin {
    @JvmStatic
    @Redirect(
        method = "isIpAllowed(Ljava/net/InetAddress;Z)Z",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java.util.concurrent.ConcurrentLinkedQueue.iterator()Ljava/util/Iterator;",
        ),
        require = 1,
    )
    fun openConnectionsIterator(connections: ConcurrentLinkedQueue<*>): Iterator<Any?> =
        NativeReconnectSupport.openConnectionsIterator(connections)
}
