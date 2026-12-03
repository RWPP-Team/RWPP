@file:Suppress("ktlint:standard:filename", "UNUSED_PARAMETER")

package io.github.rwpp.api.aoi.accessor

import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.gameFramework.effects.Priority
import com.corrodinggames.rts.gameFramework.utility.GameObjectList
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmMixin

/** Effect spawning is suppressed for replayed frames through these flags. */
interface EffectEngineAccess {
    fun veilSetPriorityOverride(value: Priority?)
    fun veilSetForceOnscreenCheck(value: Boolean)
    fun veilSetIgnoreOnscreenCheckOnce(value: Boolean)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/effects/EffectEngine")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/EffectEngineAccess"])
object EffectEngineAccessor : EffectEngineAccess {
    @Accessor("priorityOverride")
    override fun veilSetPriorityOverride(value: Priority?) {
        generated()
    }

    @Accessor("forceOnscreenCheck")
    override fun veilSetForceOnscreenCheck(value: Boolean) {
        generated()
    }

    @Accessor("ignoreOnscreenCheckOnce")
    override fun veilSetIgnoreOnscreenCheckOnce(value: Boolean) {
        generated()
    }
}

/** Camera anchors released before a projected session clears the native world. */
interface CameraAccess {
    fun veilCameraFollowUnit(): Unit?
    fun veilSetCameraFollowUnit(value: Unit?)
    fun veilCameraFollowUnitNext(): Unit?
    fun veilSetCameraFollowUnitNext(value: Unit?)
    fun veilAllOnScreenObjects(): GameObjectList?
}

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/CameraAccess"])
object CameraAccessor : CameraAccess {
    @Accessor("cameraFollowUnit")
    override fun veilCameraFollowUnit(): Unit? = generated()

    @Accessor("cameraFollowUnit")
    override fun veilSetCameraFollowUnit(value: Unit?) {
        generated()
    }

    @Accessor("cameraFollowUnitNext")
    override fun veilCameraFollowUnitNext(): Unit? = generated()

    @Accessor("cameraFollowUnitNext")
    override fun veilSetCameraFollowUnitNext(value: Unit?) {
        generated()
    }

    @Accessor("allOnScreenObjects")
    override fun veilAllOnScreenObjects(): GameObjectList? = generated()
}
