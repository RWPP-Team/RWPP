package io.github.rwpp.api.aoi.client.rwml

internal enum class AoiRole { ORDINARY, GUEST, HOST }

internal object SessionMode {
    private data class MatchMode(val role: AoiRole, val visibilityRestricted: Boolean)
    @Volatile private var mode = MatchMode(AoiRole.ORDINARY, false)
    val aoi get() = nativeGuest
    val nativeGuest get() = mode.role == AoiRole.GUEST
    val nativeHost get() = mode.role == AoiRole.HOST
    val visibilityRestricted get() = mode.visibilityRestricted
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

    fun activateNativeGuest(visibilityRestricted: Boolean = true) { mode = MatchMode(AoiRole.GUEST, visibilityRestricted) }
    fun activateNativeHost(visibilityRestricted: Boolean = true) { mode = MatchMode(AoiRole.HOST, visibilityRestricted) }
    fun clearNativeProtection() { mode = MatchMode(AoiRole.ORDINARY, false) }
    fun cancelNativeSimulation() = nativeGuest
}
