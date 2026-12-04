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
