/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.config

/** Platform persistence used by the single API-owned ConfigIO implementation. */
internal expect object ConfigStorage {
    fun saveConfig(name: String, source: String)
    fun readConfig(name: String): String?
    fun deleteConfig(name: String)
    fun saveSingleConfig(group: String, key: String, value: String)
    fun readSingleConfig(group: String, key: String): String?
}
