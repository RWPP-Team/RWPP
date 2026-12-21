/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext

import io.github.rwml.api.Extension
import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwml.api.i18n.Messages
import io.github.rwpp.api.extension.ExtensionSetting
import io.github.rwpp.api.extension.ExtensionSettings
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.ui.navigation.SettingsSection
import io.github.rwpp.api.ui.navigation.SettingsSections
import io.github.rwpp.graphicsext.lighting.WorldGraphicsRenderBackend
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import java.io.File
import java.util.Locale
import java.util.Properties

private val log = logger()

/**
 * Official RWPP Graphics extension bundling enhanced world lighting/shaders, combat VFX,
 * HD redrawn vanilla textures, and Community DLSS 5 controller integration.
 */
class GraphicsExtension : Extension {
    override fun onLoad(context: ExtensionContext) {
        val tables = listOf("en", "zh").associateWith { language ->
            Properties().apply {
                checkNotNull(i18nStream(language)) { "Missing graphics i18n resource for $language" }.use(::load)
            }
        }
        runCatching { Rwml.get()?.ui()?.messages() }.getOrNull()?.let { messages ->
            context.own(messages.register(object : Messages.Source {
                override fun find(locale: Locale, key: String): String? =
                    tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)

                override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
            }))
        }

        val dataDir = context.dataDirectory().toFile()
        val legacyToml = File(
            System.getProperty("rwpp.gameRoot") ?: System.getProperty("user.dir"),
            "io.github.rwpp.config.Settings.toml",
        )
        GraphicsExtensionSettings.initialize(dataDir, legacyToml)

        context.own(io.github.rwpp.api.extension.SoundPackBridge.register(
            io.github.rwpp.graphicsext.audio.GraphicsSoundPacks,
        ))
        context.own(AutoCloseable { io.github.rwpp.graphicsext.audio.NativeGameSoundPack.restoreVanilla() })

        context.own(WorldGraphicsBridge.registerRenderHook(WorldGraphicsRenderBackend))
        context.own(WorldGraphicsBridge.registerTextureHook(WorldHdTextures))

        var editBaseline: GraphicsSettingsSnapshot? = null
        context.own(
            SettingsSections.register(
                SettingsSection(
                    id = EXTENSION_ID,
                    category = "graphics",
                    order = 100,
                    onCapture = { editBaseline = GraphicsExtensionSettings.snapshot() },
                    hasChanges = { editBaseline != null && editBaseline != GraphicsExtensionSettings.snapshot() },
                    onSave = {
                        GraphicsExtensionSettings.save()
                        editBaseline = GraphicsExtensionSettings.snapshot()
                    },
                    onDiscard = { editBaseline?.let(GraphicsExtensionSettings::apply) },
                    content = { GraphicsExtensionSettingsContent() },
                )
            )
        )

        context.own(
            ExtensionSettings.register(
                context,
                listOf(
                    ExtensionSetting.Toggle(
                        label = readI18n("rwpp.settings.enhancedWorldRendering"),
                        read = { GraphicsExtensionSettings.enhancedWorldRendering },
                        write = {
                            GraphicsExtensionSettings.enhancedWorldRendering = it
                            GraphicsExtensionSettings.save()
                        },
                    ),
                    ExtensionSetting.Toggle(
                        label = readI18n("rwpp.settings.hdRedrawnTextures"),
                        read = { GraphicsExtensionSettings.hdRedrawnTextures },
                        write = {
                            GraphicsExtensionSettings.hdRedrawnTextures = it
                            WorldHdTextures.requestMapTerrainRefresh()
                            GraphicsExtensionSettings.save()
                        },
                    ),
                    ExtensionSetting.Toggle(
                        label = readI18n("rwpp.settings.hdTerrainTilesets"),
                        read = { GraphicsExtensionSettings.hdTerrainTilesets },
                        write = {
                            GraphicsExtensionSettings.hdTerrainTilesets = it
                            WorldHdTextures.requestMapTerrainRefresh()
                            GraphicsExtensionSettings.save()
                        },
                    ),
                ),
            )
        )

        log.info("RWPP Graphics extension loaded ($EXTENSION_ID)")
    }

    private fun i18nStream(language: String) =
        GraphicsExtension::class.java.getResourceAsStream("/i18n/graphics_$language.properties")
            ?.reader(Charsets.UTF_8)

    companion object {
        const val EXTENSION_ID = "io.github.rwpp.graphics"
    }
}
