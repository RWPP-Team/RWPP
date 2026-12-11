/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import io.github.rwml.api.Extension
import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwml.api.i18n.Messages
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.ui.navigation.ExtensionPage
import io.github.rwpp.api.ui.navigation.ExtensionPages
import io.github.rwpp.mapeditor.editor.EditorServices
import io.github.rwpp.mapeditor.game.GameAssetSource
import io.github.rwpp.mapeditor.platform.gameRootDirectory
import io.github.rwpp.mapeditor.ui.MapEditorScreen
import java.util.Locale
import java.util.Properties

private val log = logger()

/** RWPP sub-extension contributing a Compose TMX map editor to the main menu. */
class MapEditorExtension : Extension {
    override fun onLoad(context: ExtensionContext) {
        val tables = listOf("en", "zh").associateWith { language ->
            Properties().apply {
                checkNotNull(i18nStream(language)) { "Missing mapeditor i18n resource for $language" }.use(::load)
            }
        }
        context.own(Rwml.get().ui().messages().register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)

            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        }))

        val root = gameRootDirectory()
        val services = EditorServices(
            assets = GameAssetSource(context.gameAssets(), root),
            gameRoot = root,
            dataDirectory = context.dataDirectory().toFile(),
        )
        context.own(services.playtest)
        val page = ExtensionPage(
            id = EXTENSION_ID,
            title = { readI18n("mapeditor.menu.title") },
            subtitle = "TMX MAP EDITOR",
            icon = Icons.Filled.Edit,
            pausesBackground = true,
            content = { close -> MapEditorScreen(services, close) },
        )
        context.own(ExtensionPages.register(page))
        log.info("Registered TMX Map Editor page ($EXTENSION_ID)")
    }

    private fun i18nStream(language: String) =
        MapEditorExtension::class.java
            .getResourceAsStream("/i18n/mapeditor_$language.properties")
            ?.reader(Charsets.UTF_8)

    companion object {
        const val EXTENSION_ID = "io.github.rwpp.mapeditor"
    }
}
