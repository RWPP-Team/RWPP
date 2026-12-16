/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.selection

/**
 * Tracks rapid double-taps on "select same type" so the first tap keeps vanilla viewport scoping
 * and a second tap within [windowMillis] for the same unit type expands to the whole map.
 */
internal class SameTypeSelectionTracker(
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
) {
    private var armed = false
    private var lastMapIdentity: Any? = null
    private var lastTeamId: Int? = null
    private var lastUnitTypeKey: Any? = null
    private var lastTapMillis: Long = 0L

    init {
        require(windowMillis > 0L)
    }

    /** Returns true when this tap should expand selection across the entire map. */
    fun recordTap(
        mapIdentity: Any?,
        teamId: Int?,
        unitTypeKey: Any?,
        nowMillis: Long,
    ): Boolean {
        val elapsed = nowMillis - lastTapMillis
        val matched = armed &&
            mapIdentity === lastMapIdentity &&
            teamId == lastTeamId &&
            unitTypeKey != null &&
            unitTypeKey == lastUnitTypeKey &&
            elapsed in 0L..windowMillis
        if (matched) {
            reset()
            return true
        }
        armed = unitTypeKey != null
        lastMapIdentity = mapIdentity
        lastTeamId = teamId
        lastUnitTypeKey = unitTypeKey
        lastTapMillis = nowMillis
        return false
    }

    fun reset() {
        armed = false
        lastMapIdentity = null
        lastTeamId = null
        lastUnitTypeKey = null
        lastTapMillis = 0L
    }

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 500L
    }
}
