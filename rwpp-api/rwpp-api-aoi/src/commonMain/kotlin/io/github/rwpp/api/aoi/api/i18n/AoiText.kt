/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.api.i18n

import io.github.rwml.api.i18n.Messages
import java.text.MessageFormat
import java.util.Locale

/**
 * AOI-owned catalog registered with the host's RWML language service.
 *
 * The two catalogs are compiled into this module from the properties files under `aoiveil/i18n` at
 * build time. An extension reaches Android as dex, and dex carries no resources, so no class loader
 * can answer for a properties file there. The files stay the source of truth; the build turns them
 * into [AoiCatalogData].
 */
object AoiText {
    private val english: Map<String, String> = AoiCatalogData.english
    private val chinese: Map<String, String> = AoiCatalogData.chinese

    @Volatile private var service: Messages? = null

    private fun catalog(language: String): Map<String, String> = if (language == "zh") chinese else english

    fun bind(messages: Messages): AutoCloseable {
        val registration = messages.register { locale, key -> catalog(locale.language)[key] }
        val previous = service
        service = messages
        return AutoCloseable {
            if (service === messages) service = previous
            registration.close()
        }
    }

    fun text(key: String, vararg arguments: Any?): String {
        // Catalog placeholders represent text, including ungrouped ports, IDs and limits.
        val values = arguments.map { it?.toString() }.toTypedArray()
        service?.let { return it.text(key, *values) }
        // Boot diagnostics/tests before a host exists use the same catalogs, without writing preferences.
        val locale = Locale.getDefault()
        val pattern = catalog(locale.language)[key] ?: english[key] ?: key
        return if (arguments.isEmpty()) pattern else MessageFormat(pattern, locale).format(values)
    }

    fun language(tag: String) {
        require(tag in setOf("en", "zh", "system")) { text("veil.language.invalid") }
        checkNotNull(service) { text("veil.language.unavailable") }.language(tag)
    }
    fun language(): String = service?.language() ?: "system"
}
