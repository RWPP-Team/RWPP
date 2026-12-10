/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import io.github.rwpp.api.ui.aero.AeroCyberOverlay
import io.github.rwpp.api.ui.aero.skiaGlitchEffect
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.api.ui.theme.RwppSceneTransitionKind
import io.github.rwpp.api.ui.theme.ThemeTransitionDrawContext

/** Changes on navigation and when a different Aero color scheme has been selected. */
data class SceneTransitionContext(val screen: Screen, val themeGeneration: Int)

fun interface SceneTransitionEffect {
    /** Render the current screen's content once, with optional decoration or a drawing modifier. */
    @Composable
    fun Render(context: SceneTransitionContext, content: @Composable () -> Unit)
}

/** Client-wide default, shared by desktop and Android. Assign the Aero effect to restore it. */
object SceneTransitions {
    var effect: SceneTransitionEffect by mutableStateOf(
        AeroSceneTransition, referentialEqualityPolicy()
    )
}

/** An editable ComposeScopeTree call site. The navigator supplies every argument explicitly. */
@Composable
fun SceneTransition(
    context: SceneTransitionContext,
    enabled: Boolean,
    effect: SceneTransitionEffect,
    content: @Composable () -> Unit,
) {
    val currentContent = rememberUpdatedState(content)
    val screenContent = remember { movableContentOf { currentContent.value() } }
    if (enabled) effect.Render(context, screenContent) else screenContent()
}

object AeroSceneTransition : SceneTransitionEffect {
    @Composable
    override fun Render(context: SceneTransitionContext, content: @Composable () -> Unit) {
        val progress = remember { Animatable(0f) }
        LaunchedEffect(context) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(140, easing = LinearEasing))
            progress.animateTo(0f, tween(140, easing = LinearEasing))
        }
        val amount = progress.value
        val time = amount * 0.28f
        val transitionStyle = LocalRwppThemeStyle.current.transition
        val colors = MaterialTheme.colorScheme
        Box(Modifier.fillMaxSize()) {
            when (transitionStyle.sceneEffect) {
                RwppSceneTransitionKind.CYBER_GLITCH -> {
                    Box(Modifier.fillMaxSize().skiaGlitchEffect(amount, time)) { content() }
                    if (transitionStyle.sceneOverlayPainter != null) {
                        if (amount > 0.01f) {
                            Canvas(Modifier.fillMaxSize()) {
                                transitionStyle.sceneOverlayPainter?.invoke(
                                    this,
                                    ThemeTransitionDrawContext(
                                        progress = amount,
                                        timeSeconds = time,
                                        primaryColor = colors.primary,
                                        secondaryColor = colors.secondary,
                                        tertiaryColor = colors.tertiary,
                                    )
                                )
                            }
                        }
                    } else {
                        AeroCyberOverlay(amount, time, Modifier.fillMaxSize())
                    }
                }
                RwppSceneTransitionKind.CLASSIC_FADE -> {
                    Box(Modifier.fillMaxSize()) { content() }
                    if (amount > 0.01f) {
                        Canvas(Modifier.fillMaxSize()) {
                            if (transitionStyle.sceneOverlayPainter != null) {
                                transitionStyle.sceneOverlayPainter?.invoke(
                                    this,
                                    ThemeTransitionDrawContext(
                                        progress = amount,
                                        timeSeconds = time,
                                        primaryColor = colors.primary,
                                        secondaryColor = colors.secondary,
                                        tertiaryColor = colors.tertiary,
                                    )
                                )
                            } else {
                                drawRect(Color.Black.copy(alpha = 0.28f * amount))
                            }
                        }
                    }
                }
                RwppSceneTransitionKind.STARLIGHT_VEIL -> {
                    Box(Modifier.fillMaxSize()) { content() }
                    if (amount > 0.01f) {
                        Canvas(Modifier.fillMaxSize()) {
                            if (transitionStyle.sceneOverlayPainter != null) {
                                transitionStyle.sceneOverlayPainter?.invoke(
                                    this,
                                    ThemeTransitionDrawContext(
                                        progress = amount,
                                        timeSeconds = time,
                                        primaryColor = colors.primary,
                                        secondaryColor = colors.secondary,
                                        tertiaryColor = colors.tertiary,
                                    )
                                )
                            } else {
                                drawRect(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            colors.tertiary.copy(alpha = 0.28f * amount),
                                            colors.primary.copy(alpha = 0.22f * amount),
                                            colors.secondary.copy(alpha = 0.14f * amount),
                                            Color.Transparent,
                                        ),
                                        center = Offset(size.width * 0.5f, size.height * 0.4f),
                                        radius = maxOf(size.width, size.height) * 0.85f,
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
