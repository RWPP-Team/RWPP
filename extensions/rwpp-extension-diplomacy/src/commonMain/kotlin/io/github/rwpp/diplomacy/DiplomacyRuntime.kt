/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.GameObject
import io.github.rwml.api.Rwml
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.CommandQueueEvent
import io.github.rwpp.api.event.events.SimulationBeforeTickEvent
import io.github.rwpp.api.event.events.UnitConstructionCompletedEvent
import io.github.rwpp.api.event.events.UnitDiedEvent
import io.github.rwpp.api.event.events.UnitRemovedEvent
import io.github.rwpp.api.event.events.UnitTeamChangedEvent
import io.github.rwpp.api.extension.*
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.mode.HostedRoomFeature
import io.github.rwpp.api.game.mode.RoomFeatureAction
import io.github.rwpp.api.game.mode.RoomFeatureBoard
import io.github.rwpp.api.game.mode.RoomFeatureKey
import io.github.rwpp.api.game.mode.RoomFeatureRow
import io.github.rwpp.api.game.rules.SyncedAreaGrid
import io.github.rwpp.api.game.rules.SyncedRoomRules
import io.github.rwpp.api.game.rules.SyncedRoomRulesState
import io.github.rwpp.api.logging.logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private val log = logger()

/**
 * Pure host-authoritative diplomacy runtime.
 *
 * Only the host runs this runtime. Every connected RWPP client automatically receives per-player
 * declarative UI surfaces ([ExtensionSurfaces]), alliance-merged world/minimap overlays
 * ([MapOverlays]), placement/ceasefire hints ([SyncedRoomRules]), and native chat notifications
 * without needing `rwpp-extension-diplomacy` installed on the guest side.
 */
internal object DiplomacyRuntime {
    private val lock = Any()
    @Volatile
    private var host: Host? = null

    private val displayed = MutableStateFlow<DiplomacySnapshot?>(null)
    val snapshot: StateFlow<DiplomacySnapshot?> = displayed.asStateFlow()

    private val grid = MutableStateFlow<TerritoryGrid?>(null)
    val territory: StateFlow<TerritoryGrid?> = grid.asStateFlow()

    val boardKey = RoomFeatureKey("rwpp:diplomacy-panel")
    val surfaceKey = ExtensionSurfaceKey("rwpp:diplomacy")
    private const val OVERLAY_ID = "rwpp:diplomacy-territory"

    private var surfaceHandle: HostedSurfaceHandle? = null
    private var selectionRegistration: AutoCloseable? = null
    private var feature: HostedRoomFeature? = null

    fun setHost(value: Host?) {
        synchronized(lock) {
            host = value
            if (value == null) {
                surfaceHandle?.close()
                surfaceHandle = null
                selectionRegistration?.close()
                selectionRegistration = null
            } else {
                if (surfaceHandle == null) {
                    surfaceHandle = ExtensionSurfaces.registerHost(surfaceKey) { teamId, actionId ->
                        GameScope.launch {
                            hostOrNull()?.onSurfaceAction(teamId, actionId)
                        }
                    }
                }
                if (selectionRegistration == null) {
                    selectionRegistration = SelectionObserver.registerForTeam { teamId, _ ->
                        GameScope.launch {
                            hostOrNull()?.onTeamSelectionChanged(teamId)
                        }
                    }
                }
            }
        }
    }

    fun setFeature(actions: HostedRoomFeature?) = synchronized(lock) { feature = actions }

    fun endMatch() {
        val previous = synchronized(lock) {
            val old = host
            host = null
            surfaceHandle?.close()
            surfaceHandle = null
            selectionRegistration?.close()
            selectionRegistration = null
            old
        }
        displayed.value = null
        grid.value = null
        DiplomacyRelations.clear()
        TerritoryHighlights.clear()
        MapOverlays.clearHostLayer(OVERLAY_ID)
        SyncedRoomRules.clearMatch()
        previous?.let { DiplomacyNative.restoreMatchState() }
    }

    fun hostOrNull(): Host? = host

    fun isHost(): Boolean = host != null

    fun hostGrid(): TerritoryGrid? = hostOrNull()?.grid

    /** Ceasefire predicate used by build (and optional passage) checks. */
    fun blocksFor(viewer: Int): (Int) -> Boolean = { owner ->
        owner >= 0 && owner != viewer && DiplomacyRelations.ceaseFire(viewer, owner)
    }

    internal class Host(
        val game: Game,
    ) {
        private val mapLensByTeam = HashMap<Int, Boolean>()
        private val handoverOpen = HashSet<Int>()
        private val pageByTeam = HashMap<Int, Int>()

        val session = DiplomacySession(
            tick = { GameEngine.getInstance()?.simulationTick?.toLong() ?: 0L },
            players = DiplomacyNative::players,
            income = DiplomacyNative::income,
            credits = DiplomacyNative::credits,
            defeated = DiplomacyNative::defeated,
            applyAlliance = DiplomacyNative::applyAlliance,
            applyEconomy = DiplomacyNative::applyEconomy,
            transferArea = DiplomacyNative::transferArea,
            setFrozen = DiplomacyNative::setFrozen,
            setSharedControl = DiplomacyNative::setSharedControl,
            applyVassalAlliance = DiplomacyNative::applyVassalAlliance,
            createAi = DiplomacyNative::createAi,
            initialAlliances = DiplomacyNative.nativeAlliances(),
            isAi = DiplomacyNative::isAi,
            sandbox = { game.state.sandbox },
            hasUnitsInArea = DiplomacyNative::hasUnitsInArea,
            powerEvaluator = DiplomacyNative::powerScore,
            powerEvaluatorAll = DiplomacyNative::powerScoresAll,
        )
        val grid = DiplomacyNative.newGrid()

        private var lastRevision = Long.MIN_VALUE
        private var lastGridHash = 0
        private var lastRulesPacts: List<PactChange>? = null
        private var lastRulesBlockPassage: Boolean? = null
        private var lastRulesGridHash = 0
        @Volatile
        private var territoryDirty = true
        private var nextPublishTick = 0L
        private var nextFallbackTerritoryTick = 0L
        private var nextTributeTick = 0L
        private var nextPowerTick = 0L
        private var nextAiTick = 0L
        private var nextTimerTick = 0L

        fun markTerritoryDirty() {
            territoryDirty = true
        }

        private fun isMapLensEnabled(team: Int): Boolean = mapLensByTeam[team] ?: true

        fun forgetPlayer(team: Int) {
            mapLensByTeam.remove(team)
            handoverOpen.remove(team)
            pageByTeam.remove(team)
        }

        fun rulesChanged() {
            session.updateRules(DiplomacyLobbyConfig.rules)
            publishNow(force = true)
        }

        fun onTeamSelectionChanged(teamId: Int) {
            val base = displayed.value ?: return
            publishSurfaceFor(teamId, base)
            publishBoards()
        }

        private fun teamName(id: Int): String = DiplomacyNative.team(id)?.name.orEmpty().ifBlank { "#$id" }.take(28)

        fun publishNow(force: Boolean = false) {
            val baseSnapshot = session.snapshot(localTeamId())
            val previousPacts = displayed.value?.pacts
            if (!force && baseSnapshot.revision == lastRevision && lastRevision != Long.MIN_VALUE) return
            lastRevision = baseSnapshot.revision
            displayed.value = baseSnapshot
            DiplomacyRelations.replace(baseSnapshot.pacts)
            if (previousPacts != null && previousPacts != baseSnapshot.pacts) {
                refreshTerritory(force = true)
            }
            publishAllSurfaces(baseSnapshot)
            val rulesDirty = lastRulesPacts != baseSnapshot.pacts ||
                lastRulesBlockPassage != baseSnapshot.rules.blockPassage ||
                lastRulesGridHash != lastGridHash
            if (rulesDirty) {
                lastRulesPacts = baseSnapshot.pacts
                lastRulesBlockPassage = baseSnapshot.rules.blockPassage
                lastRulesGridHash = lastGridHash
                publishAllOverlays(baseSnapshot)
                publishAllSyncedRules(baseSnapshot)
            }
            publishBoards()
        }

        private fun humanRecipients(): List<Int> {
            val ids = LinkedHashSet<Int>()
            val local = localTeamId()
            if (local >= 0) ids += local
            for (player in game.gameRoom.getPlayers()) {
                if (!DiplomacyNative.isAi(player.teamId)) ids += player.teamId
            }
            return ids.toList()
        }

        private fun publishAllSurfaces(baseSnapshot: DiplomacySnapshot) {
            val handle = synchronized(lock) { surfaceHandle } ?: return
            val recipients = humanRecipients()
            if (recipients.isEmpty()) return
            val snapshotsByViewer = session.snapshotsForViewers(recipients)
            val names = HashMap<Int, String>(baseSnapshot.players.size * 2)
            val colors = HashMap<Int, Int>(baseSnapshot.players.size * 2)
            for (id in baseSnapshot.players) {
                val team = DiplomacyNative.team(id)
                names[id] = team?.name?.takeIf { it.isNotBlank() } ?: "#$id"
                colors[id] = DiplomacyNative.teamColorArgb(id)
            }
            val sharedCtx = DiplomacySurfaceBuilder.prepareSharedContext(
                snapshot = baseSnapshot,
                names = names,
                colors = colors,
                defeated = DiplomacyNative::defeated,
                isAi = DiplomacyNative::isAi,
            )
            for (viewer in recipients) {
                val viewerSnap = snapshotsByViewer[viewer] ?: continue
                val sel = SelectionObserver.forTeam(viewer)
                val extUnitId = sel.primaryExternalUnitId.takeIf { it > 0L }
                val extTeam = extUnitId?.let { targetTeam(viewer, it) }
                val state = DiplomacySurfaceBuilder.buildWithContext(
                    ctx = sharedCtx,
                    snapshot = viewerSnap,
                    viewer = viewer,
                    selectedExternalUnitId = if (extTeam != null) extUnitId else null,
                    selectedExternalTeam = extTeam,
                    ownedSelectedCount = sel.ownedUnitCount,
                    hasHandoverAi = session.hasHandoverAi(viewer),
                    mapLensEnabled = isMapLensEnabled(viewer),
                )
                handle.publish(state, viewer)
            }
        }

        private fun publishSurfaceFor(viewer: Int, baseSnapshot: DiplomacySnapshot) {
            val handle = synchronized(lock) { surfaceHandle } ?: return
            val viewerSnapshot = session.snapshot(viewer)
            val names = HashMap<Int, String>(baseSnapshot.players.size)
            val colors = HashMap<Int, Int>(baseSnapshot.players.size)
            for (id in viewerSnapshot.players) {
                val team = DiplomacyNative.team(id)
                names[id] = team?.name?.takeIf { it.isNotBlank() } ?: "#$id"
                colors[id] = DiplomacyNative.teamColorArgb(id)
            }
            val sel = SelectionObserver.forTeam(viewer)
            val extUnitId = sel.primaryExternalUnitId.takeIf { it > 0L }
            val extTeam = extUnitId?.let { targetTeam(viewer, it) }
            val state = DiplomacySurfaceBuilder.build(
                snapshot = viewerSnapshot,
                viewer = viewer,
                names = names,
                colors = colors,
                defeated = DiplomacyNative::defeated,
                isAi = DiplomacyNative::isAi,
                selectedExternalUnitId = if (extTeam != null) extUnitId else null,
                selectedExternalTeam = extTeam,
                ownedSelectedCount = sel.ownedUnitCount,
                hasHandoverAi = session.hasHandoverAi(viewer),
                mapLensEnabled = isMapLensEnabled(viewer),
            )
            handle.publish(state, viewer)
        }

        private fun publishAllOverlays(baseSnapshot: DiplomacySnapshot) {
            val current = DiplomacyRuntime.grid.value ?: return
            TerritoryHighlights.publish(emptyList())
            val blocByTeam = DiplomacySurfaceBuilder.allianceBlocMap(baseSnapshot.players, baseSnapshot.pacts)
            val sharedLensCache = buildSharedLensOverlay(current, blocByTeam)
            val sharedPublicLayer = MapOverlayLayer(
                areas = sharedLensCache.tintAreas.take(4_096),
                borders = sharedLensCache.borders,
                minimapGrid = sharedLensCache.minimapGrid,
            )
            // Publish the shared alliance-lens layer once as public; players with lens ON and no
            // personal ceasefire no-build areas reuse this shared layer with zero per-viewer work!
            MapOverlays.publishForTeam(OVERLAY_ID, sharedPublicLayer, teamId = null)

            val ceasefireTeams = HashSet<Int>(baseSnapshot.pacts.size * 2)
            for (p in baseSnapshot.pacts) {
                if (p.level == PactLevel.NON_AGGRESSION) {
                    ceasefireTeams += p.left
                    ceasefireTeams += p.right
                }
            }
            for (viewer in humanRecipients()) {
                if (isMapLensEnabled(viewer) && viewer !in ceasefireTeams) {
                    MapOverlays.publishForTeam(OVERLAY_ID, null, viewer)
                } else {
                    publishOverlayFor(viewer, baseSnapshot, current, blocByTeam, sharedLensCache)
                }
            }
        }

        private fun buildSharedLensOverlay(
            current: TerritoryGrid,
            blocByTeam: Map<Int, Int>,
        ): SharedLensData = buildSharedLensOverlayData(current, blocByTeam, DiplomacyNative::teamColorArgb)

        private fun publishOverlayFor(
            viewer: Int,
            baseSnapshot: DiplomacySnapshot,
            current: TerritoryGrid,
            blocByTeam: Map<Int, Int>,
            sharedLens: SharedLensData?,
        ) {
            val cols = current.columns
            val rows = current.rows
            val owners = current.backingOwners
            val cellSize = current.cellSize
            val blockedOwner = BooleanArray(256)
            var anyBlocked = false
            for (encoded in 1..255) {
                val owner = encoded - 1
                if (owner != viewer && DiplomacyRelations.ceaseFire(viewer, owner)) {
                    blockedOwner[encoded] = true
                    anyBlocked = true
                }
            }

            val areas = ArrayList<WorldAreaOverlay>(64)
            if (anyBlocked) {
                for (row in 0 until rows) {
                    val rowBase = row * cols
                    val top = row * cellSize
                    val bottom = top + cellSize
                    var col = 0
                    while (col < cols) {
                        if (!blockedOwner[owners[rowBase + col].toInt() and 0xFF]) {
                            col++
                            continue
                        }
                        val startCol = col
                        col++
                        while (col < cols && blockedOwner[owners[rowBase + col].toInt() and 0xFF]) col++
                        areas += WorldAreaOverlay(startCol * cellSize, top, col * cellSize, bottom, 0xffffd400.toInt(), alpha = 0.22f, onlyWhenPlacing = true)
                    }
                }
            }

            val lensOn = isMapLensEnabled(viewer)
            if (lensOn && areas.isEmpty()) {
                // Identical to the public shared alliance-lens layer; clear private override.
                MapOverlays.publishForTeam(OVERLAY_ID, null, viewer)
                return
            }

            val lens = if (lensOn) sharedLens ?: buildSharedLensOverlay(current, blocByTeam) else null
            if (lens != null) {
                val remaining = (4_096 - areas.size).coerceAtLeast(0)
                if (remaining > 0) areas.addAll(lens.tintAreas.take(remaining))
            }

            fun blocOf(owner: Int): Int = if (owner < 0) -1 else (blocByTeam[owner] ?: owner)
            val borders = if (lens != null) {
                lens.borders
            } else if (!anyBlocked) {
                emptyList()
            } else {
                DiplomacyNative.extractBorderSegments(
                    grid = current,
                    includeOwner = { it in 0..254 && blockedOwner[it + 1] },
                    colorForGroup = { bloc -> (DiplomacyNative.teamColorArgb(bloc) and 0x00FFFFFF) or 0xDD000000.toInt() },
                    groupOf = ::blocOf,
                    onlyWhenPlacing = !baseSnapshot.rules.blockPassage,
                )
            }

            MapOverlays.publishForTeam(
                OVERLAY_ID,
                MapOverlayLayer(
                    areas = areas.take(4_096),
                    borders = borders,
                    minimapGrid = lens?.minimapGrid,
                ),
                viewer,
            )
        }

        private fun publishAllSyncedRules(baseSnapshot: DiplomacySnapshot) {
            val ceasefirePairs = ArrayList<Pair<Int, Int>>()
            val teamsWithCeasefire = HashSet<Int>()
            for (p in baseSnapshot.pacts) {
                if (p.level == PactLevel.NON_AGGRESSION) {
                    ceasefirePairs += p.left to p.right
                    teamsWithCeasefire += p.left
                    teamsWithCeasefire += p.right
                }
            }
            val current = DiplomacyRuntime.grid.value
            val blockPassage = baseSnapshot.rules.blockPassage
            val gridsByTeam = HashMap<Int, SyncedAreaGrid?>(teamsWithCeasefire.size * 2)
            if (current != null && teamsWithCeasefire.isNotEmpty()) {
                val owners = current.backingOwners
                val total = owners.size
                val blockedOwner = BooleanArray(256)
                for (teamId in teamsWithCeasefire) {
                    blockedOwner.fill(false)
                    for (encoded in 1..255) {
                        val owner = encoded - 1
                        if (owner != teamId && DiplomacyRelations.ceaseFire(teamId, owner)) {
                            blockedOwner[encoded] = true
                        }
                    }
                    val mask = ByteArray(total)
                    var anyBlocked = false
                    for (i in 0 until total) {
                        if (blockedOwner[owners[i].toInt() and 0xFF]) {
                            mask[i] = 1
                            anyBlocked = true
                        }
                    }
                    if (anyBlocked) {
                        gridsByTeam[teamId] = SyncedAreaGrid(current.cellSize, current.columns, current.rows, mask, blockPassage)
                    }
                }
            }
            SyncedRoomRules.publishBatch(ceasefirePairs, gridsByTeam)
        }

        private fun publishBoards() {
            val actions = synchronized(lock) { feature } ?: return
            val players = game.gameRoom.getPlayers()
            val names = players.associate { it.teamId to (it.name ?: "#${it.teamId}") }
            val snapshotsByViewer = session.snapshotsForViewers(players.map { it.teamId })
            for (player in players) {
                val id = player.teamId
                val snapshot = snapshotsByViewer[id] ?: continue
                val sel = SelectionObserver.forTeam(id)
                val extUnitId = sel.primaryExternalUnitId.takeIf { it > 0L }
                val extTeam = extUnitId?.let { targetTeam(id, it) }
                val allowed = if (extTeam != null) diplomacyOffers(id, listOf(extTeam)) else emptyMap()
                actions.publish(
                    diplomacyBoard(
                        snapshot, id, names, extTeam, allowed,
                        pageByTeam[id] ?: 0, id in handoverOpen, DiplomacyNative::defeated,
                        session.hasHandoverAi(id), if (extTeam != null) extUnitId else null,
                    ),
                    player,
                )
            }
        }

        private fun targetTeam(actor: Int, id: Long): Int? {
            if (id <= 0L) return null
            val viewer = DiplomacyNative.team(actor) ?: return null
            val unit = GameObject.getUnitFromId(id, true) ?: return null
            val team = unit.team ?: return null
            return team.teamId.takeIf { !unit.dead && team !== viewer && it >= 0 && !team.isSpectator() && unit.isVisibleToTeam(viewer) }
        }

        private fun formatChatMessage(key: String, status: String, peer: String): Triple<String, String, Int> {
            val messages = Rwml.get().ui().messages()
            val title = messages.text("rwpp.diplomacy.hud.actions")
            val subject = messages.text(key)
            val state = messages.text("rwpp.diplomacy.status.$status")
            val color = when (status) {
                "failed", "declined" -> 0xffff8994
                "pending", "incoming" -> 0xffffd76f
                "accepted" -> 0xff90f0a6
                else -> when (key.substringAfterLast('.')) {
                    "war", "warNotice" -> 0xffff8994
                    "focus", "focusTarget" -> 0xffff9f68
                    "freeze" -> 0xffa3d8ff
                    "unfreeze" -> 0xffffcc88
                    "transferArea", "handoverAi", "territory" -> 0xff8dbbff
                    "sharedControl" -> 0xff82eaff
                    "economy", "tribute" -> 0xffb9ee78
                    else -> 0xffe3eefb
                }
            }.toInt()
            val body = if (peer.isBlank()) "$subject: $state" else "$subject: $state · $peer"
            return Triple(title, body, color)
        }

        private fun record(team: Int, other: Int, key: String, status: String) {
            val recipient = DiplomacyNative.team(team)?.takeUnless { DiplomacyNative.isAi(team) } ?: return
            val peer = DiplomacyNative.team(other)?.name.orEmpty().take(48)
            val (title, body, color) = formatChatMessage(key, status, peer)
            game.gameRoom.sendMessageToPlayer(recipient, title, body, color)
        }

        private fun broadcastChat(key: String, status: String, label: String) {
            val (title, body, color) = formatChatMessage(key, status, label)
            val room = game.gameRoom
            val delivered = HashSet<Int>()
            for (player in room.getPlayers()) {
                if (DiplomacyNative.isAi(player.teamId)) continue
                room.sendMessageToPlayer(player, title, body, color)
                delivered += player.teamId
            }
            val local = room.localPlayer
            if (local == null || local.teamId !in delivered) {
                room.sendMessageToPlayer(null, title, body, color)
            }
        }

        private fun propose(actor: Int, target: Int, kind: OfferKind, amount: Int = 0, rect: WorldRect? = null): Result<Unit> {
            var status = "pending"
            return session.propose(actor, target, kind, amount, rect) { accepted ->
                status = if (accepted) "accepted" else "declined"
            }.map {
                record(actor, target, kind.localizationKey(), status)
                if (status == "pending") record(target, actor, kind.localizationKey(), "incoming")
            }
        }

        private fun resolve(actor: Int, offerId: Long, accept: Boolean): Result<Unit> {
            val offer = session.allOffers().firstOrNull { it.id == offerId && it.to == actor }
                ?: return Result.failure(IllegalArgumentException("No such offer."))
            val result = if (accept) session.accept(offerId, actor) else runCatching { check(session.reject(offerId, actor)) }
            return result.onSuccess {
                val status = if (accept) "accepted" else "declined"
                record(actor, offer.from, offer.kind.localizationKey(), status)
                record(offer.from, actor, offer.kind.localizationKey(), status)
            }
        }

        private fun complete(actor: Int, target: Int, key: String, result: Result<*>): Result<Unit> = result.map {
            record(actor, target, "rwpp.diplomacy.action.$key", "completed")
            if (target >= 0 && !DiplomacyNative.isAi(target)) record(target, actor, "rwpp.diplomacy.action.$key", "completed")
        }

        private fun declareWarWithNotice(actor: Int, target: Int): Result<Unit> = session.declareWar(actor, target).map { immediate ->
            if (immediate) {
                broadcastChat("rwpp.diplomacy.action.war", "completed", "${teamName(actor)} → ${teamName(target)}")
            } else {
                broadcastChat(
                    "rwpp.diplomacy.action.warNotice",
                    "pending",
                    "${teamName(actor)} → ${teamName(target)} (${session.rules.warNoticeSeconds}s)",
                )
            }
        }

        /** Handles actions originating from local host UI or remote guests via [ExtensionSurfaces]. */
        fun onSurfaceAction(actor: Int, action: String) {
            if (action == "toggle_lens") {
                mapLensByTeam[actor] = !isMapLensEnabled(actor)
                val base = displayed.value ?: return
                val current = DiplomacyRuntime.grid.value
                if (current != null) {
                    val blocByTeam = DiplomacySurfaceBuilder.allianceBlocMap(base.players, base.pacts)
                    publishOverlayFor(actor, base, current, blocByTeam, sharedLens = null)
                }
                publishSurfaceFor(actor, base)
                return
            }
            val parts = action.split('_')
            val head = parts.firstOrNull() ?: return
            val target = parts.getOrNull(1)?.toIntOrNull() ?: -1
            val offerId = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            val result = when (head) {
                "accept", "reject" -> resolve(actor, offerId, head == "accept")
                "ally" -> propose(actor, target, OfferKind.ALLIANCE)
                "na" -> propose(actor, target, OfferKind.NON_AGGRESSION)
                "vassal" -> propose(actor, target, OfferKind.VASSALAGE, 25)
                "econ10" -> complete(actor, target, "economy", session.sendCredits(actor, target, 10))
                "econ25" -> complete(actor, target, "economy", session.sendCredits(actor, target, 25))
                "shared" -> propose(actor, target, OfferKind.SHARED_CONTROL)
                "war" -> declareWarWithNotice(actor, target)
                "freeze", "unfreeze" -> complete(actor, target, head, session.setFrozen(actor, target, head == "freeze"))
                "focus" -> session.setFocusTarget(actor, target).map {
                    broadcastChat("rwpp.diplomacy.action.focusTarget", "completed", "${teamName(actor)} → ${teamName(target)}")
                }
                "unfocus" -> session.setFocusTarget(actor, -1)
                "transfer" -> {
                    val area = boxedSelection(actor)
                    when {
                        area == null -> Result.failure(MissingSelection())
                        DiplomacyNative.defeated(target) && session.lordOf(target) != actor ->
                            propose(actor, target, OfferKind.TERRITORY_TRANSFER, 25, area)
                        else -> complete(actor, target, "transferArea", session.transferArea(actor, target, area))
                    }
                }
                "ai" -> {
                    val area = boxedSelection(actor)
                    if (area == null) Result.failure(MissingSelection())
                    else session.transferAreaToNewAi(actor, area).map {
                        record(actor, it, "rwpp.diplomacy.action.handoverAi", "completed")
                    }
                }
                else -> return
            }
            result.onFailure {
                record(actor, target, "rwpp.diplomacy.status.operation", if (it is MissingSelection) "selectUnits" else "failed")
                log.info("Diplomacy surface action $action rejected for team $actor: ${it.message}")
            }
            publishNow(force = true)
        }

        /** Legacy board action handler retained for older RWPP clients. */
        fun onBoardAction(player: Team, action: String) {
            val actor = player.teamId
            val parts = action.split('_')
            val head = parts.firstOrNull()
            val target = parts.getOrNull(1)?.toIntOrNull() ?: -1
            if (head == "handover" || head == "diplomacy") {
                pageByTeam.remove(actor)
                if (head == "handover") handoverOpen += actor else handoverOpen -= actor
                publishNow(force = true)
                return
            }
            if (head == "page") {
                if (target >= 0) pageByTeam[actor] = target else pageByTeam.remove(actor)
                publishNow(force = true)
                return
            }
            val normalized = if (head == "econ") "econ10_$target" else "${head}_$target"
            onSurfaceAction(actor, normalized)
        }

        private class MissingSelection : IllegalArgumentException("No selected units")

        private fun boxedSelection(actor: Int): WorldRect? {
            val sel = SelectionObserver.forTeam(actor)
            if (sel.hasOwnedBounds) {
                return WorldRect(sel.ownedLeft, sel.ownedTop, sel.ownedRight, sel.ownedBottom)
            }
            if (actor != localTeamId()) return null
            val engine = GameEngine.getInstance() ?: return null
            val selected = engine.interfaceEngine?.selectedUnits ?: return null
            var left = Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (index in 0 until selected.size) {
                val unit = selected[index] as? NativeUnit ?: continue
                if (unit.dead || unit.team?.teamId != actor) continue
                left = minOf(left, unit.x)
                top = minOf(top, unit.y)
                right = maxOf(right, unit.x)
                bottom = maxOf(bottom, unit.y)
            }
            if (left > right || top > bottom) return null
            return WorldRect(left - 32f, top - 32f, right + 32f, bottom + 32f)
        }

        private fun diplomacyOffers(viewer: Int, ids: List<Int>): Map<Int, Set<OfferKind>> =
            ids.associateWith { other ->
                if (other == viewer) emptySet() else OfferKind.entries.filterTo(LinkedHashSet()) {
                    (it == OfferKind.NON_AGGRESSION || it == OfferKind.ALLIANCE || it == OfferKind.VASSALAGE) &&
                        session.offerAllowed(viewer, other, it)
                }
            }

        fun isFrozen(team: Int): Boolean = session.isFrozen(team)

        fun blocksCommand(command: CommandControllerCommand): Boolean =
            command.team?.let { isFrozen(it.teamId) } == true || command.player?.let { isFrozen(it.teamId) } == true

        fun tickPeriodic() {
            val engine = GameEngine.getInstance() ?: return
            val tick = engine.simulationTick.toLong()
            if (tick >= nextTimerTick) {
                nextTimerTick = tick + 20L
                val startedWars = session.tickTimers()
                for ((a, b) in startedWars) {
                    broadcastChat("rwpp.diplomacy.action.war", "completed", "${teamName(a)} ↔ ${teamName(b)}")
                }
                if (startedWars.isNotEmpty() || session.snapshot(localTeamId()).warNotices.isNotEmpty()) {
                    publishNow(force = true)
                }
            }
            if (tick >= nextPowerTick) {
                nextPowerTick = tick + 300L
                if (session.refreshPowerScores()) publishNow(force = true)
            }
            if (tick >= nextTributeTick) {
                nextTributeTick = tick + 600L
                if (session.collectVassalTributes() > 0) publishNow(force = true)
            }
            if (tick >= nextAiTick) {
                nextAiTick = tick + 600L
                val aiOffers = session.tickAiDiplomacy()
                for (offer in aiOffers) {
                    if (!DiplomacyNative.isAi(offer.to)) {
                        record(offer.to, offer.from, offer.kind.localizationKey(), "incoming")
                    }
                }
                if (aiOffers.isNotEmpty()) publishNow(force = true)
            }
        }

        fun refreshTerritory(force: Boolean = false) {
            val engine = GameEngine.getInstance() ?: return
            val tick = engine.simulationTick.toLong()
            if (!force) {
                if (tick < nextPublishTick) return
                if (!territoryDirty && tick < nextFallbackTerritoryTick) return
            }
            territoryDirty = false
            nextPublishTick = tick + 45L
            nextFallbackTerritoryTick = tick + 600L
            DiplomacyNative.rebuildTerritory(grid) { team -> session.groupIdOf(team) ?: team }
            val hash = grid.backingOwners.contentHashCode()
            if (!force && hash == lastGridHash) return
            lastGridHash = hash
            DiplomacyRuntime.grid.value = grid.copy()
            val base = displayed.value ?: return
            publishAllOverlays(base)
            publishAllSyncedRules(base)
        }
    }

    internal fun localTeamId(): Int = GameEngine.getInstance()?.playerTeam?.teamId ?: 0
}

internal class SharedLensData(
    val tintAreas: List<WorldAreaOverlay>,
    val borders: List<WorldBorderSegment>,
    val minimapGrid: MinimapGridOverlay,
)

internal fun buildSharedLensOverlayData(
    current: TerritoryGrid,
    blocByTeam: Map<Int, Int>,
    colorForBloc: (Int) -> Int,
): SharedLensData {
    val cols = current.columns
    val rows = current.rows
    val owners = current.backingOwners
    val cellSize = current.cellSize

    // Lazily resolve only encoded team IDs actually present in the territory grid so we
    // never probe out-of-range Team slots (which would trigger GameEngine.logWarningWithStack).
    val ownerToBloc = IntArray(256) { -2 }
    ownerToBloc[0] = -1
    val ownerToRgb = IntArray(256)
    val ownerToMinimapArgb = IntArray(256)
    val blocColorCache = HashMap<Int, Int>(8)
    fun cachedBlocColor(bloc: Int): Int = blocColorCache.getOrPut(bloc) { colorForBloc(bloc) }
    fun resolveBloc(enc: Int): Int {
        val cached = ownerToBloc[enc]
        if (cached != -2) return cached
        val owner = enc - 1
        val bloc = blocByTeam[owner] ?: owner
        val rgb = cachedBlocColor(bloc)
        ownerToBloc[enc] = bloc
        ownerToRgb[enc] = rgb
        ownerToMinimapArgb[enc] = (rgb and 0x00FFFFFF) or 0x58000000
        return bloc
    }

    // Build minimap pixel array + 2D-merged world tint rectangles (collapses ~3,000 row strips into ~150-300 rects).
    class ActiveStrip(val startCol: Int, val endCol: Int, val bloc: Int, val colorRgb: Int, val topRow: Int, var bottomRow: Int)
    val colors = IntArray(cols * rows)
    val completed = ArrayList<WorldAreaOverlay>(256)
    var prevActive = HashMap<Long, ActiveStrip>(64)
    var nextActive = HashMap<Long, ActiveStrip>(64)
    fun stripKey(startCol: Int, endCol: Int, bloc: Int): Long =
        ((bloc.toLong() and 0xFFFFFL) shl 40) or ((startCol.toLong() and 0xFFFFFL) shl 20) or (endCol.toLong() and 0xFFFFFL)

    for (row in 0 until rows) {
        val rowBase = row * cols
        nextActive.clear()
        var col = 0
        while (col < cols) {
            val enc = owners[rowBase + col].toInt() and 0xFF
            val bloc = if (enc == 0) -1 else resolveBloc(enc)
            if (bloc < 0) {
                col++
                continue
            }
            val rgb = ownerToRgb[enc]
            val mmArgb = ownerToMinimapArgb[enc]
            val startCol = col
            colors[rowBase + col] = mmArgb
            col++
            while (col < cols) {
                val nextEnc = owners[rowBase + col].toInt() and 0xFF
                val nextBloc = if (nextEnc == 0) -1 else resolveBloc(nextEnc)
                if (nextBloc != bloc) break
                colors[rowBase + col] = mmArgb
                col++
            }
            val key = stripKey(startCol, col, bloc)
            val existing = prevActive.remove(key)
            if (existing != null) {
                existing.bottomRow = row + 1
                nextActive[key] = existing
            } else {
                nextActive[key] = ActiveStrip(startCol, col, bloc, rgb, row, row + 1)
            }
        }
        for (finished in prevActive.values) {
            if (completed.size < 2_048) {
                completed += WorldAreaOverlay(
                    finished.startCol * cellSize,
                    finished.topRow * cellSize,
                    finished.endCol * cellSize,
                    finished.bottomRow * cellSize,
                    finished.colorRgb,
                    alpha = 0.08f,
                    onlyWhenPlacing = false,
                )
            }
        }
        val swap = prevActive
        prevActive = nextActive
        nextActive = swap
    }
    for (finished in prevActive.values) {
        if (completed.size < 2_048) {
            completed += WorldAreaOverlay(
                finished.startCol * cellSize,
                finished.topRow * cellSize,
                finished.endCol * cellSize,
                finished.bottomRow * cellSize,
                finished.colorRgb,
                alpha = 0.08f,
                onlyWhenPlacing = false,
            )
        }
    }

    fun blocOf(owner: Int): Int = if (owner < 0) -1 else (blocByTeam[owner] ?: owner)
    val borders = DiplomacyNative.extractBorderSegments(
        grid = current,
        includeOwner = { it >= 0 },
        colorForGroup = { bloc -> (cachedBlocColor(bloc) and 0x00FFFFFF) or 0xDD000000.toInt() },
        groupOf = ::blocOf,
        onlyWhenPlacing = false,
    )

    val minimapGrid = MinimapGridOverlay(cellSize, cols, rows, colors, worldAlpha = 0f)
    return SharedLensData(completed, borders, minimapGrid)
}

/** Legacy board builder kept compatible for fallback clients and unit tests. */
internal fun diplomacyBoard(
    snapshot: DiplomacySnapshot,
    viewer: Int,
    names: Map<Int, String> = emptyMap(),
    selected: Int? = null,
    allowed: Map<Int, Set<OfferKind>> = emptyMap(),
    page: Int = 0,
    handover: Boolean = false,
    defeated: (Int) -> Boolean = { false },
    hasHandoverAi: Boolean = false,
    selectedUnit: Long? = null,
): RoomFeatureBoard {
    fun name(id: Int) = (names[id]?.takeIf { it.isNotBlank() } ?: "#$id").take(28)
    fun action(id: String, fallback: String, key: String?) = RoomFeatureAction(id, fallback, key)
    fun levelOf(other: Int) = snapshot.pacts.firstOrNull {
        (it.left == viewer && it.right == other) || (it.left == other && it.right == viewer)
    }?.level ?: PactLevel.WAR
    if (viewer in snapshot.frozenTeams) return RoomFeatureBoard("DIPLOMACY", noticeKey = "rwpp.diplomacy.notice.frozen")

    if (handover) {
        val recipients = snapshot.players.filter { it != viewer && (levelOf(it) == PactLevel.ALLIANCE || defeated(it)) }.sorted()
        val pageSize = 4
        val lastPage = ((recipients.size - 1) / pageSize).coerceAtLeast(0)
        val currentPage = page.coerceIn(0, lastPage)
        val actions = buildList {
            for (recipient in recipients.drop(currentPage * pageSize).take(pageSize)) {
                add(action("transfer_$recipient", name(recipient), null))
            }
            if (currentPage > 0) add(action("page_${currentPage - 1}", "◀", null))
            if (currentPage < lastPage) add(action("page_${currentPage + 1}", "▶", null))
            add(
                if (hasHandoverAi) action("ai_0", "Hand over to assigned AI", "rwpp.diplomacy.action.handoverAi")
                else action("ai_0", "Hand over to new AI", "rwpp.diplomacy.action.newAi"),
            )
            add(action("diplomacy", "Back", "rwpp.diplomacy.action.back"))
        }
        return RoomFeatureBoard(
            title = "AREA HANDOVER",
            notice = "Select your units or buildings on the map, then choose a recipient. Defeated players must accept.",
            noticeKey = "rwpp.diplomacy.notice.handover",
            actions = actions,
        )
    }

    val actions = ArrayList<RoomFeatureAction>()
    val incoming = snapshot.offers.filter { it.to == viewer }.take(2)
    for (offer in incoming) {
        actions += action("accept_${offer.id}", "Accept", "rwpp.diplomacy.action.accept")
        actions += action("reject_${offer.id}", "Reject", "rwpp.diplomacy.action.reject")
    }
    val target = selected?.takeIf { it != viewer && it in snapshot.players }
    if (target == null) {
        if (viewer !in snapshot.frozenTeams && snapshot.vassalages.none { it.vassal == viewer }) {
            actions += action("handover", "Area handover", "rwpp.diplomacy.action.transferArea")
        }
    } else {
        val level = levelOf(target)
        val targetVassalage = snapshot.vassalages.firstOrNull {
            (it.lord == viewer && it.vassal == target) || (it.vassal == viewer && it.lord == target)
        }
        if (targetVassalage?.lord == viewer && targetVassalage.vassal == target) {
            val head = if (targetVassalage.frozen) "unfreeze" else "freeze"
            actions += action("${head}_$target", if (targetVassalage.frozen) "Unfreeze vassal" else "Freeze vassal", "rwpp.diplomacy.action.$head")
        }
        val offers = allowed[target] ?: emptySet()
        val isVassalOfViewer = targetVassalage?.lord == viewer
        val viewerIsVassal = snapshot.vassalages.any { it.vassal == viewer }
        val caps = snapshot.capabilities
        if (viewerIsVassal) {
            return RoomFeatureBoard(
                "DIPLOMACY // ${name(target)}",
                rows = listOf(
                    RoomFeatureRow(
                        selectedUnit.toString(),
                        name(target),
                        valueKey = if (targetVassalage?.lord == target) "rwpp.diplomacy.row.lord" else level.localizationKey(),
                    ),
                ),
                actions = actions.take(8),
            )
        }
        when (level) {
            PactLevel.WAR -> {
                if (OfferKind.NON_AGGRESSION in offers) actions += action("na_$target", "Propose ceasefire", "rwpp.diplomacy.action.ceasefire")
                if (OfferKind.ALLIANCE in offers) actions += action("ally_$target", "Propose alliance", "rwpp.diplomacy.action.alliance")
                if (OfferKind.VASSALAGE in offers) actions += action("vassal_$target", "Request vassalage", "rwpp.diplomacy.action.vassalage")
            }
            PactLevel.NON_AGGRESSION -> {
                if (OfferKind.ALLIANCE in offers) actions += action("ally_$target", "Propose alliance", "rwpp.diplomacy.action.alliance")
                if (OfferKind.VASSALAGE in offers) actions += action("vassal_$target", "Request vassalage", "rwpp.diplomacy.action.vassalage")
                if (caps.canDeclareWar) actions += action("war_$target", "Declare war", "rwpp.diplomacy.action.war")
            }
            PactLevel.ALLIANCE -> {
                if (caps.canTransferEconomy) actions += action("econ_$target", "Send credits", "rwpp.diplomacy.action.economy")
                if (!isVassalOfViewer) actions += action("shared_$target", "Share control", "rwpp.diplomacy.action.sharedControl")
                if (caps.canDeclareWar && snapshot.rules.allianceDissolveEnabled) actions += action("war_$target", "Declare war", "rwpp.diplomacy.action.war")
            }
        }
    }
    return RoomFeatureBoard(
        title = if (target == null) "DIPLOMACY" else "DIPLOMACY // ${name(target)}",
        rows = if (target == null) emptyList() else listOf(
            RoomFeatureRow(
                selectedUnit.toString(),
                name(target),
                valueKey = if (snapshot.vassalages.any { it.lord == viewer && it.vassal == target }) "rwpp.diplomacy.row.vassal" else levelOf(target).localizationKey(),
            ),
        ),
        actions = actions.take(8).map {
            if (target != null && !it.id.startsWith("accept_") && !it.id.startsWith("reject_")) it.copy(id = "${it.id}_$selectedUnit") else it
        },
    )
}

internal fun PactLevel.localizationKey(): String = when (this) {
    PactLevel.WAR -> "rwpp.diplomacy.pact.war"
    PactLevel.NON_AGGRESSION -> "rwpp.diplomacy.pact.nonAggression"
    PactLevel.ALLIANCE -> "rwpp.diplomacy.pact.alliance"
}

internal fun OfferKind.localizationKey(): String = when (this) {
    OfferKind.NON_AGGRESSION -> "rwpp.diplomacy.offer.nonAggression"
    OfferKind.ALLIANCE -> "rwpp.diplomacy.offer.alliance"
    OfferKind.VASSALAGE -> "rwpp.diplomacy.offer.vassalage"
    OfferKind.ECONOMY_TRANSFER -> "rwpp.diplomacy.offer.economy"
    OfferKind.SHARED_CONTROL -> "rwpp.diplomacy.offer.sharedControl"
    OfferKind.TERRITORY_TRANSFER -> "rwpp.diplomacy.offer.territory"
}

internal fun encodeGrid(grid: TerritoryGrid): ByteArray {
    val owners = grid.rawOwners()
    val out = ByteArray(12 + owners.size)
    var index = 0
    fun putInt(value: Int) {
        out[index++] = (value ushr 24).toByte()
        out[index++] = (value ushr 16).toByte()
        out[index++] = (value ushr 8).toByte()
        out[index++] = value.toByte()
    }
    putInt(grid.cellSize.toRawBits())
    putInt(grid.columns)
    putInt(grid.rows)
    owners.copyInto(out, index)
    return out
}

internal fun decodeGrid(bytes: ByteArray): TerritoryGrid {
    require(bytes.size >= 12) { "Truncated territory grid" }
    var index = 0
    fun readInt(): Int {
        require(index + 4 <= bytes.size) { "Truncated territory grid" }
        var value = 0
        repeat(4) { value = (value shl 8) or (bytes[index++].toInt() and 0xFF) }
        return value
    }
    val cellSize = Float.fromBits(readInt())
    val columns = readInt()
    val rows = readInt()
    require(columns in 1..4_096 && rows in 1..4_096) { "Invalid territory grid size" }
    require(bytes.size - 12 == columns * rows) { "Territory grid payload size mismatch" }
    return TerritoryGrid.decode(cellSize, columns, rows, bytes.copyOfRange(12, bytes.size))
}

/** Host-side simulation hooks active during a diplomacy match. */
internal object DiplomacyHooks {
    fun install(owner: EventOwner) {
        GlobalEventChannel.filter(SimulationBeforeTickEvent::class).subscribeAlways(owner) { event ->
            val host = DiplomacyRuntime.hostOrNull() ?: return@subscribeAlways
            val engine = event.engine
            if (engine.networkEngine.networked && !engine.networkEngine.isServer) return@subscribeAlways
            if (!engine.networkEngine.networked && host.session.hasFrozenTeams()) {
                engine.commandController.localPendingCommands.removeAll { it is CommandControllerCommand && host.blocksCommand(it) }
            }
            host.refreshTerritory()
            host.tickPeriodic()
        }
        GlobalEventChannel.filter(UnitDiedEvent::class).subscribeAlways(owner) { event ->
            if (!event.unit.isPlaceholder && event.unit.isBuilding()) DiplomacyRuntime.hostOrNull()?.markTerritoryDirty()
        }
        GlobalEventChannel.filter(UnitConstructionCompletedEvent::class).subscribeAlways(owner) { event ->
            if (!event.unit.isPlaceholder && event.unit.isBuilding()) DiplomacyRuntime.hostOrNull()?.markTerritoryDirty()
        }
        GlobalEventChannel.filter(UnitRemovedEvent::class).subscribeAlways(owner) { event ->
            if (!event.unit.isPlaceholder && event.unit.isBuilding()) DiplomacyRuntime.hostOrNull()?.markTerritoryDirty()
        }
        GlobalEventChannel.filter(UnitTeamChangedEvent::class).subscribeAlways(owner) { event ->
            if (!event.unit.isPlaceholder && event.unit.isBuilding()) DiplomacyRuntime.hostOrNull()?.markTerritoryDirty()
        }
        GlobalEventChannel.filter(CommandQueueEvent::class).subscribeAlways(owner) { event ->
            val host = DiplomacyRuntime.hostOrNull() ?: return@subscribeAlways
            if (host.blocksCommand(event.command)) {
                event.cancel()
                return@subscribeAlways
            }
        }
    }
}
