/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.aoi.api.runtime

import android.graphics.PointF
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwml.api.ExtensionContext
import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.net.PayloadKey
import java.io.InputStream

/**
 * SPI decoupling core engine runtime (`rwpp-core-engine`) from the AOI-Veil
 * protected-native runtime (`rwpp-core-aoi`).
 */
interface ProtectedSessionBridge {
    val nativeGuest: Boolean get() = false
    val nativeHost: Boolean get() = false
    val serverPayloadKey: PayloadKey<*>? get() = null

    fun install(context: ExtensionContext, owner: EventOwner) = Unit
    fun hasMods(network: NetworkEngine): Boolean = false
    fun peersNegotiated(network: NetworkEngine, restricted: Boolean): Boolean = true
    suspend fun preparePeerSync(network: NetworkEngine, restricted: Boolean) = Unit
    suspend fun prepareUnitCatalog(network: NetworkEngine) = Unit
    suspend fun prepareRoomMap(network: NetworkEngine, originalPath: String, openStream: () -> InputStream) = Unit
    fun resetRoomMaps() = Unit
    fun clearHostUnitCatalog() = Unit
    fun validateVisibilityMap(stream: InputStream) = Unit
    fun mayControl(engine: GameEngine, actorTeamId: Int, unitTeamId: Int): Boolean = actorTeamId == unitTeamId
    fun hasPendingUnitIds(command: CommandControllerCommand): Boolean = false
    fun commandUnits(command: CommandControllerCommand): List<OrderableUnit> = emptyList()
    fun commandFactoryRallyPoint(command: CommandControllerCommand): PointF? = null
    fun isOrderableUnitMoveActive(unit: OrderableUnit): Boolean = true
    fun orderableUnitMoveX(unit: OrderableUnit): Float = unit.x
    fun orderableUnitMoveY(unit: OrderableUnit): Float = unit.y
    fun setOrderableUnitMoveTarget(unit: OrderableUnit, x: Float, y: Float, clearance: Int, direct: Boolean) = Unit
    fun configureOrder(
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
    ) = Unit

    companion object {
        private val NoOp = object : ProtectedSessionBridge {}

        @Volatile
        var current: ProtectedSessionBridge = NoOp
    }
}
