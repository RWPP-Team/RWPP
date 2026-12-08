/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api

import io.github.rwml.api.ExtensionContext
import org.koin.core.Koin

/**
 * API 运行时启动的共享 Koin 容器。
 */
lateinit var appKoin: Koin
    internal set

@Volatile
private var boundExtensionContext: ExtensionContext? = null

/** RWML extension context owned by the core RWPP runtime. */
val apiExtensionContext: ExtensionContext
    get() = checkNotNull(boundExtensionContext) { "The RWML API runtime has not been loaded" }

fun bindApiCoreRuntime(koin: Koin, context: ExtensionContext) {
    appKoin = koin
    boundExtensionContext = context
}

/**
 * 房间列表协议里的游戏版本号，1.15 对应 176。
 */
const val gameVersion: Int = 176
