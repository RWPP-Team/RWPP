/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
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
