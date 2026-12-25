/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hotkeys.SELECTION_TOAST_FADE_IN_MILLIS
import io.github.rwpp.game.hotkeys.SelectionHotkeyFeedback
import io.github.rwpp.game.hotkeys.SelectionHotkeyNotice
import io.github.rwpp.game.hotkeys.selectionHotkeyToastAlpha
import io.github.rwpp.game.nativeaccess.NativeScreenMessageAccess
import org.koin.compose.koinInject

/** Native transient messages last 5, 50 or 100 ticks; sampling faster than that is wasted work. */
internal const val SCREEN_MESSAGE_SAMPLE_MILLIS = 16L

private const val SCREEN_MESSAGE_FADE_IN_MILLIS = 140L
private const val SCREEN_MESSAGE_FADE_OUT_TICKS = 18f

/** One mirrored native screen message; ticks stay native so both sides agree on the countdown. */
internal data class NativeScreenMessageSnapshot(
    val text: String,
    val ageMillis: Long,
    val remainingTicks: Float,
)

internal fun screenMessageAlpha(ageMillis: Long, remainingTicks: Float, animated: Boolean): Float {
    if (!animated) return 1f
    val appear = (ageMillis.toFloat() / SCREEN_MESSAGE_FADE_IN_MILLIS).coerceIn(0f, 1f)
    val disappear = (remainingTicks / SCREEN_MESSAGE_FADE_OUT_TICKS).coerceIn(0f, 1f)
    return minOf(appear, disappear)
}

/**
 * Shows the message BattleInterface would have painted in the middle of the play field. The native
 * draw is suppressed while the original HUD is hidden, so the text is sampled from the same fields
 * and rendered by the Aero HUD instead.
 */
@Composable
internal fun GameScreen.AeroScreenMessage(visible: Boolean) {
    val settings = koinInject<Settings>()
    var message by remember { mutableStateOf<NativeScreenMessageSnapshot?>(null) }
    var lastSample by remember { mutableLongStateOf(0L) }

    OnGameUpdate {
        val now = System.currentTimeMillis()
        if (!visible) {
            if (message != null) message = null
            lastSample = now
            return@OnGameUpdate
        }
        val elapsed = now - lastSample
        if (elapsed < SCREEN_MESSAGE_SAMPLE_MILLIS) return@OnGameUpdate
        lastSample = now
        val access = GameEngine.getInstance().interfaceEngine.battleInterface as? NativeScreenMessageAccess
        val text = access?.rwppScreenMessage()
        val remaining = access?.rwppScreenMessageTimer() ?: 0f
        val current = message
        message = when {
            text.isNullOrEmpty() || remaining <= 0f -> null
            current != null && current.text == text ->
                current.copy(ageMillis = current.ageMillis + elapsed, remainingTicks = remaining)

            else -> NativeScreenMessageSnapshot(text, 0L, remaining)
        }
    }

    val snapshot = message
    if (!visible || snapshot == null) return

    val alpha = screenMessageAlpha(snapshot.ageMillis, snapshot.remainingTicks, settings.hudAnimations)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = snapshot.text,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge.copy(
                shadow = Shadow(Color.Black.copy(alpha = 0.8f * alpha), Offset(0f, 2f), 8f)
            ),
            modifier = Modifier.widthIn(max = 720.dp).padding(horizontal = 32.dp),
        )
    }
}

/**
 * Compact non-blocking Aero HUD toast shown near top-center whenever a selection hotkey fires
 * (e.g. T for on-screen / map-wide same-type selection, Tab / Shift+Tab for subgroup cycling,
 * ',' / '.' for in-subgroup unit cycling, Ctrl+A / Ctrl+C / group hotkeys).
 */
@Composable
internal fun GameScreen.AeroSelectionHotkeyToast(
    visible: Boolean,
    topPadding: Dp = 14.dp,
) {
    val settings = koinInject<Settings>()
    var notice by remember { mutableStateOf<SelectionHotkeyNotice?>(null) }
    var ageMillis by remember { mutableLongStateOf(0L) }
    var lastSample by remember { mutableLongStateOf(0L) }

    OnGameUpdate {
        val now = System.currentTimeMillis()
        if (!visible || !settings.hideOriginalHud || !settings.showHotkeyHints) {
            SelectionHotkeyFeedback.clear()
            if (notice != null) notice = null
            lastSample = now
            return@OnGameUpdate
        }
        if (now - lastSample < SCREEN_MESSAGE_SAMPLE_MILLIS) return@OnGameUpdate
        lastSample = now
        val active = SelectionHotkeyFeedback.current(now)
        if (active == null) {
            if (notice != null) notice = null
        } else {
            if (notice?.sequence != active.sequence) {
                notice = active
            }
            ageMillis = (now - active.emittedAtMillis).coerceAtLeast(0L)
        }
    }

    val current = notice
    if (!visible || !settings.hideOriginalHud || !settings.showHotkeyHints || current == null) return
    val animated = settings.hudAnimations
    val alpha = selectionHotkeyToastAlpha(ageMillis, animated)
    if (alpha <= 0.005f) return
    val slideOffsetPx = if (animated && ageMillis < SELECTION_TOAST_FADE_IN_MILLIS) {
        (1f - (ageMillis.toFloat() / SELECTION_TOAST_FADE_IN_MILLIS).coerceIn(0f, 1f)) * -6f
    } else 0f

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AeroPanel(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .graphicsLayer {
                    this.alpha = alpha
                    translationY = slideOffsetPx
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (current.keyBadge.isNotEmpty()) {
                    AeroBadge(text = current.keyBadge)
                }
                Text(
                    text = current.message,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
