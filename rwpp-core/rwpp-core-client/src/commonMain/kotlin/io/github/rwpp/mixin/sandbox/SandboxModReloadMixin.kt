/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.sandbox

import android.graphics.PointF
import com.corrodinggames.rts.game.units.EditorUnit
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.mod.ModManager
import io.github.rwpp.ui.UI
import kim.der.relaycn.asm.api.annotation.*

private const val EDITOR_ACTION = "handleSpecialAction(Lcom/corrodinggames/rts/game/units/actions/SpecialAction;ZLandroid/graphics/PointF;Lcom/corrodinggames/rts/game/units/Unit;)V"

@AsmMixin("com/corrodinggames/rts/game/units/EditorUnit")
object SandboxModReloadMixin {
    private val alerts = ThreadLocal<MutableSet<String>>()

    internal fun captureAlert(message: String): Boolean = alerts.get()?.let {
        it.add(message)
        true
    } ?: false

    internal inline fun <T> withAlertCapture(block: () -> T): Pair<T, List<String>> {
        val messages = linkedSetOf<String>()
        val previous = alerts.get()
        alerts.set(messages)
        return try {
            val result = block()
            result to messages.toList()
        } finally {
            if (previous != null) alerts.set(previous) else alerts.remove()
        }
    }

    @AsmInject(method = EDITOR_ACTION, target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun retryFailedMods(callback: CallbackInfo, self: Any, action: SpecialAction, alternate: Boolean, point: PointF?, unit: GameUnit?) {
        if (alternate || action.actionIdString != "reloadOnlyActiveUnits") return
        if (GameEngine.getInstance().modManager.countErroredEnabledMods() == 0) return

        // Quick reload can only visit unit types already instantiated on the map.
        val editor = self as EditorUnit
        val fullReload = editor.specialActions.filterIsInstance<SpecialAction>()
            .firstOrNull { it.actionIdString == "reloadUnits" } ?: return
        editor.handleSpecialAction(fullReload, false, point, unit)
        callback.cancel()
    }

    @WrapOperation(
        method = EDITOR_ACTION,
        at = At(InjectionPoint.INVOKE, target = "com/corrodinggames/rts/gameFramework/mod/ModManager.reloadModDataInternal(ZZ)V"),
        ordinal = -1,
        require = 2,
    )
    fun showReloadAlerts(manager: ModManager, preserveMissing: Boolean, activeOnly: Boolean, original: Operation<Unit>) {
        val messages = linkedSetOf<String>()
        alerts.set(messages)
        try {
            original.call(manager, preserveMissing, activeOnly)
        } finally {
            alerts.remove()
            if (messages.isNotEmpty()) UI.showWarning(messages.joinToString("\n\n"))
        }
    }
}
