/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.config

import java.io.File
import java.util.*

internal actual object ConfigStorage {
    private val propertiesCache = mutableMapOf<String, Properties>()

    private fun configFile(name: String) = File(System.getProperty("user.dir"), "$name.toml")
    private fun propertiesFile(group: String) = File(System.getProperty("user.dir"), "$group.properties")

    actual fun saveConfig(name: String, source: String) {
        configFile(name).apply {
            parentFile?.mkdirs()
            writeText(source)
        }
    }

    actual fun readConfig(name: String): String? = configFile(name).takeIf(File::exists)?.readText()

    actual fun deleteConfig(name: String) {
        configFile(name).delete()
    }

    actual fun saveSingleConfig(group: String, key: String, value: String) {
        val properties = properties(group)
        synchronized(properties) {
            properties.setProperty(key, value)
            propertiesFile(group).outputStream().use { properties.store(it, null) }
        }
    }

    actual fun readSingleConfig(group: String, key: String): String? = properties(group).getProperty(key)

    private fun properties(group: String): Properties = synchronized(propertiesCache) {
        propertiesCache.getOrPut(group) {
            Properties().apply { propertiesFile(group).takeIf(File::exists)?.inputStream()?.use(::load) }
        }
    }
}
