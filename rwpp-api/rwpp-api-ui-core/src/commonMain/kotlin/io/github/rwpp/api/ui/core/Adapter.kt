/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.core

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.ui.core.LocalWindowManager

enum class WindowManager {
    Small, Middle, Large
}

@Composable
fun generalProportion(): Float {
    val manager = LocalWindowManager.current
    return when (manager) {
        WindowManager.Small -> 0.8f
        WindowManager.Middle -> 0.65f
        WindowManager.Large -> 0.5f
    }
}

@Composable
fun largeProportion(): Float {
    val manager = LocalWindowManager.current
    return when (manager) {
        WindowManager.Small -> 0.95f
        WindowManager.Middle -> 0.8f
        WindowManager.Large -> 0.65f
    }
}

@Composable
fun scaleFitFloat(): Float {
    val manager = LocalWindowManager.current
    return when (manager) {
        WindowManager.Small -> 0.7f
        WindowManager.Middle -> 0.8f
        WindowManager.Large -> 1f
    }
}

@Composable
fun Modifier.scaleFit(): Modifier {
    return this.scale(scaleFitFloat())
}

@Composable
fun constraintWindowManager(width: Dp, height: Dp): WindowManager {
    return when {
        width >= 1366.dp && height >= 768.dp -> WindowManager.Large
        width >= 700.dp && height >= 500.dp -> WindowManager.Middle
        else -> WindowManager.Small
    }
}

/** Keeps desktop split views readable on narrow or portrait windows by stacking both panes. */
@Composable
fun ResponsiveTwoPane(
    compact: Boolean,
    modifier: Modifier = Modifier,
    compactFirstHeight: Dp? = null,
    compactSecondHeight: Dp? = null,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    if (compact) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (compactFirstHeight != null && compactSecondHeight != null) {
                Box(Modifier.fillMaxWidth().height(compactFirstHeight)) { first() }
                Box(Modifier.fillMaxWidth().height(compactSecondHeight)) { second() }
            } else {
                Box(Modifier.weight(0.46f).fillMaxWidth()) { first() }
                Box(Modifier.weight(0.54f).fillMaxWidth()) { second() }
            }
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(0.46f).fillMaxHeight()) { first() }
            Box(Modifier.weight(0.54f).fillMaxHeight()) { second() }
        }
    }
}

@Composable
expect fun platformWindowManager(width: Dp, height: Dp): WindowManager
