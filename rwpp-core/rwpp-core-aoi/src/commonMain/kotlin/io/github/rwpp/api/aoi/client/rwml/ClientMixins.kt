/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.WrappedPacket
import io.github.rwpp.api.game.impl.NativeRoomOperations
import io.github.rwpp.api.game.impl.NativeRoomInputModeration
import io.github.rwpp.api.net.impl.NativeCommandPayload
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyExpressionValue
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.Redirect
import kim.der.relaycn.asm.api.annotation.WrapOperation

/** Rules registered by RWML before ClientExtension.onLoad. No extension-owned transformer exists. */

@AsmMixin("com/corrodinggames/rts/game/map/Map")
object ClientMapMixin {
    @JvmStatic
    @AsmInject(
        method = "revealFogForTeams(FFILcom/corrodinggames/rts/game/Team;Z)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableLocalDiscovery(callback: CallbackInfo) {
        if (SessionMode.nativeGuest) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "revealFogForTeam(FFILcom/corrodinggames/rts/game/Team;Z)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableLocalTeamDiscovery(callback: CallbackInfo) {
        if (SessionMode.nativeGuest) {
            callback.cancel()
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/CommandController")
object ClientCommandControllerMixin {

    @JvmStatic
    @AsmInject(
        method = "dispatchQueuedCommands()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableDispatchQueuedCommands(callback: CallbackInfo) {
        if (SessionMode.nativeGuest) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "issueLocalCommands()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableIssueLocalCommands(callback: CallbackInfo) {
        if (SessionMode.nativeGuest) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "issueScheduledCommands()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableIssueScheduledCommands(callback: CallbackInfo) {
        if (SessionMode.nativeGuest) {
            callback.cancel()
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/GameSaver")
object ClientGameSaverMixin {

    @JvmStatic
    @AsmInject(
        method = "autoSaveGame(Ljava/lang/String;Z)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableAutoSaveGame(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "shouldAutoSave()Z",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableShouldAutoSave(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.setReturnValue(false)
        }
    }

    @JvmStatic
    @AsmInject(
        method = "autoSaveIfDue()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableAutoSaveIfDue(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "autoSaveNow()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableAutoSaveNow(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/network/Connection")
object ClientConnectionMixin {
    @JvmStatic
    @AsmInject(
        method = "sendPacket(Lcom/corrodinggames/rts/gameFramework/network/Packet;)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun filterWorldPacket(
        callback: CallbackInfo,
        connection: Any,
        packet: com.corrodinggames.rts.gameFramework.network.Packet,
    ) {
        val currentNetwork = GameEngine.getInstance()?.networkEngine
        val forwarded = if (currentNetwork?.usingRelayServer == true) packet as? WrappedPacket else null
        val nativePacket = forwarded?.packet ?: packet
        if (currentNetwork != null && NativeCommandPayload.isCarrier(nativePacket, fromServer = currentNetwork.isServer)) return
        if ((SessionMode.nativeGuest) && nativePacket.type in setOf(10, 20, 30, 31, 35)) {
            callback.cancel()
            return
        }
        if (SessionMode.nativeHost && currentNetwork?.gameStarted == true) {
            if (ProtectedNativeRuntime.allowsProtectedHostEgress(nativePacket.type)) return
            val peer = if (forwarded == null) connection as Connection
            else currentNetwork.getForwardedConnection(connection as Connection, forwarded.targetConnectionId)
            if (peer == null || !ProtectedNativeRuntime.allowsReconnectControl(peer, nativePacket)) callback.cancel()
        }
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/Unit")
object ProtectedConstructionOverlayMixin {
    @JvmStatic
    @AsmInject(method = "checkDeath()V", cancellable = true, require = 1, allow = 1)
    fun deferPredictedDeath(callback: CallbackInfo, receiver: Any) {
        if (!SessionMode.nativeGuest) return
        val unit = receiver as com.corrodinggames.rts.game.units.Unit
        if (unit.hp <= 0f && ProtectedNativeRuntime.retainConfirmedUnit(unit)) callback.cancel()
    }

    @JvmStatic
    @AsmInject(method = "getConstructionProgress()F", cancellable = true, require = 1, allow = 1)
    fun showConstructionProgress(callback: CallbackInfo, receiver: Any) {
        val unit = receiver as com.corrodinggames.rts.game.units.Unit
        if (unit.buildProgress >= 1f || unit.attachedToUnit?.let { it.buildProgress < 1f } == true) return
        ProtectedNativeRuntime.constructionProgress(unit)?.let(callback::setReturnValue)
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/buildings/Factory")
object ProtectedFactoryOverlayMixin {
    @JvmStatic
    @AsmInject(method = "getConstructionProgress()F", cancellable = true, require = 1, allow = 1)
    fun showProductionProgress(callback: CallbackInfo, receiver: Any) {
        val factory = receiver as com.corrodinggames.rts.game.units.buildings.Factory
        if (!factory.isBuiltAndNotTransported) return
        val item = factory.queuedItems.firstOrNull() as? com.corrodinggames.rts.game.units.buildings.BuildQueueItem ?: return
        ProtectedNativeRuntime.productionProgress(factory, item)?.let(callback::setReturnValue)
    }
}

@AsmMixin("com/corrodinggames/rts/game/Team")
object ProtectedTeamRosterMixin {
    internal val redactRoster = ThreadLocal<Boolean>()

    @JvmStatic
    @ModifyExpressionValue(
        method = "writeTeamState(Lcom/corrodinggames/rts/gameFramework/network/OutputNetStream;)V",
        at = At(InjectionPoint.FIELD, target = "credits:D"),
        require = 1,
    )
    fun hideCredits(credits: Double): Double = if (redactRoster.get() == true) 0.0 else credits

    @JvmStatic
    @ModifyExpressionValue(
        method = "writeTeamState(Lcom/corrodinggames/rts/gameFramework/network/OutputNetStream;)V",
        at = At(InjectionPoint.FIELD, target = "clientId2:Ljava/lang/String;"),
        require = 1,
    )
    fun hideClientId(clientId: String?): String? = if (redactRoster.get() == true) null else clientId

}

@AsmMixin("com/corrodinggames/rts/gameFramework/network/NetworkEngine")
object ClientNetworkEngineMixin {
    @JvmStatic
    @WrapOperation(
        method = "update(F)V",
        at = At(InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/CommandControllerCommand.isComplete()Z"),
        ordinal = 0,
        require = 1,
    )
    fun sendRwppOperation(command: CommandControllerCommand, original: Operation<Boolean>): Boolean =
        original.call(command) || NativeRoomOperations.sendIfTracked(command)

    // Leave issued commands available to the projected client's translator. The native loop
    // otherwise serializes them and clears the queue before the translator can consume them.
    @JvmStatic
    @WrapOperation(
        method = "update(F)V",
        at = At(InjectionPoint.INVOKE, target = "java/util/ArrayList.isEmpty()Z"),
        ordinal = 1,
        require = 1,
    )
    fun skipNativeSendLoop(commands: ArrayList<*>, original: Operation<Boolean>): Boolean =
        SessionMode.nativeGuest || original.call(commands)

    private var localObjectId = -1_000_000_000L

    @JvmStatic
    @WrapOperation(
        method = "sendUpdatePlayer(Lcom/corrodinggames/rts/gameFramework/network/Connection;)V",
        at = At(
            InjectionPoint.INVOKE,
            target = "com.corrodinggames.rts.game.Team.writeTeamState(Lcom/corrodinggames/rts/gameFramework/network/OutputNetStream;)V",
        ),
        require = 1,
    )
    fun writeProtectedRoster(team: Any, stream: Any, original: Operation<Unit>) {
        val network = GameEngine.getInstance()?.networkEngine
        if (!SessionMode.nativeHost || network?.gameStarted != true) {
            original.call(team, stream)
            return
        }
        val redact = ProtectedTeamRosterMixin.redactRoster
        redact.set(true)
        try {
            original.call(team, stream)
        } finally {
            redact.remove()
        }
    }

    @JvmStatic
    @AsmInject(method = "updateClientConnectionStatus(F)V", cancellable = true, require = 1, allow = 1)
    fun updateRoom(callback: CallbackInfo, engine: Any, delta: Float) {
        val game = GameEngine.getInstance() ?: return
        // Slick calls this in both the menu and a loaded game. A game-frame hook misses empty menus.
        ProtectedNativeRuntime.onNativeFrame(game, delta)
    }

    @JvmStatic
    @AsmInject(
        method = "getNextUnitId()J",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun speculativeIdentity(callback: CallbackInfo) {
        if (SessionMode.aoi) callback.setReturnValue(NativeBirthOrder.nextId() ?: localObjectId--)
    }

    @JvmStatic
    @AsmInject(
        method = "processGamePacket(Lcom/corrodinggames/rts/gameFramework/network/Packet;)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun filterWorldPacket(
        callback: CallbackInfo,
        engine: Any,
        packet: com.corrodinggames.rts.gameFramework.network.Packet,
    ) {
        val network = engine as NetworkEngine
        if (packet.type == NativeRoomOperations.PACKET_TYPE) {
            NativeRoomOperations.receive(network, packet)
            callback.cancel()
            return
        }
        if ((SessionMode.nativeGuest || SessionMode.nativeHost) &&
            packet.type in setOf(10, 20, 30, 31, 35)
        ) callback.cancel()
    }

    @JvmStatic
    @WrapOperation(
        method = "processGamePacket(Lcom/corrodinggames/rts/gameFramework/network/Packet;)V",
        at = At(InjectionPoint.INVOKE, target = "com/corrodinggames/rts/gameFramework/network/Connection.isCommandRateLimited()Z"),
        require = 1,
    )
    fun limitNativeCommand(peer: Connection, original: Operation<Boolean>): Boolean {
        val network = GameEngine.getInstance().networkEngine
        return if (NativeRoomInputModeration.enabled(network)) !NativeRoomInputModeration.admit(network, peer)
        else original.call(peer)
    }

    @JvmStatic
    @AsmInject(
        method = "processSystemPacket(Lcom/corrodinggames/rts/gameFramework/network/Packet;)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun gateProtectedSystemPackets(
        callback: CallbackInfo,
        engine: Any,
        packet: com.corrodinggames.rts.gameFramework.network.Packet,
    ) {
        val network = engine as NetworkEngine
        if (!network.isServer && packet.type == 120 && ProtectedNativeRuntime.protectsGuestStart(network)) {
            if (ProtectedNativeRuntime.consumeNativeStartMode(network, packet) < 0) callback.cancel()
        }
        if (SessionMode.nativeGuest && SessionMode.visibilityRestricted && network.gameStarted && packet.type == 115 &&
            !ProtectedNativeRuntime.isIncrementalRoster(packet, packet.connection?.version ?: 0)
        ) callback.cancel()
    }

    @JvmStatic
    @Redirect(
        method = "sendStartGame(Lcom/corrodinggames/rts/gameFramework/network/Connection;Z)Z",
        target = "com.corrodinggames.rts.game.map.Map.writeMapStream(Ljava/lang/String;Lcom/corrodinggames/rts/gameFramework/network/OutputNetStream;)V",
        require = 1,
        allow = 1,
    )
    fun writeRoomMap(path: String, output: com.corrodinggames.rts.gameFramework.network.OutputNetStream) {
        AoiRoomMaps.writeNativeReference(path, output)
    }

    @JvmStatic
    @AsmInject(
        method = "sendStartGame(Lcom/corrodinggames/rts/gameFramework/network/Connection;Z)Z",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun requireProtectedClientsBeforeStart(
        callback: CallbackInfo,
        engine: Any,
        connection: Connection?,
        requested: Boolean,
    ) {
        if (!ProtectedNativeRuntime.prepareNativeStart(
                engine as NetworkEngine,
                connection,
            )
        ) {
            callback.setReturnValue(false)
        }
    }

    @JvmStatic
    @AsmInject(
        method = "sendStartGame(Lcom/corrodinggames/rts/gameFramework/network/Connection;Z)Z",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun rollbackFailedProtectedStart(
        callback: CallbackInfo,
        engine: Any,
        connection: Connection?,
        requested: Boolean,
    ) {
        if (callback.getReturnValue<Boolean>() != true) {
            ProtectedNativeRuntime.onNativeStartFailed(engine as NetworkEngine)
        }
    }

    @JvmStatic
    @AsmInject(
        method = "onStartGameFailed()V",
        target = InjectionPoint.TAIL,
        require = 1,
        allow = 1,
    )
    fun rollbackFailedNetworkStart(engine: Any) {
        ProtectedNativeRuntime.onNativeStartFailed(engine as NetworkEngine)
    }

    @JvmStatic
    @AsmInject(
        method = "updateChecksums(F)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun noFullWorldChecksum(callback: CallbackInfo, engine: Any) {
        if (SessionMode.aoi || SessionMode.nativeHost) {
            (engine as NetworkEngine).lastUpdateTime =
                System.currentTimeMillis()
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "checkCanRunNextGameStep(FZ)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun projectedClientFrame(callback: CallbackInfo, engine: Any) {
        val network = engine as NetworkEngine
        if (SessionMode.nativeGuest) {
            network.waitingForServerStep = true
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "requestQuickResync()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun noFullWorldResync(callback: CallbackInfo) {
        if (SessionMode.aoi || SessionMode.nativeHost) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "performQuickResync()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun noFullWorldQuickResync(callback: CallbackInfo) {
        if (SessionMode.aoi || SessionMode.nativeHost) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "sendResyncSave(ZZZ)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun noFullWorldSave(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/ReplayEngine")
object ClientReplayEngineMixin {

    @JvmStatic
    @AsmInject(
        method = "autoSaveReplayIfNeeded(Ljava/lang/String;)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableAutoSaveReplayIfNeeded(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "recordChatMessage(ILjava/lang/String;Ljava/lang/String;I)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableRecordChatMessage(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "recordResyncData([BIIIFF)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableRecordResyncData(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "saveChecksumIfTracing()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableSaveChecksumIfTracing(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "recordCommand(Lcom/corrodinggames/rts/gameFramework/CommandControllerCommand;I)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableRecordCommand(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "saveChecksum()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableSaveChecksum(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "recordChecksum(Lcom/corrodinggames/rts/gameFramework/network/GameChecksum;)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableRecordChecksum1(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "recordChecksum(Lcom/corrodinggames/rts/gameFramework/network/GameChecksum;Z)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableRecordChecksum2(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "computeUnitsChecksum()J",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableComputeUnitsChecksum(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.setReturnValue(0L)
        }
    }

    @JvmStatic
    @AsmInject(
        method = "autoStartRecording(Z)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableAutoStartRecording(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "updateReplayPlayback()Z",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableUpdateReplayPlayback(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.setReturnValue(false)
        }
    }

    @JvmStatic
    @AsmInject(
        method = "processReplayFrame(F)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableProcessReplayFrame(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "isRecordingOrPlaying()Z",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableIsRecordingOrPlaying(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.setReturnValue(false)
        }
    }

    @JvmStatic
    @AsmInject(
        method = "isPlayingReplay()Z",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableIsPlayingReplay(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.setReturnValue(false)
        }
    }

    @JvmStatic
    @AsmInject(
        method = "isRecordingReplay()Z",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableIsRecordingReplay(callback: CallbackInfo) {
        if (SessionMode.aoi) {
            callback.setReturnValue(false)
        }
    }
}

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object ClientRWGameEngineMixin {
    @JvmStatic
    @AsmInject(
        method = "updateAllGame(F)V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun stopSimulation(callback: CallbackInfo, engine: Any) {
        if ((engine as GameEngine).map == null ||
            SessionMode.cancelNativeSimulation()
        ) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "loadMap(ZZLcom/corrodinggames/rts/gameFramework/GameEngineMapType;)V",
        target = InjectionPoint.RETURN,
        require = 1,
    )
    fun clearMapObjects() {
        if (SessionMode.nativeGuest) {
            ProtectedNativeRuntime.afterNativeMapLoad()
        }
    }

}

@AsmMixin("com/corrodinggames/rts/gameFramework/CommandControllerCommand")
object ClientCommandControllerCommandMixin {

    @JvmStatic
    @AsmInject(
        method = "queuePathfinding()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableQueuePathfinding(callback: CallbackInfo) {
        if (SessionMode.aoi && !SessionMode.localCommand) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(method = "applyQueuedActionBookkeeping()V", cancellable = true, require = 1, allow = 1)
    fun disableQueuedActionBookkeeping(callback: CallbackInfo) {
        if (SessionMode.aoi && !SessionMode.localCommand) {
            callback.cancel()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "issueCommand()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableIssueCommand(callback: CallbackInfo) {
        if (SessionMode.aoi && !SessionMode.localCommand) {
            callback.cancel()
        }
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/custom/CustomUnitMetadata")
object ClientCustomUnitMetadataMixin {

    @JvmStatic
    @AsmInject(
        method = "spawnStartingUnitsOnMap()V",
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun disableSpawnStartingUnitsOnMap(callback: CallbackInfo) {
        if (SessionMode.nativeGuest) {
            callback.cancel()
        }
    }
}
