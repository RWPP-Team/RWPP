/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.core

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
actual fun platformWindowManager(width: Dp, height: Dp): WindowManager {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    return constraintWindowManager(configuration.screenWidthDp.dp, configuration.screenHeightDp.dp)
}
