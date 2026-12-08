/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api

/**
 * 由宿主在启动阶段统一回调的初始化接口。
 *
 * 扩展把需要延后到 Koin 容器就绪之后才能执行的装配放进这里，宿主只调用一次 [init]。
 */
interface Initialization {
    fun init()

    /** Called by the built-in API extension after the game adapter has finished loading. */
    fun onGameLoaded() = Unit
}
