/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game

import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.loadingMessage
import io.github.rwpp.api.ui.aero.loadingOverlayKeepsContent

internal class ModMemoryLoadFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

internal class NativeModLoadProgress {
    val failedMods = linkedSetOf<String>()
    private var lastProgressNanos = 0L
    private val visible = loadingOverlayKeepsContent

    fun run(load: () -> Unit) {
        current.set(this)
        try {
            load()
            if (visible) publish(readI18n("rwpp.mod.finishingLoad"))
        } finally {
            current.remove()
        }
    }

    companion object {
        private val current = ThreadLocal<NativeModLoadProgress>()

        fun report(message: String?) {
            val operation = current.get() ?: return
            if (!operation.visible || message.isNullOrBlank()) return
            val now = System.nanoTime()
            if (now - operation.lastProgressNanos < 125_000_000L) return
            val unit = nativeUnitProgress.matchEntire(message)
            publish(if (unit != null) readI18n("rwpp.mod.loadingUnits", unit.groupValues[1], unit.groupValues[2])
            else message)
            operation.lastProgressNanos = now
        }

        fun modStarted(title: String) {
            if (current.get()?.visible == true) report(readI18n("rwpp.mod.loadingMod", title))
        }

        private fun publish(message: String) {
            loadingMessage = message
            presentNativeModProgress()
        }

        /** Returns false during engine startup, when there is no in-app reload transaction. */
        fun failed(title: String): Boolean = current.get()?.let {
            it.failedMods.add(title)
            true
        } ?: false

        private val nativeUnitProgress = Regex("""Loading units - (\d+) \((.*)\)""")
    }
}
