/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hud

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.PromptResult
import kotlin.math.roundToInt

internal const val TOUCH_ZOOM_BUTTON_HUD_ID = "touch_zoom_button"
internal const val TOUCH_PROMPT_CONFIRM_HUD_ID = "touch_prompt_confirm"
internal const val TOUCH_PROMPT_CANCEL_HUD_ID = "touch_prompt_cancel"
internal const val TOUCH_PROMPT_REPEAT_HUD_ID = "touch_prompt_repeat"

internal val NATIVE_TOUCH_CONTROL_HUD_IDS: Set<String> = setOf(
    TOUCH_ZOOM_BUTTON_HUD_ID,
    TOUCH_PROMPT_CONFIRM_HUD_ID,
    TOUCH_PROMPT_CANCEL_HUD_ID,
    TOUCH_PROMPT_REPEAT_HUD_ID,
)

/** Pixel rectangle measured in the Compose root coordinate space. */
internal data class NativeTouchControlBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val rootWidth: Float,
    val rootHeight: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun isValid(): Boolean =
        left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
            rootWidth.isFinite() && rootHeight.isFinite() &&
            rootWidth > 0f && rootHeight > 0f && width >= 4f && height >= 4f
}

/** Integer rectangle in [GameEngine] screen pixel space. */
internal data class EnginePixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

/**
 * Runtime coordinate bridge from Compose HUD editor anchors to native Android touch controls
 * (zoom slider button and building/action placement prompt buttons).
 */
internal object NativeTouchHudLayout {
    @Volatile
    private var zoomBounds: NativeTouchControlBounds? = null

    @Volatile
    private var confirmBounds: NativeTouchControlBounds? = null

    @Volatile
    private var cancelBounds: NativeTouchControlBounds? = null

    @Volatile
    private var repeatBounds: NativeTouchControlBounds? = null

    fun updateZoom(bounds: NativeTouchControlBounds?) {
        zoomBounds = bounds?.takeIf(NativeTouchControlBounds::isValid)
    }

    fun updatePrompt(result: PromptResult, bounds: NativeTouchControlBounds?) {
        val valid = bounds?.takeIf(NativeTouchControlBounds::isValid)
        when (result) {
            PromptResult.yes -> confirmBounds = valid
            PromptResult.no -> cancelBounds = valid
            PromptResult.more -> repeatBounds = valid
        }
    }

    fun clearAll() {
        zoomBounds = null
        confirmBounds = null
        cancelBounds = null
        repeatBounds = null
    }

    fun currentZoomBounds(): NativeTouchControlBounds? = zoomBounds

    fun currentPromptBounds(result: PromptResult): NativeTouchControlBounds? = when (result) {
        PromptResult.yes -> confirmBounds
        PromptResult.no -> cancelBounds
        PromptResult.more -> repeatBounds
    }

    internal fun toEngineRect(
        bounds: NativeTouchControlBounds?,
        screenWidth: Float,
        screenHeight: Float,
    ): EnginePixelRect? {
        if (bounds == null || !bounds.isValid()) return null
        if (!screenWidth.isFinite() || !screenHeight.isFinite() || screenWidth <= 0f || screenHeight <= 0f) return null
        val sx = screenWidth / bounds.rootWidth
        val sy = screenHeight / bounds.rootHeight
        val maxW = screenWidth.roundToInt().coerceAtLeast(1)
        val maxH = screenHeight.roundToInt().coerceAtLeast(1)
        val rawWidth = (bounds.width * sx).roundToInt().coerceIn(1, maxW)
        val rawHeight = (bounds.height * sy).roundToInt().coerceIn(1, maxH)
        val left = (bounds.left * sx).roundToInt().coerceIn(0, (maxW - rawWidth).coerceAtLeast(0))
        val top = (bounds.top * sy).roundToInt().coerceIn(0, (maxH - rawHeight).coerceAtLeast(0))
        return EnginePixelRect(left, top, left + rawWidth, top + rawHeight)
    }

    internal fun computeZoomTrackRect(
        bounds: NativeTouchControlBounds?,
        screenWidth: Float,
        screenHeight: Float,
        dipScale: Float,
    ): EnginePixelRect? {
        val base = toEngineRect(bounds, screenWidth, screenHeight) ?: return null
        val cx = (base.left + base.right) / 2
        val cy = (base.top + base.bottom) / 2f
        val halfTrack = 50f * dipScale.coerceAtLeast(0.5f)
        val maxH = screenHeight.roundToInt().coerceAtLeast(1)
        val top = (cy - halfTrack).roundToInt().coerceIn(0, maxH)
        val bottom = (cy + halfTrack).roundToInt().coerceIn(top, maxH)
        return EnginePixelRect(cx - 4, top, cx + 4, bottom)
    }

    internal fun computeZoomButtonRect(
        bounds: NativeTouchControlBounds?,
        screenWidth: Float,
        screenHeight: Float,
        dipScale: Float,
        userZoomFactor: Float,
    ): EnginePixelRect? {
        val base = toEngineRect(bounds, screenWidth, screenHeight) ?: return null
        val safeDip = dipScale.coerceAtLeast(0.5f)
        val zoomOffset = if (userZoomFactor > 1f) {
            -((userZoomFactor - 1f) * 3f * safeDip)
        } else {
            ((1f - userZoomFactor) * 20f + 1f) * safeDip
        }
        val halfH = base.height / 2f
        val baseCy = (base.top + base.bottom) / 2f
        val shiftedCy = (baseCy + zoomOffset).coerceIn(halfH, (screenHeight - halfH).coerceAtLeast(halfH))
        val maxH = screenHeight.roundToInt().coerceAtLeast(1)
        val top = (shiftedCy - halfH).roundToInt().coerceIn(0, (maxH - base.height).coerceAtLeast(0))
        return EnginePixelRect(base.left, top, base.right, top + base.height)
    }

    internal fun computeZoomDrawScale(
        bounds: NativeTouchControlBounds?,
        screenWidth: Float,
        screenHeight: Float,
    ): Float? {
        val base = toEngineRect(bounds, screenWidth, screenHeight) ?: return null
        return minOf(base.width / 48f, base.height / 54f).coerceAtLeast(0.1f)
    }

    internal fun computePromptButtonRect(
        bounds: NativeTouchControlBounds?,
        screenWidth: Float,
        screenHeight: Float,
    ): EnginePixelRect? {
        val base = toEngineRect(bounds, screenWidth, screenHeight) ?: return null
        val size = minOf(base.width, base.height).coerceAtLeast(1)
        val cx = (base.left + base.right) / 2
        val cy = (base.top + base.bottom) / 2
        val maxW = screenWidth.roundToInt().coerceAtLeast(size)
        val maxH = screenHeight.roundToInt().coerceAtLeast(size)
        val left = (cx - size / 2).coerceIn(0, maxW - size)
        val top = (cy - size / 2).coerceIn(0, maxH - size)
        return EnginePixelRect(left, top, left + size, top + size)
    }

    internal fun computePromptDrawScale(
        bounds: NativeTouchControlBounds?,
        screenWidth: Float,
        screenHeight: Float,
    ): Float? {
        val rect = computePromptButtonRect(bounds, screenWidth, screenHeight) ?: return null
        return (rect.width / 100f).coerceAtLeast(0.1f)
    }

    fun zoomTrackRect(engine: GameEngine?): EnginePixelRect? {
        engine ?: return null
        return computeZoomTrackRect(zoomBounds, engine.screenWidth, engine.screenHeight, engine.dipScale)
    }

    fun zoomButtonRect(engine: GameEngine?): EnginePixelRect? {
        engine ?: return null
        return computeZoomButtonRect(
            zoomBounds,
            engine.screenWidth,
            engine.screenHeight,
            engine.dipScale,
            engine.userZoomFactor,
        )
    }

    fun zoomDrawScale(engine: GameEngine?): Float? {
        engine ?: return null
        return computeZoomDrawScale(zoomBounds, engine.screenWidth, engine.screenHeight)
    }

    fun promptButtonRect(result: PromptResult, engine: GameEngine?): EnginePixelRect? {
        engine ?: return null
        return computePromptButtonRect(currentPromptBounds(result), engine.screenWidth, engine.screenHeight)
    }

    fun promptDrawScale(result: PromptResult, engine: GameEngine?): Float? {
        engine ?: return null
        return computePromptDrawScale(currentPromptBounds(result), engine.screenWidth, engine.screenHeight)
    }
}
