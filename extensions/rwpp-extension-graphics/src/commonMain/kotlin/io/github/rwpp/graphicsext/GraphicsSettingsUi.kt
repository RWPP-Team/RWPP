/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroSettingDropDown
import io.github.rwpp.api.ui.aero.AeroSettingGroup
import io.github.rwpp.api.ui.aero.AeroSettingSlider
import io.github.rwpp.api.ui.aero.AeroSettingToggle
import io.github.rwpp.graphicsext.dlss5.CommunityDlss5Settings
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import kotlin.math.roundToInt

/** Compose settings section injected into RWPP's Settings -> Graphics tab when this extension is enabled. */
@Composable
internal fun GraphicsExtensionSettingsContent() {
    GraphicsExtensionSettings.audioPreferences()
    val host = WorldGraphicsBridge.host
    val isDesktop = host?.isDesktopPlatform() ?: true
    val isAndroid = host?.isAndroidPlatform() ?: false

    AeroSettingGroup(title = "SOUND PACKS", tag = "AUDIO") {
        AeroSettingToggle(
            label = readI18n("rwpp.settings.enhancedGameSounds"),
            defaultValue = GraphicsExtensionSettings.enhancedGameSounds,
            subLabel = readI18n("rwpp.settings.enhancedGameSounds.hint"),
            onCheckedChange = { GraphicsExtensionSettings.enhancedGameSounds = it },
        )
        var enhancedWorldAmbience by remember { mutableStateOf(GraphicsExtensionSettings.enhancedWorldAmbience) }
        var worldAmbienceVolume by remember { mutableStateOf(GraphicsExtensionSettings.worldAmbienceVolume.coerceIn(0f, 1.5f)) }
        AeroSettingToggle(
            label = readI18n("rwpp.settings.enhancedWorldAmbience"),
            defaultValue = enhancedWorldAmbience,
            subLabel = readI18n("rwpp.settings.enhancedWorldAmbience.hint"),
            onCheckedChange = {
                enhancedWorldAmbience = it
                GraphicsExtensionSettings.enhancedWorldAmbience = it
            },
        )
        if (enhancedWorldAmbience) {
            AeroSettingSlider(
                value = worldAmbienceVolume,
                onValueChange = {
                    worldAmbienceVolume = it
                    GraphicsExtensionSettings.worldAmbienceVolume = it
                },
                label = readI18n("rwpp.settings.worldAmbienceVolume"),
                valueRange = 0f..1.5f,
                valueFormat = { "${(it * 100f).toInt()}%" },
            )
        }
    }

    AeroSettingToggle(
        label = readI18n("rwpp.settings.enhancedWorldRendering"),
        defaultValue = GraphicsExtensionSettings.enhancedWorldRendering,
        onCheckedChange = { GraphicsExtensionSettings.enhancedWorldRendering = it },
    )
    if (isAndroid) {
        Text(
            readI18n("rwpp.settings.experimentalOpenGlWarning"),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    AeroSettingToggle(
        label = readI18n("rwpp.settings.hdRedrawnTextures"),
        defaultValue = GraphicsExtensionSettings.hdRedrawnTextures,
        subLabel = readI18n("rwpp.settings.hdRedrawnTexturesHint"),
        onCheckedChange = {
            GraphicsExtensionSettings.hdRedrawnTextures = it
            WorldHdTextures.requestMapTerrainRefresh()
        },
    )
    AeroSettingToggle(
        label = readI18n("rwpp.settings.hdTerrainTilesets"),
        defaultValue = GraphicsExtensionSettings.hdTerrainTilesets,
        subLabel = readI18n("rwpp.settings.hdTerrainTilesetsHint"),
        onCheckedChange = {
            GraphicsExtensionSettings.hdTerrainTilesets = it
            WorldHdTextures.requestMapTerrainRefresh()
        },
    )
    AeroSettingGroup(
        title = "SCREEN-SPACE LIGHTING",
        tag = "SSR / RT",
    ) {
        Text(
            readI18n("rwpp.settings.enhancedWorldLightingHint"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        AeroSettingToggle(
            label = readI18n("rwpp.settings.waterWetGroundReflections"),
            defaultValue = GraphicsExtensionSettings.worldScreenSpaceReflections,
            subLabel = readI18n("rwpp.settings.worldImageReflectionsHint"),
            onCheckedChange = { GraphicsExtensionSettings.worldScreenSpaceReflections = it },
        )
        AeroSettingToggle(
            label = readI18n("rwpp.settings.screenSpaceRayTracing"),
            defaultValue = GraphicsExtensionSettings.worldScreenSpaceRayTracing,
            subLabel = readI18n("rwpp.settings.screenSpaceRayTracingHint"),
            onCheckedChange = { GraphicsExtensionSettings.worldScreenSpaceRayTracing = it },
        )
        var rayTraceSteps by remember {
            mutableIntStateOf(GraphicsExtensionSettings.worldRayTraceSteps.coerceIn(2, 8))
        }
        AeroSettingSlider(
            label = readI18n("rwpp.settings.reflectionRaySteps"),
            value = rayTraceSteps / 8f,
            onValueChange = {
                rayTraceSteps = ((it * 4f).roundToInt() * 2).coerceIn(2, 8)
                GraphicsExtensionSettings.worldRayTraceSteps = rayTraceSteps
            },
            valueRange = 0.25f..1f,
            valueFormat = { "${((it * 4f).roundToInt() * 2).coerceIn(2, 8)}" },
        )
        Text(
            readI18n("rwpp.settings.worldLightingDescription"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        AeroSettingToggle(
            label = readI18n("rwpp.settings.groundWetSurfaceHighlights"),
            defaultValue = GraphicsExtensionSettings.worldSurfaceHighlights,
            subLabel = readI18n("rwpp.settings.originalSpriteShadingHint"),
            onCheckedChange = { GraphicsExtensionSettings.worldSurfaceHighlights = it },
        )
        AeroSettingToggle(
            label = readI18n("rwpp.settings.sceneHighlightBloom"),
            defaultValue = GraphicsExtensionSettings.worldDynamicBloom,
            onCheckedChange = { GraphicsExtensionSettings.worldDynamicBloom = it },
        )
        AeroSettingToggle(
            label = readI18n("rwpp.settings.dynamicCombatLights"),
            defaultValue = GraphicsExtensionSettings.worldDynamicLights,
            subLabel = readI18n("rwpp.settings.dynamicCombatLightsHint"),
            onCheckedChange = { GraphicsExtensionSettings.worldDynamicLights = it },
        )
        AeroSettingToggle(
            label = readI18n("rwpp.settings.combatParticles"),
            defaultValue = GraphicsExtensionSettings.worldCombatParticles,
            subLabel = readI18n("rwpp.settings.combatParticlesHint"),
            onCheckedChange = { GraphicsExtensionSettings.worldCombatParticles = it },
        )
        val atmosphereValues = GraphicsExtensionSettings.ATMOSPHERE_VALUES
        val atmosphereLabels = listOf(
            readI18n("rwpp.settings.atmospherePreset.natural"),
            readI18n("rwpp.settings.atmospherePreset.goldenHour"),
            readI18n("rwpp.settings.atmospherePreset.overcast"),
            readI18n("rwpp.settings.atmospherePreset.nightOps"),
        )
        var atmosphereIndex by remember {
            mutableIntStateOf(
                atmosphereValues.indexOf(GraphicsExtensionSettings.worldAtmospherePreset).coerceAtLeast(0)
            )
        }
        AeroSettingDropDown(
            label = readI18n("rwpp.settings.atmospherePreset"),
            items = atmosphereLabels,
            selectedIndex = atmosphereIndex,
            onItemSelected = { idx, _ ->
                atmosphereIndex = idx
                GraphicsExtensionSettings.worldAtmospherePreset = atmosphereValues[idx]
            },
        )
        val weatherValues = GraphicsExtensionSettings.WEATHER_VALUES
        val weatherLabels = listOf(
            readI18n("rwpp.settings.weatherMode.clear"),
            readI18n("rwpp.settings.weatherMode.clouds"),
            readI18n("rwpp.settings.weatherMode.rain"),
            readI18n("rwpp.settings.weatherMode.snow"),
            readI18n("rwpp.settings.weatherMode.embers"),
        )
        var weatherIndex by remember {
            mutableIntStateOf(
                weatherValues.indexOf(GraphicsExtensionSettings.worldWeatherMode).coerceAtLeast(0)
            )
        }
        AeroSettingDropDown(
            label = readI18n("rwpp.settings.weatherMode"),
            items = weatherLabels,
            selectedIndex = weatherIndex,
            onItemSelected = { idx, _ ->
                weatherIndex = idx
                GraphicsExtensionSettings.worldWeatherMode = weatherValues[idx]
            },
        )
        var wetStrength by remember {
            mutableFloatStateOf(GraphicsExtensionSettings.worldWetGroundStrength.coerceIn(0f, 2f))
        }
        AeroSettingSlider(
            label = readI18n("rwpp.settings.wetGroundReflectionStrength"),
            value = wetStrength,
            onValueChange = {
                wetStrength = it.coerceIn(0f, 2f)
                GraphicsExtensionSettings.worldWetGroundStrength = wetStrength
            },
            valueRange = 0f..2f,
            valueFormat = { "${(it * 100f).roundToInt()}%" },
        )
        var waveStrength by remember {
            mutableFloatStateOf(GraphicsExtensionSettings.worldWaterWaveStrength.coerceIn(0f, 1.5f))
        }
        AeroSettingSlider(
            label = readI18n("rwpp.settings.waterWaveStrength"),
            value = waveStrength,
            onValueChange = {
                waveStrength = it.coerceIn(0f, 1.5f)
                GraphicsExtensionSettings.worldWaterWaveStrength = waveStrength
            },
            valueRange = 0f..1.5f,
            valueFormat = { "${(it * 100f).roundToInt()}%" },
        )
        var lightingStrength by remember {
            mutableFloatStateOf(GraphicsExtensionSettings.worldLightingStrength.coerceIn(0f, 3f))
        }
        AeroSettingSlider(
            label = readI18n("rwpp.settings.sunlightHighlightIntensity"),
            value = lightingStrength,
            onValueChange = {
                lightingStrength = it.coerceIn(0f, 3f)
                GraphicsExtensionSettings.worldLightingStrength = lightingStrength
            },
            valueRange = 0f..3f,
            valueFormat = { "${(it * 100f).roundToInt()}%" },
        )
    }
    if (isDesktop) {
        CommunityDlss5Settings()
    }
}
