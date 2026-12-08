/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api

import kotlinx.coroutines.CoroutineScope

/**
 * 跑在游戏线程上的协程作用域，由 API 运行时初始化。
 */
lateinit var gameScope: CoroutineScope
    private set

fun bindGameScope(scope: CoroutineScope) {
    gameScope = scope
}
