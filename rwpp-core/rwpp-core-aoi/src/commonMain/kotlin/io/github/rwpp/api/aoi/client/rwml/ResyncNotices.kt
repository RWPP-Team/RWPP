/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.rwml

/** Reports transitions, with one notice pair per burst instead of one per component or retry. */
internal class ResyncNotices {
    private var pending = false
    private var announced = false
    private var lastStart = Long.MIN_VALUE

    fun update(waiting: Boolean, now: Long): String? {
        if (waiting == pending) return null
        pending = waiting
        if (waiting) {
            announced = lastStart == Long.MIN_VALUE || now - lastStart >= 5_000_000_000L
            if (!announced) return null
            lastStart = now
            return "veil.connection.resyncing"
        }
        if (!announced) return null
        announced = false
        return "veil.connection.resynced"
    }

    fun clear() {
        pending = false
        announced = false
        lastStart = Long.MIN_VALUE
    }
}
