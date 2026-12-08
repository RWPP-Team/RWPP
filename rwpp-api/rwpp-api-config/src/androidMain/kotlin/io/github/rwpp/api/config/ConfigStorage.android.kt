/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.config

import android.content.Context
import io.github.rwpp.api.appKoin

internal actual object ConfigStorage {
    private fun preferences(name: String) = appKoin.get<Context>().applicationContext
        .getSharedPreferences(name, Context.MODE_PRIVATE)

    actual fun saveConfig(name: String, source: String) {
        check(preferences(name).edit().putString("src", source).commit()) { "Could not save configuration $name" }
    }

    actual fun readConfig(name: String): String? = preferences(name).getString("src", null)

    actual fun deleteConfig(name: String) {
        check(preferences(name).edit().remove("src").commit()) { "Could not delete configuration $name" }
    }

    actual fun saveSingleConfig(group: String, key: String, value: String) {
        check(preferences(group).edit().putString(key, value).commit()) { "Could not save configuration $group/$key" }
    }

    actual fun readSingleConfig(group: String, key: String): String? = preferences(group).getString(key, null)
}
