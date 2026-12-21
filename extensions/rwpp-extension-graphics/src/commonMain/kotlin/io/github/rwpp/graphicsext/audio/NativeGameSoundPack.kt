/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.audio

import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import com.corrodinggames.rts.gameFramework.sound.SoundFactory
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream
import io.github.rwpp.api.logging.logger
import io.github.rwpp.graphicsext.GraphicsExtensionSettings
import java.io.InputStream

/**
 * Replaces vanilla Rusted Warfare `R.raw.*` sound effects with modern OpenHV RTS audio assets
 * while keeping the original vanilla [SoundHandle] wrapped inside a live-switchable delegate so
 * toggling the setting switches every UI, combat, and custom-unit `.ini` sound immediately.
 */
internal object NativeGameSoundPack {
    private const val RESOURCE_PREFIX = "rwpp/sounds/openhv/"

    internal data class SoundSlot(
        val key: String,
        val fileName: String,
        val getter: () -> SoundHandle?,
        val setter: (SoundHandle) -> Unit,
    ) {
        val resourcePath: String get() = RESOURCE_PREFIX + fileName
    }

    internal val slots: List<SoundSlot> = listOf(
        SoundSlot("attack", "attack.wav", { SoundEngine.attack }, { SoundEngine.attack = it }),
        SoundSlot("attack2", "attack2.wav", { SoundEngine.attack2 }, { SoundEngine.attack2 = it }),
        SoundSlot("move", "move.wav", { SoundEngine.move }, { SoundEngine.move = it }),
        SoundSlot("click", "click.ogg", { SoundEngine.click }, { SoundEngine.click = it }),
        SoundSlot("click_add", "click_add.ogg", { SoundEngine.clickAdd }, { SoundEngine.clickAdd = it }),
        SoundSlot("click_remove", "click_remove.ogg", { SoundEngine.clickRemove }, { SoundEngine.clickRemove = it }),
        SoundSlot("warning", "warning.ogg", { SoundEngine.warning }, { SoundEngine.warning = it }),
        SoundSlot("message", "message.ogg", { SoundEngine.message }, { SoundEngine.message = it }),
        SoundSlot("interface_error", "interface_error.ogg", { SoundEngine.interfaceError }, { SoundEngine.interfaceError = it }),
        SoundSlot("missile_fire", "missile_fire.ogg", { SoundEngine.missileFire }, { SoundEngine.missileFire = it }),
        SoundSlot("missile_hit", "missile_hit.ogg", { SoundEngine.missileHit }, { SoundEngine.missileHit = it }),
        SoundSlot("unit_explode", "unit_explode.ogg", { SoundEngine.unitExplode }, { SoundEngine.unitExplode = it }),
        SoundSlot("buiding_explode", "buiding_explode.ogg", { SoundEngine.buildingExplode }, { SoundEngine.buildingExplode = it }),
        SoundSlot("tank_firing", "tank_firing.ogg", { SoundEngine.tankFiring }, { SoundEngine.tankFiring = it }),
        SoundSlot("cannon_firing", "cannon_firing.ogg", { SoundEngine.cannonFiring }, { SoundEngine.cannonFiring = it }),
        SoundSlot("gun_fire", "gun_fire.ogg", { SoundEngine.gunFire }, { SoundEngine.gunFire = it }),
        SoundSlot("lighting_burst", "lighting_burst.ogg", { SoundEngine.lightingBurst }, { SoundEngine.lightingBurst = it }),
        SoundSlot("plasma_fire", "plasma_fire.ogg", { SoundEngine.plasmaFire }, { SoundEngine.plasmaFire = it }),
        SoundSlot("plasma_fire2", "plasma_fire2.ogg", { SoundEngine.plasmaFire2 }, { SoundEngine.plasmaFire2 = it }),
        SoundSlot("firing3", "firing3.ogg", { SoundEngine.firing3 }, { SoundEngine.firing3 = it }),
        SoundSlot("firing4", "firing4.ogg", { SoundEngine.firing4 }, { SoundEngine.firing4 = it }),
        SoundSlot("large_gun_fire1", "large_gun_fire1.ogg", { SoundEngine.largeGunFire1 }, { SoundEngine.largeGunFire1 = it }),
        SoundSlot("large_gun_fire2", "large_gun_fire2.ogg", { SoundEngine.largeGunFire2 }, { SoundEngine.largeGunFire2 = it }),
        SoundSlot("bug_die", "bug_die.ogg", { SoundEngine.bugDie }, { SoundEngine.bugDie = it }),
        SoundSlot("bug_attack", "bug_attack.ogg", { SoundEngine.bugAttack }, { SoundEngine.bugAttack = it }),
        SoundSlot("nuke_explode", "nuke_explode.ogg", { SoundEngine.nukeExplode }, { SoundEngine.nukeExplode = it }),
        SoundSlot("nuke_launch", "nuke_launch.ogg", { SoundEngine.nukeLaunch }, { SoundEngine.nukeLaunch = it }),
        SoundSlot("laser_deflect", "laser_deflect.ogg", { SoundEngine.laserDeflect }, { SoundEngine.laserDeflect = it }),
        SoundSlot("laser_deflect2", "laser_deflect2.ogg", { SoundEngine.laserDeflect2 }, { SoundEngine.laserDeflect2 = it }),
    )

    @Volatile
    private var overridePreference: Boolean? = null

    fun isEnhancedEnabled(): Boolean =
        overridePreference ?: GraphicsExtensionSettings.audioPreferences().enhancedGameSounds

    fun setOverridePreference(enabled: Boolean?) {
        overridePreference = enabled
    }

    fun restoreVanilla() {
        for (slot in slots) {
            (slot.getter() as? SwitchableSoundHandle)?.let { slot.setter(it.vanilla) }
        }
    }

    internal fun openResource(path: String): InputStream? =
        NativeGameSoundPack::class.java.classLoader?.getResourceAsStream(path)
            ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(path)

    /**
     * Called right after `SoundEngine.loadSounds(Context)` finishes initializing vanilla handles
     * and starting the native sound factory thread.
     */
    fun onNativeSoundsLoaded() {
        val factory = SoundEngine.factory ?: return
        var loaded = 0
        for (slot in slots) {
            val vanilla = slot.getter() ?: continue
            if (vanilla is SwitchableSoundHandle) {
                loaded++
                continue
            }
            val replacement = loadReplacementHandle(factory, slot) ?: continue
            replacement.volume = vanilla.volume
            replacement.alwaysAudible = vanilla.alwaysAudible
            val switchable = SwitchableSoundHandle(
                key = slot.key,
                vanilla = vanilla,
                enhanced = replacement,
                factory = factory,
            )
            slot.setter(switchable)
            loaded++
        }
        val summary = "RWPP OpenHV RTS sound pack loaded: $loaded/${slots.size} native SFX slots (active=${isEnhancedEnabled()})"
        logger().info(summary)
        runCatching { com.corrodinggames.rts.gameFramework.GameEngine.log(summary) }
    }

    private fun loadReplacementHandle(factory: SoundFactory, slot: SoundSlot): SoundHandle? {
        val stream = openResource(slot.resourcePath) ?: run {
            logger().warn("Missing OpenHV SFX resource: ${slot.resourcePath}")
            return null
        }
        return try {
            val assetStream = AssetInputStream(stream, slot.resourcePath)
            factory.createSoundFromStream(slot.key, assetStream, false)
        } catch (failure: Throwable) {
            runCatching { stream.close() }
            logger().warn("Failed to decode OpenHV SFX resource ${slot.resourcePath}", failure)
            null
        }
    }

    internal class SwitchableSoundHandle(
        key: String,
        val vanilla: SoundHandle,
        val enhanced: SoundHandle,
        factory: SoundFactory?,
    ) : SoundHandle(key, factory) {
        init {
            volume = vanilla.volume
            alwaysAudible = vanilla.alwaysAudible
        }

        private fun active(): SoundHandle = if (isEnhancedEnabled()) enhanced else vanilla

        override fun play(leftVolume: Float, rightVolume: Float, priority: Int, loop: Int, rate: Float) {
            active().play(leftVolume, rightVolume, priority, loop, rate)
        }

        override fun PENDING_getInt(): Int = active().PENDING_getInt()
    }
}
