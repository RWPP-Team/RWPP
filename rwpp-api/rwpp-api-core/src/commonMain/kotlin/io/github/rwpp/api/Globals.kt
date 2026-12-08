/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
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
