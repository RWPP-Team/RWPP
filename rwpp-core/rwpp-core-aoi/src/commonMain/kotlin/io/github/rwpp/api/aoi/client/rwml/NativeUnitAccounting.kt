/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team

/** Native production checks Team's cached cap, not just NetworkEngine's advertised setting. */
internal object NativeUnitAccounting {
    fun cap(engine: RWGameEngine, maximum: Int) {
        require(maximum in 50..5000)
        engine.unitsMaxDefault = maximum
        engine.unitsMaxCap = maximum
        engine.networkEngine.teamUnitCap = maximum
        engine.networkEngine.teamUnitCapMax = maximum
        engine.settings.teamUnitCapSinglePlayer = maximum
        engine.settings.teamUnitCapHostedGame = maximum
        Team.refreshUnitCaps()
    }

    fun reconcile(engine: RWGameEngine) {
        // Restore/birth/queue changes can touch accounting multiple times. Derive it once from
        // the committed native unit list, including queues, using the engine's own counting rules.
        engine.playerTeam.updateUnitCaches(true)
    }
}
