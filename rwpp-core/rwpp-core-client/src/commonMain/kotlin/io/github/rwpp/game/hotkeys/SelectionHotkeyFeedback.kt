/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hotkeys

import java.util.concurrent.atomic.AtomicLong

internal data class SelectionHotkeyNotice(
    val sequence: Long,
    val keyBadge: String,
    val message: String,
    val emittedAtMillis: Long,
)

internal const val SELECTION_TOAST_FADE_IN_MILLIS = 140L
internal const val SELECTION_TOAST_HOLD_MILLIS = 1460L
internal const val SELECTION_TOAST_FADE_OUT_MILLIS = 300L
internal const val SELECTION_TOAST_TOTAL_MILLIS =
    SELECTION_TOAST_FADE_IN_MILLIS + SELECTION_TOAST_HOLD_MILLIS + SELECTION_TOAST_FADE_OUT_MILLIS

internal fun selectionHotkeyToastAlpha(ageMillis: Long, animated: Boolean): Float {
    if (ageMillis < 0L || ageMillis >= SELECTION_TOAST_TOTAL_MILLIS) return 0f
    if (!animated) return 1f
    val fadeInEnd = SELECTION_TOAST_FADE_IN_MILLIS
    val fadeOutStart = SELECTION_TOAST_FADE_IN_MILLIS + SELECTION_TOAST_HOLD_MILLIS
    return when {
        ageMillis < fadeInEnd -> (ageMillis.toFloat() / fadeInEnd).coerceIn(0f, 1f)
        ageMillis <= fadeOutStart -> 1f
        else -> (1f - (ageMillis - fadeOutStart).toFloat() / SELECTION_TOAST_FADE_OUT_MILLIS).coerceIn(0f, 1f)
    }
}

/**
 * Thread-safe transient notice bus published by selection hotkeys on the game thread and
 * observed by the Aero HUD toast overlay without blocking world input.
 */
internal object SelectionHotkeyFeedback {
    private val nextSequence = AtomicLong(0L)

    @Volatile
    private var latest: SelectionHotkeyNotice? = null

    fun publish(
        keyBadge: String,
        message: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): SelectionHotkeyNotice? {
        val cleanMessage = message.trim()
        if (cleanMessage.isEmpty()) return null
        val cleanBadge = keyBadge.trim().uppercase()
        val notice = SelectionHotkeyNotice(
            sequence = nextSequence.incrementAndGet(),
            keyBadge = cleanBadge,
            message = cleanMessage,
            emittedAtMillis = nowMillis,
        )
        latest = notice
        return notice
    }

    fun current(nowMillis: Long = System.currentTimeMillis()): SelectionHotkeyNotice? {
        val notice = latest ?: return null
        val age = nowMillis - notice.emittedAtMillis
        return if (age in 0L until SELECTION_TOAST_TOTAL_MILLIS) notice else null
    }

    fun clear() {
        latest = null
    }
}
