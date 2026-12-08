/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.config

import kotlinx.serialization.KSerializer
import java.util.concurrent.ConcurrentHashMap

/** Explicit serializers survive a host that initialized Kotlin's ClassReference before extensions. */
object ConfigSerializers {
    private val serializers = ConcurrentHashMap<Class<*>, KSerializer<*>>()

    fun <T : Config> register(type: Class<T>, serializer: KSerializer<T>) {
        serializers[type] = serializer
    }

    @Suppress("UNCHECKED_CAST")
    internal fun <T : Config> find(type: Class<T>): KSerializer<T>? = serializers[type] as KSerializer<T>?
}
