/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.search.UnitGeoIndex
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.aoi.rwml.ServerBirthOrder
import io.github.rwpp.api.aoi.rwml.ServerCollisionCadence
import io.github.rwpp.api.aoi.rwml.ServerUnitSpatialOrder
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import com.corrodinggames.rts.game.units.Unit as GameUnit

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object ClientCollisionOrderMixin {
    @JvmStatic
    @AsmInject(
        method = "updateAllCollisions(F)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun sortCollisionUnits(callback: CallbackInfo, delta: Float) {
        val options = RwppRoomProtocol.movementOptions
        if (RoomCollisionBatch.enabled(options)) {
            val engine = GameEngine.getInstance() as? RWGameEngine ?: return
            if (ServerBirthOrder.recording) ServerUnitSpatialOrder.prepare(engine)
            else if (SessionMode.aoi) ClientUnitSpatialOrder.prepare(engine)
            RoomCollisionBatch.update(GameUnit.unitList, delta, engine.simulationTick)
            callback.cancel()
            return
        }
        if (!SessionMode.aoi && !ServerBirthOrder.recording) return
        val engine = GameEngine.getInstance() as? RWGameEngine ?: return
        if (ServerBirthOrder.recording) {
            ServerUnitSpatialOrder.prepare(engine)
            ServerCollisionCadence.begin()
        } else {
            ClientUnitSpatialOrder.prepare(engine)
            ClientCollisionCadence.begin()
        }
    }

    @JvmStatic
    @AsmInject(
        method = "updateAllCollisions(F)V",
        target = InjectionPoint.RETURN,
        require = 1,
        allow = 1,
    )
    fun normalizeCollisionCadence(callback: CallbackInfo, delta: Float) {
        if (ServerBirthOrder.recording) {
            val engine = GameEngine.getInstance() as? RWGameEngine
            if (engine == null) ServerCollisionCadence.clear() else ServerCollisionCadence.end(engine.gameTimeMillis)
            return
        }
        if (!SessionMode.aoi) {
            ClientCollisionCadence.clear()
            return
        }
        val engine = GameEngine.getInstance() as? RWGameEngine ?: run {
            ClientCollisionCadence.clear()
            return
        }
        ClientCollisionCadence.end(engine.gameTimeMillis)
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/search/UnitGeoIndex")
object ClientSpatialBucketOrderMixin {
    @JvmStatic
    @AsmInject(
        method = "updateUnitBucket(Lcom/corrodinggames/rts/game/units/Unit;)V",
        target = InjectionPoint.RETURN,
        require = 4,
        allow = 4,
    )
    fun sortChangedBucket(callback: CallbackInfo, receiver: Any, unit: Any) {
        if (ServerBirthOrder.recording) {
            ServerUnitSpatialOrder.bucketChanged(receiver as UnitGeoIndex, unit as GameUnit)
        } else if (SessionMode.aoi) {
            ClientUnitSpatialOrder.bucketChanged(receiver as UnitGeoIndex, unit as GameUnit)
        }
    }
}
