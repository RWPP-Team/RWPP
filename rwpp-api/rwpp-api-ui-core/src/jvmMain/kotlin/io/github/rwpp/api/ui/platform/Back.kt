/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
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
