package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team

/** Mirrors the native command controller's owner-side shared-control check. */
internal object NativeTeamControl {
    fun mayControl(engine: RWGameEngine, actorId: Int, ownerId: Int): Boolean {
        if (actorId == ownerId) return true
        if (!engine.networkEngine.gameSetup.sharedControl) return false
        return mayControl(Team.getTeam(actorId), Team.getTeam(ownerId))
    }

    fun mayControl(actor: Team?, owner: Team?): Boolean = actor != null && owner != null &&
        (actor === owner || (owner.hasSharedControl() && actor.isSameTeam(owner)))
}
