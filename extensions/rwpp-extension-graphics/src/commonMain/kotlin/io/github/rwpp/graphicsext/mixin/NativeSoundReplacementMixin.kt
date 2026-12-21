/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import io.github.rwpp.graphicsext.audio.NativeGameSoundPack
import io.github.rwpp.graphicsext.audio.WorldSoundscapeEngine
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/gameFramework/sound/SoundEngine")
object NativeSoundReplacementMixin {
    @AsmInject(
        method = "loadSounds(Landroid/content/Context;)V",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun installEnhancedGameSounds() {
        NativeGameSoundPack.onNativeSoundsLoaded()
        WorldSoundscapeEngine.onNativeSoundsLoaded()
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/custom/CustomUnit")
object NativeCustomUnitSilentWeaponSoundMixin {
    @AsmInject(
        method = "createTurretProjectile(Lcom/corrodinggames/rts/game/units/Unit;FFILcom/corrodinggames/rts/game/units/custom/ProjectileTemplate;I)Lcom/corrodinggames/rts/game/Projectile;",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun fillMissingTurretSound(
        self: Any,
        targetUnit: Any?,
        targetX: Float,
        targetY: Float,
        turretIndex: Int,
        projectileTemplate: Any?,
        depth: Int,
    ) {
        WorldSoundscapeEngine.onCustomUnitTurretFired(self, turretIndex, projectileTemplate)
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/land/ExperimentalHoverTank")
object NativeExperimentalHoverTankSoundMixin {
    @AsmInject(
        method = "fireTurret(Lcom/corrodinggames/rts/game/units/Unit;I)V",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun playBeamPulseSound(self: Any, targetUnit: Any?, turretIndex: Int) {
        WorldSoundscapeEngine.onExperimentalHoverTankFired(self)
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/effects/EffectEngine")
object NativeWaterExplosionSoundMixin {
    @AsmInject(
        method = "spawnExplosion(FFF)Lcom/corrodinggames/rts/gameFramework/effects/EffectObject;",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun playWaterSplashIfOverWater(self: Any, x: Float, y: Float, z: Float) {
        WorldSoundscapeEngine.onWorldExplosion(x, y, z)
    }
}
