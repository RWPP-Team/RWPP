/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License").
 */
package io.github.rwpp.ui

import android.os.Build
import android.view.Window
import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings

/** Each activity keeps its original window policy when its RWPP surface is detached. */
@Composable
internal fun androidContentInsets(window: Window?): Modifier {
    val extend = remember { appKoin.get<Settings>() }.extendIntoCutout
    if (extend && window != null && Build.VERSION.SDK_INT >= 28) {
        DisposableEffect(window) {
            val original = window.attributes.layoutInDisplayCutoutMode
            val requested = if (Build.VERSION.SDK_INT >= 30) {
                LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (requested != original) {
                window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = requested }
                window.decorView.requestApplyInsets()
            }
            onDispose {
                if (requested != original && window.attributes.layoutInDisplayCutoutMode == requested) {
                    window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = original }
                    window.decorView.requestApplyInsets()
                }
            }
        }
    }

    // The window may already be edge-to-edge. Remove the Compose cutout reservation too.
    // Never fold the IME into layout insets or remove navigation and desktop caption bars.
    val insets = if (extend) {
        WindowInsets.systemBars.exclude(WindowInsets.displayCutout)
            .union(WindowInsets.navigationBars).union(WindowInsets.captionBar)
    } else {
        WindowInsets.systemBars.union(WindowInsets.displayCutout)
    }
    return Modifier.windowInsetsPadding(insets)
}
