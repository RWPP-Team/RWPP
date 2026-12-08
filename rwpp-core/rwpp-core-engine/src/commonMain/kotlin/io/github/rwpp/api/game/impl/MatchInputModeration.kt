/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

/** One budget per player across connection changes and all gameplay input transports. */
internal class MatchInputModeration<P : Any> {
    enum class Decision { ALLOW, DROP, WARN, KICK }

    private class PlayerInput {
        val gestures = RoomCommandBudget.Bucket(burst = 28, perSecond = 14)
        val overruns = ArrayDeque<Long>()
        var warnedAt: Long? = null
        var kicked = false
    }

    private val players = java.util.IdentityHashMap<P, PlayerInput>()

    @Synchronized
    fun check(player: P, now: Long): Decision {
        val input = players.getOrPut(player) { PlayerInput() }
        if (input.kicked) return Decision.DROP
        if (input.gestures.take(now)) return Decision.ALLOW

        val warnedAt = input.warnedAt
        if (warnedAt != null && now - warnedAt < 4 * SECOND) return Decision.DROP
        if (warnedAt != null && now - warnedAt >= 45 * SECOND) {
            input.warnedAt = null
            input.overruns.clear()
        }

        // A network flush can deliver a burst in one instant. It can contribute only one overrun.
        while (input.overruns.firstOrNull()?.let { now - it >= 8 * SECOND } == true) input.overruns.removeFirst()
        if (input.overruns.lastOrNull()?.let { now - it < SECOND } == true) return Decision.DROP
        input.overruns.addLast(now)
        if (input.overruns.size < 3) return Decision.DROP
        input.overruns.clear()
        if (input.warnedAt == null) {
            input.warnedAt = now
            return Decision.WARN
        }
        input.kicked = true
        return Decision.KICK
    }

    @Synchronized
    fun warningFailed(player: P) {
        players[player]?.warnedAt = null
    }

    @Synchronized
    fun isKicked(player: P): Boolean = players[player]?.kicked == true

    @Synchronized
    fun clear() = players.clear()

    private companion object {
        const val SECOND = 1_000_000_000L
    }
}
