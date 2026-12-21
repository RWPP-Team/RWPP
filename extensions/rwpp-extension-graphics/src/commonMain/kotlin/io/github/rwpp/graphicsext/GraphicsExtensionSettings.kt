/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext

import io.github.rwpp.api.extension.SoundPackBridge
import io.github.rwpp.api.extension.SoundPackPreferences
import java.io.File
import java.util.Properties

/** Persistent configuration owned exclusively by `io.github.rwpp.graphics`. */
internal data class GraphicsSettingsSnapshot(
    val enhancedGameSounds: Boolean = true,
    val enhancedWorldAmbience: Boolean = true,
    val worldAmbienceVolume: Float = 0.75f,
    val enhancedWorldRendering: Boolean = false,
    val hdRedrawnTextures: Boolean = true,
    val hdTerrainTilesets: Boolean = true,
    val worldScreenSpaceReflections: Boolean = true,
    val worldScreenSpaceRayTracing: Boolean = true,
    val worldRayTraceSteps: Int = 6,
    val worldLightingStrength: Float = 1f,
    val worldWaterWaveStrength: Float = 1f,
    val worldSurfaceHighlights: Boolean = true,
    val worldDynamicBloom: Boolean = true,
    val worldWetGroundStrength: Float = 1f,
    val worldDynamicLights: Boolean = true,
    val worldCombatParticles: Boolean = true,
    val worldAtmospherePreset: String = "Natural",
    val worldWeatherMode: String = "Clear",
    val communityDlss5Directory: String = "",
)

internal object GraphicsExtensionSettings {
    @Volatile var enhancedGameSounds: Boolean = true
    @Volatile var enhancedWorldAmbience: Boolean = true
    @Volatile var worldAmbienceVolume: Float = 0.75f
    @Volatile private var audioMigrated = false
    @Volatile var enhancedWorldRendering: Boolean = false
    @Volatile var hdRedrawnTextures: Boolean = true
    @Volatile var hdTerrainTilesets: Boolean = true
    @Volatile var worldScreenSpaceReflections: Boolean = true
    @Volatile var worldScreenSpaceRayTracing: Boolean = true
    @Volatile var worldRayTraceSteps: Int = 6
    @Volatile var worldLightingStrength: Float = 1f
    @Volatile var worldWaterWaveStrength: Float = 1f
    @Volatile var worldSurfaceHighlights: Boolean = true
    @Volatile var worldDynamicBloom: Boolean = true
    @Volatile var worldWetGroundStrength: Float = 1f
    @Volatile var worldDynamicLights: Boolean = true
    @Volatile var worldCombatParticles: Boolean = true
    @Volatile var worldAtmospherePreset: String = "Natural"
    @Volatile var worldWeatherMode: String = "Clear"
    @Volatile var communityDlss5Directory: String = ""

    private val ioLock = Any()
    @Volatile private var backingFile: File? = null

    fun snapshot(): GraphicsSettingsSnapshot {
        audioPreferences()
        return GraphicsSettingsSnapshot(
            enhancedGameSounds = enhancedGameSounds,
            enhancedWorldAmbience = enhancedWorldAmbience,
            worldAmbienceVolume = worldAmbienceVolume,
            enhancedWorldRendering = enhancedWorldRendering,
            hdRedrawnTextures = hdRedrawnTextures,
            hdTerrainTilesets = hdTerrainTilesets,
            worldScreenSpaceReflections = worldScreenSpaceReflections,
            worldScreenSpaceRayTracing = worldScreenSpaceRayTracing,
            worldRayTraceSteps = worldRayTraceSteps,
            worldLightingStrength = worldLightingStrength,
            worldWaterWaveStrength = worldWaterWaveStrength,
            worldSurfaceHighlights = worldSurfaceHighlights,
            worldDynamicBloom = worldDynamicBloom,
            worldWetGroundStrength = worldWetGroundStrength,
            worldDynamicLights = worldDynamicLights,
            worldCombatParticles = worldCombatParticles,
            worldAtmospherePreset = worldAtmospherePreset,
            worldWeatherMode = worldWeatherMode,
            communityDlss5Directory = communityDlss5Directory,
        )
    }

    fun audioPreferences(): SoundPackPreferences {
        if (!audioMigrated) synchronized(ioLock) {
            if (!audioMigrated) SoundPackBridge.legacyPreferences?.invoke()?.let { legacy ->
                enhancedGameSounds = legacy.enhancedGameSounds
                enhancedWorldAmbience = legacy.enhancedWorldAmbience
                worldAmbienceVolume = legacy.worldAmbienceVolume.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 0.75f
                audioMigrated = true
                backingFile?.let(::saveLocked)
            }
        }
        return SoundPackPreferences(enhancedGameSounds, enhancedWorldAmbience, worldAmbienceVolume)
    }

    fun apply(s: GraphicsSettingsSnapshot) {
        enhancedGameSounds = s.enhancedGameSounds
        enhancedWorldAmbience = s.enhancedWorldAmbience
        worldAmbienceVolume = s.worldAmbienceVolume.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 0.75f
        val terrainChanged = (hdRedrawnTextures != s.hdRedrawnTextures) || (hdTerrainTilesets != s.hdTerrainTilesets)
        enhancedWorldRendering = s.enhancedWorldRendering
        hdRedrawnTextures = s.hdRedrawnTextures
        hdTerrainTilesets = s.hdTerrainTilesets
        if (terrainChanged) {
            io.github.rwpp.graphicsext.textures.WorldHdTextures.requestMapTerrainRefresh()
        }
        worldScreenSpaceReflections = s.worldScreenSpaceReflections
        worldScreenSpaceRayTracing = s.worldScreenSpaceRayTracing
        worldRayTraceSteps = s.worldRayTraceSteps.coerceIn(2, 8)
        worldLightingStrength = s.worldLightingStrength.coerceIn(0f, 3f)
        worldWaterWaveStrength = s.worldWaterWaveStrength.coerceIn(0f, 1.5f)
        worldSurfaceHighlights = s.worldSurfaceHighlights
        worldDynamicBloom = s.worldDynamicBloom
        worldWetGroundStrength = s.worldWetGroundStrength.coerceIn(0f, 2f)
        worldDynamicLights = s.worldDynamicLights
        worldCombatParticles = s.worldCombatParticles
        worldAtmospherePreset = s.worldAtmospherePreset
        worldWeatherMode = s.worldWeatherMode
        communityDlss5Directory = s.communityDlss5Directory
    }

    fun initialize(dataDirectory: File, legacySettingsToml: File? = null) {
        synchronized(ioLock) {
            dataDirectory.mkdirs()
            val file = File(dataDirectory, "graphics-settings.properties")
            backingFile = file
            audioMigrated = false
            if (file.isFile) {
                loadFromProperties(file)
            } else if (legacySettingsToml != null && legacySettingsToml.isFile) {
                importLegacyToml(legacySettingsToml)
                saveLocked(file)
            }
        }
    }

    fun save() {
        synchronized(ioLock) {
            val file = backingFile ?: return
            saveLocked(file)
        }
    }

    private fun loadFromProperties(file: File) {
        val props = Properties()
        runCatching {
            file.reader(Charsets.UTF_8).use(props::load)
        }.onFailure { return }
        audioMigrated = props.getProperty("audioMigrated").toBoolean()
        props.getProperty("enhancedGameSounds")?.toBooleanStrictOrNull()?.let { enhancedGameSounds = it }
        props.getProperty("enhancedWorldAmbience")?.toBooleanStrictOrNull()?.let { enhancedWorldAmbience = it }
        props.getProperty("worldAmbienceVolume")?.toFloatOrNull()?.takeIf { it.isFinite() }?.let { worldAmbienceVolume = it.coerceIn(0f, 1.5f) }
        props.getProperty("enhancedWorldRendering")?.toBooleanStrictOrNull()?.let { enhancedWorldRendering = it }
        props.getProperty("hdRedrawnTextures")?.toBooleanStrictOrNull()?.let { hdRedrawnTextures = it }
        props.getProperty("hdTerrainTilesets")?.toBooleanStrictOrNull()?.let { hdTerrainTilesets = it }
        props.getProperty("worldScreenSpaceReflections")?.toBooleanStrictOrNull()?.let { worldScreenSpaceReflections = it }
        props.getProperty("worldScreenSpaceRayTracing")?.toBooleanStrictOrNull()?.let { worldScreenSpaceRayTracing = it }
        props.getProperty("worldRayTraceSteps")?.toIntOrNull()?.let { worldRayTraceSteps = it.coerceIn(2, 8) }
        props.getProperty("worldLightingStrength")?.toFloatOrNull()?.let { worldLightingStrength = it.coerceIn(0f, 3f) }
        props.getProperty("worldWaterWaveStrength")?.toFloatOrNull()?.let { worldWaterWaveStrength = it.coerceIn(0f, 1.5f) }
        props.getProperty("worldSurfaceHighlights")?.toBooleanStrictOrNull()?.let { worldSurfaceHighlights = it }
        props.getProperty("worldDynamicBloom")?.toBooleanStrictOrNull()?.let { worldDynamicBloom = it }
        props.getProperty("worldWetGroundStrength")?.toFloatOrNull()?.let { worldWetGroundStrength = it.coerceIn(0f, 2f) }
        props.getProperty("worldDynamicLights")?.toBooleanStrictOrNull()?.let { worldDynamicLights = it }
        props.getProperty("worldCombatParticles")?.toBooleanStrictOrNull()?.let { worldCombatParticles = it }
        props.getProperty("worldAtmospherePreset")?.takeIf { it in ATMOSPHERE_VALUES }?.let { worldAtmospherePreset = it }
        props.getProperty("worldWeatherMode")?.takeIf { it in WEATHER_VALUES }?.let { worldWeatherMode = it }
        props.getProperty("communityDlss5Directory")?.let { communityDlss5Directory = it }
    }

    /** One-time best-effort migration of legacy graphics keys from RWPP `Settings.toml`. */
    internal fun importLegacyToml(tomlFile: File) {
        val text = runCatching { tomlFile.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val kv = HashMap<String, String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("[")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim().removeSurrounding("\"")
            kv[key] = value
        }
        kv["enhancedWorldRendering"]?.toBooleanStrictOrNull()?.let { enhancedWorldRendering = it }
        kv["worldScreenSpaceReflections"]?.toBooleanStrictOrNull()?.let { worldScreenSpaceReflections = it }
        kv["worldScreenSpaceRayTracing"]?.toBooleanStrictOrNull()?.let { worldScreenSpaceRayTracing = it }
        kv["worldRayTraceSteps"]?.toIntOrNull()?.let { worldRayTraceSteps = it.coerceIn(2, 8) }
        kv["worldLightingStrength"]?.toFloatOrNull()?.let { worldLightingStrength = it.coerceIn(0f, 3f) }
        kv["worldWaterWaveStrength"]?.toFloatOrNull()?.let { worldWaterWaveStrength = it.coerceIn(0f, 1.5f) }
        kv["worldSurfaceHighlights"]?.toBooleanStrictOrNull()?.let { worldSurfaceHighlights = it }
        kv["worldDynamicBloom"]?.toBooleanStrictOrNull()?.let { worldDynamicBloom = it }
        kv["worldWetGroundStrength"]?.toFloatOrNull()?.let { worldWetGroundStrength = it.coerceIn(0f, 2f) }
        kv["worldDynamicLights"]?.toBooleanStrictOrNull()?.let { worldDynamicLights = it }
        kv["worldCombatParticles"]?.toBooleanStrictOrNull()?.let { worldCombatParticles = it }
        kv["worldAtmospherePreset"]?.takeIf { it in ATMOSPHERE_VALUES }?.let { worldAtmospherePreset = it }
        kv["worldWeatherMode"]?.takeIf { it in WEATHER_VALUES }?.let { worldWeatherMode = it }
        kv["communityDlss5Directory"]?.replace("\\\\", "\\")?.let { communityDlss5Directory = it }
    }

    private fun saveLocked(file: File) {
        file.parentFile?.mkdirs()
        val props = Properties().apply {
            setProperty("audioMigrated", audioMigrated.toString())
            setProperty("enhancedGameSounds", enhancedGameSounds.toString())
            setProperty("enhancedWorldAmbience", enhancedWorldAmbience.toString())
            setProperty("worldAmbienceVolume", worldAmbienceVolume.toString())
            setProperty("enhancedWorldRendering", enhancedWorldRendering.toString())
            setProperty("hdRedrawnTextures", hdRedrawnTextures.toString())
            setProperty("hdTerrainTilesets", hdTerrainTilesets.toString())
            setProperty("worldScreenSpaceReflections", worldScreenSpaceReflections.toString())
            setProperty("worldScreenSpaceRayTracing", worldScreenSpaceRayTracing.toString())
            setProperty("worldRayTraceSteps", worldRayTraceSteps.toString())
            setProperty("worldLightingStrength", worldLightingStrength.toString())
            setProperty("worldWaterWaveStrength", worldWaterWaveStrength.toString())
            setProperty("worldSurfaceHighlights", worldSurfaceHighlights.toString())
            setProperty("worldDynamicBloom", worldDynamicBloom.toString())
            setProperty("worldWetGroundStrength", worldWetGroundStrength.toString())
            setProperty("worldDynamicLights", worldDynamicLights.toString())
            setProperty("worldCombatParticles", worldCombatParticles.toString())
            setProperty("worldAtmospherePreset", worldAtmospherePreset)
            setProperty("worldWeatherMode", worldWeatherMode)
            setProperty("communityDlss5Directory", communityDlss5Directory)
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writer(Charsets.UTF_8).use { props.store(it, "RWPP Graphics Extension Settings") }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    fun resetDefaults() {
        apply(GraphicsSettingsSnapshot())
        backingFile = null
        audioMigrated = false
    }

    val ATMOSPHERE_VALUES = listOf("Natural", "GoldenHour", "Overcast", "NightOps")
    val WEATHER_VALUES = listOf("Clear", "Clouds", "Rain", "Snow", "Embers")
}
