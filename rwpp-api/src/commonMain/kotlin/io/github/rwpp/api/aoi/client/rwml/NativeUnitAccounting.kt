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
