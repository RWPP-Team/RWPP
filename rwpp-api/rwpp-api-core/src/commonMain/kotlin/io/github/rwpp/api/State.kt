/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api

/**
 * 客户端当前所处的阶段。
 *
 * 界面按这份状态决定显示主菜单还是战斗界面，状态迁移通过 `StateChangedEvent` 广播。
 */
enum class State {
    Paused,
    Playing,
    Menu,
}
