package io.github.rwpp.graphicsext.audio

import com.corrodinggames.rts.game.units.MovementType
import com.corrodinggames.rts.game.units.custom.SoundSet
import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import com.corrodinggames.rts.gameFramework.sound.SoundFactory
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream
import io.github.rwpp.graphicsext.mixin.NativeCustomUnitSilentWeaponSoundMixin
import io.github.rwpp.graphicsext.mixin.NativeExperimentalHoverTankSoundMixin
import io.github.rwpp.graphicsext.mixin.NativeSoundReplacementMixin
import io.github.rwpp.graphicsext.mixin.NativeWaterExplosionSoundMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NativeGameSoundPackTest {
    @Test
    fun all29OpenHvSfxResourcesExistWithValidOggOrWavHeaders() {
        assertEquals(29, NativeGameSoundPack.slots.size)
        for (slot in NativeGameSoundPack.slots) {
            val stream = NativeGameSoundPack.openResource(slot.resourcePath)
            assertNotNull(stream, "Missing resource for ${slot.key}: ${slot.resourcePath}")
            val bytes = stream.use { it.readBytes() }
            assertTrue(bytes.size > 64, "Resource too small for ${slot.key}: ${bytes.size} bytes")
            val magic = String(bytes, 0, 4, Charsets.US_ASCII)
            val expected = if (slot.fileName.endsWith(".wav")) "RIFF" else "OggS"
            assertEquals(expected, magic, "Unexpected audio header for ${slot.resourcePath}")
        }
    }

    @Test
    fun switchableSoundHandleDelegatesLiveToggleAndPreservesVolume() {
        val vanillaPlays = mutableListOf<Float>()
        val enhancedPlays = mutableListOf<Float>()
        val stubFactory = object : SoundFactory() {
            override fun createSound(id: Int): SoundHandle = error("unused")
            override fun createSoundFromStream(name: String, stream: AssetInputStream, register: Boolean): SoundHandle = error("unused")
            override fun setContext(context: android.content.Context?) = Unit
        }
        val vanilla = object : SoundHandle("attack", null) {
            override fun play(l: Float, r: Float, p: Int, loop: Int, rate: Float) { vanillaPlays += l }
            override fun PENDING_getInt(): Int = 11
        }.apply {
            volume = 0.2f
            alwaysAudible = true
        }
        val enhanced = object : SoundHandle("attack", null) {
            override fun play(l: Float, r: Float, p: Int, loop: Int, rate: Float) { enhancedPlays += l }
            override fun PENDING_getInt(): Int = 22
        }

        val handle = NativeGameSoundPack.SwitchableSoundHandle("attack", vanilla, enhanced, stubFactory)
        assertEquals(0.2f, handle.volume)
        assertTrue(handle.alwaysAudible)

        try {
            NativeGameSoundPack.setOverridePreference(true)
            handle.play(0.75f, 0.75f, 1, 0, 1.0f)
            assertEquals(listOf(0.75f), enhancedPlays)
            assertEquals(emptyList(), vanillaPlays)
            assertEquals(22, handle.PENDING_getInt())

            NativeGameSoundPack.setOverridePreference(false)
            handle.play(0.50f, 0.50f, 1, 0, 1.0f)
            assertEquals(listOf(0.50f), vanillaPlays)
            assertEquals(11, handle.PENDING_getInt())
        } finally {
            NativeGameSoundPack.setOverridePreference(null)
        }
    }

    @Test
    fun soundReplacementMixinWeavesIntoSoundEngineLoadSoundsWithoutTargetDescriptors() {
        for (method in NativeSoundReplacementMixin::class.java.declaredMethods) {
            val descriptor = org.objectweb.asm.Type.getMethodDescriptor(method)
            assertTrue(
                "com/corrodinggames/rts/" !in descriptor,
                "NativeSoundReplacementMixin.${method.name} must not expose target classes in descriptor: $descriptor",
            )
        }

        val targetName = "com/corrodinggames/rts/gameFramework/sound/SoundEngine"
        val loader = SoundEngine::class.java.classLoader
        val classBytes = checkNotNull(
            loader.getResourceAsStream("$targetName.class")?.use { it.readBytes() }
        )
        AsmRegistry.clear()
        try {
            AsmRegistry.register(NativeSoundReplacementMixin::class.java)
            val transformed = AsmProcessor().transform(targetName, classBytes, loader)
            val node = ClassNode()
            ClassReader(transformed).accept(node, 0)
            val loadSounds = node.methods.single {
                it.name == "loadSounds" && it.desc == "(Landroid/content/Context;)V"
            }
            val invokesHook = loadSounds.instructions.toArray().any { insn ->
                insn is MethodInsnNode &&
                    insn.owner == "io/github/rwpp/graphicsext/mixin/NativeSoundReplacementMixin" &&
                    insn.name == "installEnhancedGameSounds"
            }
            assertTrue(invokesHook, "Expected loadSounds to invoke NativeSoundReplacementMixin.installEnhancedGameSounds")
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun all23WorldSoundscapeOggResourcesExistWithValidHeaders() {
        assertEquals(23, WorldSoundscapeEngine.Clip.entries.size)
        for (clip in WorldSoundscapeEngine.Clip.entries) {
            val stream = WorldSoundscapeEngine.openResource(clip.resourcePath)
            assertNotNull(stream, "Missing soundscape resource: ${clip.resourcePath}")
            val bytes = stream.use { it.readBytes() }
            assertTrue(bytes.size > 512, "Soundscape resource too small: ${clip.resourcePath} (${bytes.size} B)")
            assertTrue(bytes.size < 128_000, "Soundscape resource unexpectedly large for SoundPool: ${clip.resourcePath} (${bytes.size} B)")
            val magic = String(bytes, 0, 4, Charsets.US_ASCII)
            assertEquals("OggS", magic, "Expected Ogg Vorbis header for ${clip.resourcePath}")
        }
    }

    @Test
    fun worldSoundscapeClassifiersCoverMissingVanillaUnitsBuildingsAndLocomotion() {
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.PLASMA_CANNON,
            WorldSoundscapeEngine.classifySilentWeapon("plasmaTank", "1", false, false, false, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.PLASMA_CANNON,
            WorldSoundscapeEngine.classifySilentWeapon("mechLaser", "2", false, false, false, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.PLASMA_BURST,
            WorldSoundscapeEngine.classifySilentWeapon("modularSpider_smallgunturret", "1", false, false, false, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.PLASMA_BURST,
            WorldSoundscapeEngine.classifySilentWeapon("mechGun", "1", false, false, false, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.FLAMETHROWER,
            WorldSoundscapeEngine.classifySilentWeapon("mechFlame", "1", false, true, false, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.AA_BEAM,
            WorldSoundscapeEngine.classifySilentWeapon("aaBeamGunship", "1", true, false, false, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.LASER_DEFENSE,
            WorldSoundscapeEngine.classifySilentWeapon("modularSpider_laserdefense", "1", true, false, false, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.BOMB_DROP,
            WorldSoundscapeEngine.classifySilentWeapon("bomber", "1", false, false, false, false, true, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.TORPEDO,
            WorldSoundscapeEngine.classifySilentWeapon("heavySub", "torpedo", false, false, true, false, false, true),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.BLINK,
            WorldSoundscapeEngine.classifySilentWeapon("modularSpider", "blink", false, false, false, true, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.SilentWeaponCategory.NONE,
            WorldSoundscapeEngine.classifySilentWeapon("tank", "1", false, false, false, false, false, true),
        )

        assertEquals(
            WorldSoundscapeEngine.BuildingAmbience.EXTRACTOR,
            WorldSoundscapeEngine.classifyBuildingAmbience("extractor", true, false, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.BuildingAmbience.POWER_HUM,
            WorldSoundscapeEngine.classifyBuildingAmbience("fabricator", false, false, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.BuildingAmbience.FACTORY_STEAM,
            WorldSoundscapeEngine.classifyBuildingAmbience("landFactory", false, false, false, true, false),
        )
        assertEquals(
            WorldSoundscapeEngine.BuildingAmbience.RADAR_ECM,
            WorldSoundscapeEngine.classifyBuildingAmbience("commandCenter", false, true, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.BuildingAmbience.NONE,
            WorldSoundscapeEngine.classifyBuildingAmbience("turret", false, false, false, false, false),
        )

        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.TANK_TREAD,
            WorldSoundscapeEngine.classifyLocomotion("heavyTank", MovementType.LAND, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.MECH_STEP,
            WorldSoundscapeEngine.classifyLocomotion("mechEngineer", MovementType.LAND, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.HEAVY_MECH,
            WorldSoundscapeEngine.classifyLocomotion("modularSpider", MovementType.LAND, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.HOVER_GLIDE,
            WorldSoundscapeEngine.classifyLocomotion("hoverTank", MovementType.HOVER, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.JET_FLIGHT,
            WorldSoundscapeEngine.classifyLocomotion("bomber", MovementType.AIR, false, true, false),
        )
        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.ROTOR_HOVER,
            WorldSoundscapeEngine.classifyLocomotion("dropship", MovementType.AIR, false, true, false),
        )
        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.NAVAL_WAKE,
            WorldSoundscapeEngine.classifyLocomotion("battleShip", MovementType.WATER, false, false, false),
        )
        assertEquals(
            WorldSoundscapeEngine.LocomotionCategory.NONE,
            WorldSoundscapeEngine.classifyLocomotion("landFactory", MovementType.NONE, true, false, false),
        )

        assertEquals(1.0f, WorldSoundscapeEngine.computeZoomDetailAttenuation(1.0f))
        assertEquals(0.22f, WorldSoundscapeEngine.computeZoomDetailAttenuation(0.20f))
        val (leftAtRightEdge, rightAtRightEdge) = WorldSoundscapeEngine.computeStereoBalance(400f, 400f)
        assertTrue(rightAtRightEdge > leftAtRightEdge)

        // Empty non-null SoundSet (returned by SoundSet.parse when shoot_sound is absent/commented)
        // must be treated as unconfigured so plasmaTank / blink / mechFlame receive fallback SFX.
        assertTrue(!WorldSoundscapeEngine.hasConfiguredSounds(null))
        assertTrue(!WorldSoundscapeEngine.hasConfiguredSounds(SoundSet()))
        assertEquals(0f, WorldSoundscapeEngine.maxConfiguredSoundVolume(null))
        assertEquals(0f, WorldSoundscapeEngine.maxConfiguredSoundVolume(SoundSet()))
    }

    @Test
    fun mdtStyleSpatialAttenuationPanEnvelopeAndOpenAlFieldWorkCleanly() {
        val radius = 500f
        // Full volume near camera center, smooth non-zero presence at screen edge & off-screen,
        // monotonically decaying to 0f at >= 2.45x viewRadius (no abrupt viewport-edge cutoff).
        assertEquals(1.0f, WorldSoundscapeEngine.computeCameraDistanceAttenuation(0f, radius))
        assertEquals(1.0f, WorldSoundscapeEngine.computeCameraDistanceAttenuation(radius * 0.30f, radius))
        val atEdge = WorldSoundscapeEngine.computeCameraDistanceAttenuation(radius * 1.0f, radius)
        val offScreenNear = WorldSoundscapeEngine.computeCameraDistanceAttenuation(radius * 1.5f, radius)
        val offScreenFar = WorldSoundscapeEngine.computeCameraDistanceAttenuation(radius * 2.0f, radius)
        val beyondRange = WorldSoundscapeEngine.computeCameraDistanceAttenuation(radius * 2.5f, radius)
        assertTrue(atEdge in 0.45f..0.70f, "Expected smooth ~0.56 attenuation at screen edge, got $atEdge")
        assertTrue(offScreenNear in 0.15f..0.40f && offScreenNear < atEdge, "Expected smooth off-screen decay, got $offScreenNear")
        assertTrue(offScreenFar in 0.03f..0.15f && offScreenFar < offScreenNear, "Expected smooth far decay, got $offScreenFar")
        assertEquals(0.0f, beyondRange)

        // Stereo pan matches OpenAL left (-X) / right (+X) and stays smoothly clamped.
        assertEquals(0.0f, WorldSoundscapeEngine.computeStereoPan(0f, radius))
        val leftPan = WorldSoundscapeEngine.computeStereoPan(-radius, radius)
        val rightPan = WorldSoundscapeEngine.computeStereoPan(radius, radius)
        assertTrue(leftPan < -0.5f && leftPan >= -0.78f, "Unexpected left pan: $leftPan")
        assertTrue(rightPan > 0.5f && rightPan <= 0.78f, "Unexpected right pan: $rightPan")
        assertEquals(0.78f, WorldSoundscapeEngine.computeStereoPan(radius * 5f, radius))

        // Fast smooth fade-out: when a moving tank stops, envelope reaches silence within ~0.20s (6x 33ms ticks).
        var gain = 0f
        repeat(6) {
            gain = WorldSoundscapeEngine.stepEnvelopeGain(gain, 0.42f, 0.033f, attackSeconds = 0.08f, releaseSeconds = 0.12f)
        }
        assertTrue(gain >= 0.35f, "Expected loop attack to swell smoothly within 200ms, got $gain")

        repeat(6) {
            gain = WorldSoundscapeEngine.stepEnvelopeGain(gain, 0f, 0.033f, attackSeconds = 0.08f, releaseSeconds = 0.12f)
        }
        assertEquals(0.0f, gain, "Expected stopped unit loop to fade completely to silence within 200ms")

        // Verify reflection handle into Desktop OpenALSoundEffect.sound resolves cleanly.
        assertNotNull(NativeLoopingAudioBackend.openAlSoundField, "Expected OpenALSoundEffect.sound field to resolve")
        assertTrue(NativeLoopingAudioBackend.maxConcurrentLoops in 4..8)
    }

    @Test
    fun soundscapeMixinsWeaveCleanlyWithoutTargetDescriptors() {
        data class MixinCheck(
            val mixinClass: Class<*>,
            val targetInternalName: String,
            val methodName: String,
            val methodDesc: String,
            val hookName: String,
        )

        val checks = listOf(
            MixinCheck(
                mixinClass = NativeCustomUnitSilentWeaponSoundMixin::class.java,
                targetInternalName = "com/corrodinggames/rts/game/units/custom/CustomUnit",
                methodName = "createTurretProjectile",
                methodDesc = "(Lcom/corrodinggames/rts/game/units/Unit;FFILcom/corrodinggames/rts/game/units/custom/ProjectileTemplate;I)Lcom/corrodinggames/rts/game/Projectile;",
                hookName = "fillMissingTurretSound",
            ),
            MixinCheck(
                mixinClass = NativeExperimentalHoverTankSoundMixin::class.java,
                targetInternalName = "com/corrodinggames/rts/game/units/land/ExperimentalHoverTank",
                methodName = "fireTurret",
                methodDesc = "(Lcom/corrodinggames/rts/game/units/Unit;I)V",
                hookName = "playBeamPulseSound",
            ),
            MixinCheck(
                mixinClass = NativeWaterExplosionSoundMixin::class.java,
                targetInternalName = "com/corrodinggames/rts/gameFramework/effects/EffectEngine",
                methodName = "spawnExplosion",
                methodDesc = "(FFF)Lcom/corrodinggames/rts/gameFramework/effects/EffectObject;",
                hookName = "playWaterSplashIfOverWater",
            ),
        )

        val loader = SoundEngine::class.java.classLoader
        for (check in checks) {
            for (method in check.mixinClass.declaredMethods) {
                val descriptor = org.objectweb.asm.Type.getMethodDescriptor(method)
                assertTrue(
                    "com/corrodinggames/rts/" !in descriptor,
                    "${check.mixinClass.simpleName}.${method.name} must not expose target classes in descriptor: $descriptor",
                )
            }
            val classBytes = checkNotNull(
                loader.getResourceAsStream("${check.targetInternalName}.class")?.use { it.readBytes() }
            ) {
                "Could not load target class ${check.targetInternalName}"
            }
            AsmRegistry.clear()
            try {
                AsmRegistry.register(check.mixinClass)
                val transformed = AsmProcessor().transform(check.targetInternalName, classBytes, loader)
                val node = ClassNode()
                ClassReader(transformed).accept(node, 0)
                val targetMethod = node.methods.single {
                    it.name == check.methodName && it.desc == check.methodDesc
                }
                val expectedOwner = check.mixinClass.name.replace('.', '/')
                val invokesHook = targetMethod.instructions.toArray().any { insn ->
                    insn is MethodInsnNode &&
                        insn.owner == expectedOwner &&
                        insn.name == check.hookName
                }
                assertTrue(
                    invokesHook,
                    "Expected ${check.targetInternalName}.${check.methodName} to invoke $expectedOwner.${check.hookName}",
                )
            } finally {
                AsmRegistry.clear()
            }
        }
    }
}
