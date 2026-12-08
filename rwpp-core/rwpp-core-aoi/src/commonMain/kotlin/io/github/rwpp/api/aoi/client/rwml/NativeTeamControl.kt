/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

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
