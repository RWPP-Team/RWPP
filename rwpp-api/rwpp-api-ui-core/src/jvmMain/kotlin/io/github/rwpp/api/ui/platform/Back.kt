/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState

@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    val enabledState = rememberUpdatedState(enabled)
    val callback = rememberUpdatedState(onBack)
    DisposableEffect(Unit) {
        val unregister = desktopBackDispatcher.register(
            enabled = { enabledState.value },
            onBack = { callback.value() },
        )
        onDispose { unregister() }
    }
}
