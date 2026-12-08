/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

internal enum class AoiRole { ORDINARY, GUEST, HOST }

internal object SessionMode {
    @Volatile private var role = AoiRole.ORDINARY
    val aoi get() = nativeGuest
    val nativeGuest get() = role == AoiRole.GUEST
    val nativeHost get() = role == AoiRole.HOST
    val visibilityRestricted get() = role != AoiRole.ORDINARY
    private val predicting = ThreadLocal.withInitial { false }
    val localCommand get() = nativeGuest && predicting.get()
    val simulationTickHz get() = ProtectedNativeRuntime.REPLICATION_TICK_HZ

    fun <T> predictCommand(action: () -> T): T {
        check(nativeGuest && !predicting.get())
        predicting.set(true)
        try {
            return action()
        } finally {
            predicting.remove()
        }
    }

    fun activateNativeGuest(visibilityRestricted: Boolean = true) {
        role = if (visibilityRestricted) AoiRole.GUEST else AoiRole.ORDINARY
    }

    fun activateNativeHost() { role = AoiRole.HOST }
    fun clearNativeProtection() { role = AoiRole.ORDINARY }
    fun cancelNativeSimulation() = nativeGuest
}
