/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

/** Scopes native presentation suppression to historical local replay on the calling thread. */
object ReplayPresentation {
    private val suppressed = ThreadLocal<Boolean>()

    val active: Boolean
        get() = suppressed.get() == true

    fun <T> suppress(block: () -> T): T {
        val previous = suppressed.get()
        suppressed.set(true)
        try {
            return block()
        } finally {
            if (previous == null) {
                suppressed.remove()
            } else {
                suppressed.set(previous)
            }
        }
    }
}
