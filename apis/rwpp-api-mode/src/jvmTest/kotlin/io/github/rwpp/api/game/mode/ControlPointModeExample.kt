package io.github.rwpp.api.game.mode

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.event.events.SimulationAfterTickEvent

/** Register this mode in a host extension with GameModes.register; no guest extension is needed. */
class ControlPointModeExample : GameMode {
    override val id = "example:control-point"
    override val displayName = "Control Point"
    override val kind = GameModeKind.BASE
    override val requiresHostAuthority = true
    override val requiresRwppRoom = true

    override fun onEnable(context: GameModeContext) {
        val totals = linkedMapOf<Int, Int>()
        val showObjective = mutableSetOf<Team>()
        val feature = context.registerRoomFeature(RoomFeatureKey(id)) { player, action ->
            if (action == "objective") showObjective += player
        }

        GlobalEventChannel.filter(SimulationAfterTickEvent::class).subscribeAlways(context.eventOwner) { event ->
            val engine = event.engine
            val map = engine.map ?: return@subscribeAlways
            if (!engine.networkEngine.gameStarted || event.tick % 60 != 0) return@subscribeAlways
            val objectiveX = map.mapWidthInTiles * map.tileWidth / 2f
            val objectiveY = map.mapHeightInTiles * map.tileHeight / 2f
            val occupiers = mutableSetOf<Int>()
            for (entry in NativeUnit.getNewUnits()) {
                val unit = entry as NativeUnit
                val team = unit.team ?: continue
                if (team.teamId < 0 || unit.dead || unit.removed) continue
                val dx = unit.x - objectiveX
                val dy = unit.y - objectiveY
                if (dx * dx + dy * dy <= 180f * 180f) occupiers += team.allyTeam
                if (occupiers.size > 1) break
            }
            occupiers.singleOrNull()?.let { totals[it] = (totals[it] ?: 0) + 1 }
            val rows = totals.entries.sortedByDescending { it.value }.take(16).map { (team, score) ->
                RoomFeatureRow(Team.getLetterForTeamId(team), score.toString())
            }
            val board = RoomFeatureBoard(displayName, rows, actions = listOf(RoomFeatureAction("objective", "Objective")))
            feature.publish(board)
            for (player in context.gameRoom.getPlayers()) if (player in showObjective) {
                feature.publish(board.copy(notice = "Hold the centre of the map to score points."), player)
            }
        }
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(context.eventOwner) {
            totals.clear()
            showObjective.clear()
        }
    }
}
