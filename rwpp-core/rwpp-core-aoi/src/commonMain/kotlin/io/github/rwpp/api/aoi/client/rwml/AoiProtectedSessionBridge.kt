/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api.aoi.client.rwml

import android.graphics.PointF
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwml.api.ExtensionContext
import io.github.rwpp.api.aoi.accessor.CommandScopeAccess
import io.github.rwpp.api.aoi.accessor.OrderableUnitPathAccess
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.aoi.rwml.NativeOrders
import io.github.rwpp.api.aoi.rwml.initializeNativeStages
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.net.PayloadKey
import java.io.InputStream

/** Registers the AOI-Veil protected-native runtime with the core engine SPI. */
object AoiProtectedSessionBridge : ProtectedSessionBridge {
    fun register() {
        ProtectedSessionBridge.current = this
    }

    override val nativeGuest: Boolean get() = SessionMode.nativeGuest
    override val nativeHost: Boolean get() = SessionMode.nativeHost
    override val serverPayloadKey: PayloadKey<*> get() = ProtectedNativeRuntime.serverPayloadKey

    override fun install(context: ExtensionContext, owner: EventOwner) {
        initializeNativeStages(context::extractNativeLibrary)
        installBuiltInAoi(context, owner)
    }

    override fun smoothWorldCorrection(unit: com.corrodinggames.rts.game.units.Unit, oldX: Float, oldY: Float) =
        RenderCorrections.correct(unit, oldX, oldY)

    override fun hasMods(network: NetworkEngine): Boolean = AoiUnitCatalog.hasMods(network)

    override val admissionKeys: List<PayloadKey<*>> get() = listOf(
        ProtectedNativeRuntime.serverPayloadKey, ProtectedNativeRuntime.clientPayloadKey,
        ProtectedNativeRuntime.operationKey, AoiRoomMaps.terrainKey, AoiRoomMaps.acknowledgementKey,
        AoiUnitCatalog.offer, AoiUnitCatalog.ack,
    )

    override suspend fun prepareUnitCatalog(network: NetworkEngine) = AoiUnitCatalog.prepare(network)

    override suspend fun prepareRoomMap(network: NetworkEngine, originalPath: String, openStream: () -> InputStream) =
        AoiRoomMaps.prepare(network, originalPath, openStream)

    override fun resetRoomMaps() = AoiRoomMaps.reset()

    override fun clearHostUnitCatalog() = AoiUnitCatalog.clearHost()

    override fun validateVisibilityMap(stream: InputStream) = AoiRoomMaps.validateVisibilityMap(stream)

    override fun mayControl(engine: GameEngine, actorTeamId: Int, unitTeamId: Int): Boolean =
        (engine as? RWGameEngine)?.let { NativeTeamControl.mayControl(it, actorTeamId, unitTeamId) } ?: (actorTeamId == unitTeamId)

    override fun hasPendingUnitIds(command: CommandControllerCommand): Boolean =
        (command as CommandScopeAccess).veilUnitIdsPending()?.isNotEmpty() == true

    override fun commandUnits(command: CommandControllerCommand): List<OrderableUnit> =
        (command as CommandScopeAccess).veilUnits()?.filterIsInstance<OrderableUnit>().orEmpty()

    override fun commandFactoryRallyPoint(command: CommandControllerCommand): PointF? =
        (command as CommandScopeAccess).veilFactoryRallyPoint()

    override fun isOrderableUnitMoveActive(unit: OrderableUnit): Boolean =
        (unit as OrderableUnitPathAccess).mapMoveActive()

    override fun orderableUnitMoveX(unit: OrderableUnit): Float =
        (unit as OrderableUnitPathAccess).mapMoveX()

    override fun orderableUnitMoveY(unit: OrderableUnit): Float =
        (unit as OrderableUnitPathAccess).mapMoveY()

    override fun setOrderableUnitMoveTarget(unit: OrderableUnit, x: Float, y: Float, clearance: Int, direct: Boolean) {
        val path = unit as OrderableUnitPathAccess
        path.setMapMoveX(x)
        path.setMapMoveY(y)
        path.setMapMoveClearance(clearance)
        path.setMapMoveDirect(direct)
    }

    override fun configureOrder(
        command: CommandControllerCommand,
        kind: CommandKind,
        x: Float,
        y: Float,
        target: Unit?,
        actionId: String?,
        units: List<OrderableUnit>,
        queued: Boolean,
        cancel: Boolean,
        attackMode: Int?,
        finishNonBuild: Boolean,
        cancelDuplicate: Boolean,
    ) = NativeOrders.configure(
        command, kind, x, y, target, actionId, units,
        queued, cancel, attackMode, finishNonBuild, cancelDuplicate,
    )
}
