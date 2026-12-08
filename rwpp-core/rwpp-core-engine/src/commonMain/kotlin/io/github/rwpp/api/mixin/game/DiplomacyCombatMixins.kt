package io.github.rwpp.api.mixin.game

import com.corrodinggames.rts.game.units.Unit as GameUnit
import io.github.rwpp.api.game.rules.NativeDiplomacyRules
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

private const val UNIT = "Lcom/corrodinggames/rts/game/units/Unit;"

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object DiplomacyCombatUnitMixin {
    @AsmInject(method = "canAutoAttackUnit(${UNIT}Z)Z", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun acquire(info: CallbackInfo, receiver: Any, target: Any?, checkRange: Boolean) {
        if (NativeDiplomacyRules.blocksCombat(receiver as GameUnit, target as? GameUnit)) info.setReturnValue(false)
    }

    @AsmInject(method = "canAttackUnit(${UNIT}Z)Z", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun attack(info: CallbackInfo, receiver: Any, target: Any?, checkRange: Boolean) = acquire(info, receiver, target, checkRange)

    @AsmInject(method = "tryFireTurret(F${UNIT}I)Z", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun fire(info: CallbackInfo, receiver: Any, delta: Float, target: Any?, turret: Int) = acquire(info, receiver, target, false)
}

@AsmMixin("com/corrodinggames/rts/game/Projectile")
object DiplomacyProjectileMixin {
    @JvmStatic
    @AsmInject(method = "applyDamageToUnit($UNIT${UNIT}FLcom/corrodinggames/rts/game/Projectile;Z)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun damage(info: CallbackInfo, source: Any?, target: Any?, amount: Float, projectile: Any?, area: Boolean) {
        if (amount > 0 && NativeDiplomacyRules.blocksCombat(source as? GameUnit, target as? GameUnit)) info.cancel()
    }
}
