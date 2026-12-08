/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.CommandQueueEvent
import io.github.rwpp.api.event.events.GameLoadedEvent
import io.github.rwpp.api.event.events.SimulationBeforeTickEvent
import io.github.rwpp.api.event.events.UnitConstructionCompletedEvent
import io.github.rwpp.api.event.events.UnitDiedEvent
import io.github.rwpp.api.event.events.UnitRemovedEvent
import io.github.rwpp.api.event.events.UnitTeamChangedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.mode.RoomFeatureBoard
import io.github.rwpp.api.game.rules.NativeDiplomacyRules
import io.github.rwpp.api.game.mode.RoomFeatureKey
import io.github.rwpp.api.game.mode.RoomFeatureRow
import io.github.rwpp.api.game.mode.RoomFeatureAction
import io.github.rwpp.api.logging.logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.max

private val log = logger()

/**
 * One match's diplomacy endpoint. The host owns [DiplomacyRuntime.Host]; every peer owns
 * [DiplomacyRuntime.Client] and the same read-only session snapshot. The client never trusts its
 * own role id: the host derives the actor from the connection that delivered the request.
 */
internal object DiplomacyRuntime {
    private val lock = Any()
    private var host: Host? = null
    private var client: Client? = null

    /** Latest snapshot displayed by the local UI. Empty until the host published one. */
    private val displayed = MutableStateFlow<DiplomacySnapshot?>(null)
    val snapshot: StateFlow<DiplomacySnapshot?> = displayed.asStateFlow()

    /** Last territory grid received from the host; null outside a diplomacy match. */
    private val grid = MutableStateFlow<TerritoryGrid?>(null)
    val territory: StateFlow<TerritoryGrid?> = grid.asStateFlow()

    val boardKey = RoomFeatureKey("rwpp:diplomacy-panel")

    fun publish(snapshot: DiplomacySnapshot?) {
        displayed.value = snapshot
        if (snapshot == null) DiplomacyRelations.clear()
        else DiplomacyRelations.replace(snapshot.pacts)
        if (snapshot != null) publishHighlights(viewer = null)
        syncNativeRules()
    }

    private var areaRegistration: AutoCloseable? = null

    /**
     * Installs the native ceasefire/placement predicates only while a diplomacy match exists.
     * The patches themselves live in the API archive; clearing the hooks restores vanilla rules.
     */
    private fun syncNativeRules() {
        val active = hostOrNull() != null || clientOrNull() != null
        if (!active) {
            NativeDiplomacyRules.clear()
            areaRegistration?.close()
            areaRegistration = null
            return
        }
        NativeDiplomacyRules.ceasefire = DiplomacyRelations::ceaseFire
        if (areaRegistration == null) areaRegistration = io.github.rwpp.api.game.rules.AreaRestrictions.register(
            object : io.github.rwpp.api.game.rules.AreaRestrictions.Policy {
                override fun blocksBuilding(team: Int, left: Float, top: Float, right: Float, bottom: Float): Boolean =
                    grid.value?.blocksPlacement(WorldRect(left, top, right, bottom), blocksFor(team)) == true

                override fun blocksMovement(team: Int, fromX: Float, fromY: Float, toX: Float, toY: Float): Boolean =
                    grid.value?.blocksMovement(fromX, fromY, toX, toY, blocksFor(team)) == true
            },
        )
    }

    fun publishTerritory(value: TerritoryGrid?) {
        grid.value = value
    }

    private var feature: io.github.rwpp.api.game.mode.HostedRoomFeature? = null

    fun setHost(value: Host?) = synchronized(lock) {
        host = value
        syncNativeRules()
        io.github.rwpp.api.extension.DiplomacySelection.report = value?.let { endpoint -> { unit ->
            io.github.rwpp.api.coroutines.GameScope.launch {
                if (hostOrNull() === endpoint) endpoint.selectUnit(localTeamId(), unit?.id ?: 0L)
            }
        } }
    }

    fun setFeature(actions: io.github.rwpp.api.game.mode.HostedRoomFeature?) = synchronized(lock) { feature = actions }

    fun endMatch() {
        val previous = synchronized(lock) {
            val old = host
            host = null
            client = null
            old
        }
        io.github.rwpp.api.extension.DiplomacySelection.report = null
        publish(null)
        publishTerritory(null)
        io.github.rwpp.api.extension.TerritoryHighlights.clear()
        previous?.let { DiplomacyNative.restoreMatchState() }
    }

    fun setClient(value: Client?) = synchronized(lock) {
        client = value
        syncNativeRules()
        io.github.rwpp.api.extension.DiplomacySelection.report = value?.let { _ -> { unit ->
            DiplomacyProtocol.request(DiplomacyCodec.encodeRequest(DiplomacyRequest(DiplomacyOp.SELECT_UNIT, 0, 0, 0, unit?.id ?: 0L, null)))
        } }
    }

    fun hostOrNull(): Host? = synchronized(lock) { host }

    fun clientOrNull(): Client? = synchronized(lock) { client }

    fun isHost(): Boolean = synchronized(lock) { host != null }

    /** Both endpoints expose the same map for UI checks. */
    fun hostGrid(): TerritoryGrid? = hostOrNull()?.grid

    /** Ceasefire predicate used by build and movement checks on every peer. */
    fun blocksFor(viewer: Int): (Int) -> Boolean = { owner ->
        owner >= 0 && owner != viewer && DiplomacyRelations.ceaseFire(viewer, owner)
    }

    /** Publishes the host's own no-build rectangles; guests derive them from the decoded grid. */
    private fun publishHighlights(viewer: Int?) {
        val current = grid.value ?: return
        val team = viewer ?: localTeamId()
        val blocks = blocksFor(team)
        val rectangles = ArrayList<io.github.rwpp.api.extension.WorldHighlight>()
        for (row in 0 until current.rows) for (column in 0 until current.columns) {
            if (!blocks(current.ownerAt(column, row))) continue
            val left = column * current.cellSize
            val top = row * current.cellSize
            val right = left + current.cellSize
            val bottom = top + current.cellSize
            if (rectangles.size > 0 && rectangles.last().top == top && rectangles.last().right == left) {
                val last = rectangles.removeAt(rectangles.size - 1)
                rectangles += last.copy(right = right)
            } else {
                rectangles += io.github.rwpp.api.extension.WorldHighlight(left, top, right, bottom)
            }
        }
        io.github.rwpp.api.extension.TerritoryHighlights.publish(rectangles.take(4_096))
    }

    internal class Host(
        val game: Game,
    ) {
        private val selectedTarget = HashMap<Int, Pair<Long, Int>>()
        private val handoverOpen = HashSet<Int>()
        private val sentSnapshot = java.util.WeakHashMap<Connection, Long>()
        private val sentTerritory = java.util.WeakHashMap<Connection, Int>()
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
        )
        val grid = DiplomacyNative.newGrid()
        private var lastRevision = Long.MIN_VALUE
        private var lastGridHash = 0
        private var nextPublishTick = 0L
        private var nextTributeTick = 0L
        private var lastRules: io.github.rwpp.api.game.RwppRoomRules? = null
        private val reportedSelection = HashMap<Int, WorldRect>()
        private val pageByTeam = HashMap<Int, Int>()
        fun forgetPlayer(team: Int) {
            selectedTarget.remove(team)
            handoverOpen.remove(team)
            pageByTeam.remove(team)
            reportedSelection.remove(team)
        }

        fun rulesChanged() {
            lastRules = DiplomacyNative.rulesOf(game.gameRoom)
            session.updateRules(DiplomacyNative.diplomacyRules(lastRules!!))
            publishNow(force = true)
        }

        /** Picks up lobby rule edits made through the room UI while the host is attached. */
        fun syncRules() {
            val current = DiplomacyNative.rulesOf(game.gameRoom)
            if (lastRules == null) {
                rulesChanged()
                return
            }
            if (current == lastRules) return
            lastRules = current
            session.updateRules(DiplomacyNative.diplomacyRules(current))
            publishNow(force = true)
        }

        fun publishNow(force: Boolean = false) {
            val snapshot = session.snapshot(localTeamId())
            if (!force && snapshot.revision == lastRevision && lastRevision != Long.MIN_VALUE) return
            lastRevision = snapshot.revision
            DiplomacyRuntime.publish(snapshot)
            publishBoards()
            val network = GameEngine.getInstance()?.networkEngine ?: return
            if (!network.isServer) return
            for (peer in network.connections.filterIsInstance<Connection>()) {
                if (!peer.connected || peer.player == null) continue
                val viewer = peer.player?.teamId ?: continue
                if (sentSnapshot[peer] == snapshot.revision) continue
                val bytes = try {
                    DiplomacyCodec.encodeSnapshot(session.snapshot(viewer))
                } catch (failure: Throwable) {
                    log.warn("Could not encode diplomacy snapshot for ${peer.player?.name}", failure)
                    continue
                }
                if (DiplomacyProtocol.sendSnapshot(peer, bytes)) sentSnapshot[peer] = snapshot.revision
            }
        }

        private fun publishBoards() {
            val actions = synchronized(lock) { feature } ?: return
            val players = game.gameRoom.getPlayers()
            val names = players.associate { it.teamId to (it.name ?: "#${it.teamId}") }
            val ids = names.keys.toList()
            for (player in players) {
                val id = player.teamId
                val snapshot = session.snapshot(id)
                val target = currentTarget(id)
                actions.publish(diplomacyBoard(snapshot, id, names, target?.second, diplomacyOffers(id, ids),
                    pageByTeam[id] ?: 0, id in handoverOpen, DiplomacyNative::defeated, session.hasHandoverAi(id), target?.first), player)
            }
        }

        private fun targetTeam(actor: Int, id: Long): Int? {
            if (id <= 0) return null
            val viewer = Team.getTeam(actor) ?: return null
            val unit = com.corrodinggames.rts.gameFramework.GameObject.getUnitFromId(id, true) ?: return null
            val team = unit.team ?: return null
            return team.teamId.takeIf { !unit.dead && team !== viewer && it >= 0 && !team.isSpectator() && unit.isVisibleToTeam(viewer) }
        }

        private fun currentTarget(actor: Int): Pair<Long, Int>? = selectedTarget[actor]?.takeIf { targetTeam(actor, it.first) == it.second }

        fun selectUnit(actor: Int, id: Long) {
            val target = targetTeam(actor, id)
            if (target == null) selectedTarget.remove(actor) else {
                selectedTarget[actor] = id to target
                handoverOpen.remove(actor)
                pageByTeam.remove(actor)
            }
            publishBoards()
        }

        private fun record(team: Int, other: Int, key: String, status: String) {
            val recipient = Team.getTeam(team)?.takeUnless { DiplomacyNative.isAi(team) } ?: return
            val peer = Team.getTeam(other)?.name.orEmpty().take(48)
            val gameRoom = game.gameRoom
            if (recipient === gameRoom.localPlayer) DiplomacyProtocol.showChat(game, key, status, peer)
            else GameEngine.getInstance().networkEngine.getConnectionForTeam(recipient)?.let {
                DiplomacyProtocol.sendChat(it, key, status, peer)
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

        /** Applies one board action sent by [player] through the room feature channel. */
        fun onBoardAction(player: Team, action: String) {
            val actor = player.teamId
            val parts = action.split('_')
            val head = parts.firstOrNull()
            val target = parts.getOrNull(1)?.toIntOrNull() ?: -1
            val offerId = if (head == "accept" || head == "reject") {
                parts.getOrNull(1)?.toLongOrNull() ?: 0L
            } else 0L
            if (head == "handover" || head == "diplomacy") {
                selectedTarget.remove(actor)
                pageByTeam.remove(actor)
                if (head == "handover") handoverOpen += actor else handoverOpen -= actor
                publishNow(force = true)
                return
            }
            when (head) {
                "ally", "na", "vassal", "econ", "shared", "war", "freeze", "unfreeze" -> {
                    val selected = currentTarget(actor) ?: return
                    if (selected.second != target || parts.getOrNull(2)?.toLongOrNull() != selected.first) return
                }
            }
            if (head == "page") {
                if (target >= 0) pageByTeam[actor] = target else pageByTeam.remove(actor)
                publishNow(force = true)
                return
            }
            val result = when (head) {
                "accept", "reject" -> resolve(actor, offerId, head == "accept")
                "ally" -> propose(actor, target, OfferKind.ALLIANCE)
                "na" -> propose(actor, target, OfferKind.NON_AGGRESSION)
                "vassal" -> propose(actor, target, OfferKind.VASSALAGE, 25)
                "econ" -> complete(actor, target, "economy", session.sendCredits(actor, target))
                "shared" -> propose(actor, target, OfferKind.SHARED_CONTROL)
                "transfer" -> {
                    val area = boxedSelection(actor)
                    when {
                        area == null -> Result.failure(MissingSelection())
                        DiplomacyNative.defeated(target) && session.lordOf(target) != actor -> propose(actor, target, OfferKind.TERRITORY_TRANSFER, 25, area)
                        else -> complete(actor, target, "transferArea", session.transferArea(actor, target, area))
                    }
                }
                "war" -> complete(actor, target, "war", session.declareWar(actor, target))
                "freeze", "unfreeze" -> complete(actor, target, head, session.setFrozen(actor, target, head == "freeze"))
                "ai" -> {
                    val area = boxedSelection(actor)
                    if (area == null) Result.failure(MissingSelection())
                    else session.transferAreaToNewAi(actor, area).map { record(actor, it, "rwpp.diplomacy.action.handoverAi", "completed") }
                }
                else -> return
            }
            result.onFailure {
                record(actor, target, "rwpp.diplomacy.status.operation", if (it is MissingSelection) "selectUnits" else "failed")
                log.info("Diplomacy board action $action rejected for team $actor: ${it.message}")
            }
            publishNow(force = true)
        }

        private class MissingSelection : IllegalArgumentException("No selected units")

        /**
         * The area the acting player boxed: live selection for the host itself, or the rectangle
         * its client reported. The host never reads the guest's local selection directly.
         */
        private fun boxedSelection(actor: Int): WorldRect? {
            val reported = reportedSelection[actor]
            if (reported != null && actor != localTeamId()) return reported
            val engine = GameEngine.getInstance() ?: return reported
            val selected = engine.interfaceEngine?.selectedUnits ?: return reported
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
            if (left > right || top > bottom) return reported
            // Expand to a usable area; a single point would be rejected as an empty rectangle.
            return WorldRect(left - 32f, top - 32f, right + 32f, bottom + 32f)
        }

        fun publishForFeature() = publishNow(force = true)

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

        fun syncPeer(connection: Connection) {
            val viewer = connection.player?.teamId ?: return
            runCatching { DiplomacyCodec.encodeSnapshot(session.snapshot(viewer)) }
                .onSuccess {
                    if (DiplomacyProtocol.sendSnapshot(connection, it)) {
                        sentSnapshot[connection] = session.snapshot(viewer).revision
                    }
                }
                .onFailure { log.warn("Could not send the initial diplomacy snapshot", it) }
            runCatching { enumerateTerritory() }.onSuccess { (bytes, hash) ->
                lastGridHash = hash
                if (DiplomacyProtocol.sendTerritory(connection, bytes)) sentTerritory[connection] = hash
            }
            publishBoards()
        }

        /** Retries snapshots and grids for peers whose capability negotiation finished late. */
        fun resendPending() {
            val network = GameEngine.getInstance()?.networkEngine ?: return
            if (!network.isServer) return
            val now = GameEngine.getInstance()?.simulationTick?.toLong() ?: 0L
            if (now % 20L != 0L) return
            val bytes = runCatching { encodeGrid(grid) }.getOrNull() ?: return
            val hash = bytes.contentHashCode()
            for (peer in network.connections.filterIsInstance<Connection>()) {
                if (!peer.connected || peer.player == null) continue
                val viewer = peer.player?.teamId ?: continue
                val revision = session.snapshot(viewer).revision
                if (sentSnapshot[peer] != revision) {
                    runCatching { DiplomacyCodec.encodeSnapshot(session.snapshot(viewer)) }.onSuccess {
                        if (DiplomacyProtocol.sendSnapshot(peer, it)) sentSnapshot[peer] = revision
                    }
                }
                if (sentTerritory[peer] != hash) {
                    if (DiplomacyProtocol.sendTerritory(peer, bytes)) sentTerritory[peer] = hash
                }
            }
        }

            /** Automatic tribute: a vassal hands its configured income share to the lord periodically. */
        fun collectTributes() {
            val engine = GameEngine.getInstance() ?: return
            val tick = engine.simulationTick.toLong()
            if (tick < nextTributeTick) return
            nextTributeTick = tick + 600L
            if (session.collectVassalTributes() > 0) publishNow(force = true)
        }

    fun onRequest(connection: Connection?, bytes: ByteArray) {
            if (connection == null) return
            val network = GameEngine.getInstance()?.networkEngine ?: return
            if (!network.isServer) return
            val peer = connection
            if (!peer.connected || peer.player == null) return
            val actor = peer.player?.teamId ?: return
            val request = runCatching { DiplomacyCodec.decodeRequest(bytes) }
                .onFailure { log.warn("Rejected malformed diplomacy request", it) }
                .getOrNull() ?: return
            if (request.op == DiplomacyOp.REQUEST_SYNC) {
                runCatching { DiplomacyCodec.encodeSnapshot(session.snapshot(actor)) }.onSuccess {
                    if (DiplomacyProtocol.sendSnapshot(connection, it)) {
                        sentSnapshot[connection] = session.snapshot(actor).revision
                    }
                }
                runCatching { enumerateTerritory() }.onSuccess { (bytes, hash) ->
                    if (DiplomacyProtocol.sendTerritory(connection, bytes)) sentTerritory[connection] = hash
                }
                publishBoards()
                return
            }
            if (request.op == DiplomacyOp.SELECT_UNIT) {
                selectUnit(actor, request.offerId)
                return
            }
            if (request.op == DiplomacyOp.REPORT_SELECTION) {
                val rect = request.rect ?: run { reportedSelection.remove(actor); return }
                val map = GameEngine.getInstance()?.map
                if (map != null) {
                    val width = map.mapWidthInTiles * map.tileWidth
                    val height = map.mapHeightInTiles * map.tileHeight
                    if (rect.left < 0f || rect.top < 0f || rect.right > width || rect.bottom > height) return
                }
                reportedSelection[actor] = rect
                return
            }
            handle(actor, request).onFailure {
                record(actor, request.target, "rwpp.diplomacy.status.operation", "failed")
                log.info("Diplomacy request ${request.op} rejected for team $actor: ${it.message}")
            }
            publishNow(force = true)
        }

        private fun handle(actor: Int, request: DiplomacyRequest): Result<Unit> {
            val target = request.target
            return when (request.op) {
                DiplomacyOp.PROPOSE_ALLIANCE -> propose(actor, target, OfferKind.ALLIANCE)
                DiplomacyOp.PROPOSE_NON_AGGRESSION -> propose(actor, target, OfferKind.NON_AGGRESSION)
                DiplomacyOp.PROPOSE_VASSALAGE -> propose(actor, target, OfferKind.VASSALAGE, request.amount)
                DiplomacyOp.PROPOSE_ECONOMY -> propose(actor, target, OfferKind.ECONOMY_TRANSFER, request.amount)
                DiplomacyOp.PROPOSE_SHARED_CONTROL -> propose(actor, target, OfferKind.SHARED_CONTROL)
                DiplomacyOp.PROPOSE_AREA_TRANSFER -> propose(actor, target, OfferKind.TERRITORY_TRANSFER, request.amount, request.rect)
                DiplomacyOp.ACCEPT, DiplomacyOp.REJECT -> resolve(actor, request.offerId, request.op == DiplomacyOp.ACCEPT)
                DiplomacyOp.DECLARE_WAR -> complete(actor, target, "war", session.declareWar(actor, target))
                DiplomacyOp.SET_FROZEN -> complete(actor, target, if (request.amount != 0) "freeze" else "unfreeze",
                    session.setFrozen(actor, target, request.amount != 0))
                DiplomacyOp.PAY_VASSAL_SHARE -> complete(actor, session.lordOf(actor) ?: -1, "tribute", session.payVassalShare(actor))
                else -> Result.failure(IllegalArgumentException("Unsupported diplomacy operation ${request.op}"))
            }
        }

        /** Rebuilds the grid from host-owned buildings and broadcasts only changed bytes. */
        fun refreshTerritory(force: Boolean = false) {
            val engine = GameEngine.getInstance() ?: return
            val tick = engine.simulationTick.toLong()
            if (!force && tick < nextPublishTick) return
            nextPublishTick = tick + 20
            DiplomacyNative.rebuildTerritory(grid)
            val bytes = encodeGrid(grid)
            val hash = bytes.contentHashCode()
            if (!force && hash == lastGridHash) return
            lastGridHash = hash
            DiplomacyRuntime.publishTerritory(grid.copy())
            publishHighlights(viewer = null)
            val network = engine.networkEngine
            if (!network.isServer) return
            for (peer in network.connections.filterIsInstance<Connection>()) {
                if (peer.connected && peer.player != null) {
                    if (DiplomacyProtocol.sendTerritory(peer, bytes)) sentTerritory[peer] = hash
                }
            }
        }

        private fun enumerateTerritory(): Pair<ByteArray, Int> {
            DiplomacyNative.rebuildTerritory(grid)
            val bytes = encodeGrid(grid)
            return bytes to bytes.contentHashCode()
        }

    }

    internal class Client(
        val game: Game,
    ) {
        private var lastRevision = Long.MIN_VALUE

        /** Asks the host for a fresh snapshot; join-time sends can precede this endpoint. */
        fun requestSync() {
            lastRevision = Long.MIN_VALUE
            runCatching {
                DiplomacyProtocol.request(
                    DiplomacyCodec.encodeRequest(DiplomacyRequest(DiplomacyOp.REQUEST_SYNC, 0, 0, 0, 0, null)),
                )
            }
        }

        fun onSnapshot(connection: Connection?, bytes: ByteArray) {
            if (connection == null) return
            val network = GameEngine.getInstance()?.networkEngine ?: return
            if (network.isServer || connection !== network.getClientConnection()) return
            val snapshot = runCatching { DiplomacyCodec.decodeSnapshot(bytes) }
                .onFailure { log.warn("Rejected malformed diplomacy snapshot", it) }
                .getOrNull() ?: return
            if (snapshot.revision < lastRevision) return
            lastRevision = snapshot.revision
            DiplomacyRuntime.publish(snapshot)
        }

        fun onTerritory(connection: Connection?, bytes: ByteArray) {
            if (!isCurrentConnection(connection)) return
            val grid = runCatching { decodeGrid(bytes) }
                .onFailure { log.warn("Rejected malformed territory grid", it) }
                .getOrNull() ?: return
            DiplomacyRuntime.publishTerritory(grid)
            publishHighlights(DiplomacyRuntime.localTeamId())
        }

        fun isCurrentConnection(connection: Connection?): Boolean {
            val network = GameEngine.getInstance()?.networkEngine ?: return false
            return connection != null && !network.isServer && connection === network.getClientConnection()
        }

    }

    internal fun localTeamId(): Int = GameEngine.getInstance()?.playerTeam?.teamId ?: 0

}

/** Builds the feature board the host publishes so every client sees the same text. */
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
    fun name(id: Int) = (names[id] ?: "#$id").take(28)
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
            add(if (hasHandoverAi) action("ai_0", "Hand over to assigned AI", "rwpp.diplomacy.action.handoverAi")
                else action("ai_0", "Hand over to new AI", "rwpp.diplomacy.action.newAi"))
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
            return RoomFeatureBoard("DIPLOMACY // ${name(target)}", rows = listOf(RoomFeatureRow(selectedUnit.toString(), name(target), valueKey =
                if (targetVassalage?.lord == target) "rwpp.diplomacy.row.lord" else level.localizationKey())), actions = actions.take(8))
        }
        when (level) {
            PactLevel.WAR -> {
                if (OfferKind.NON_AGGRESSION in offers) {
                    actions += action("na_$target", "Propose ceasefire", "rwpp.diplomacy.action.ceasefire")
                }
                if (OfferKind.VASSALAGE in offers) {
                    actions += action("vassal_$target", "Request vassalage", "rwpp.diplomacy.action.vassalage")
                }
            }
            PactLevel.NON_AGGRESSION -> {
                if (OfferKind.ALLIANCE in offers) {
                    actions += action("ally_$target", "Propose alliance", "rwpp.diplomacy.action.alliance")
                }
                if (OfferKind.VASSALAGE in offers) {
                    actions += action("vassal_$target", "Request vassalage", "rwpp.diplomacy.action.vassalage")
                }
            }
            PactLevel.ALLIANCE -> {
                if (caps.canTransferEconomy) {
                    actions += action("econ_$target", "Send credits", "rwpp.diplomacy.action.economy")
                }
                if (!isVassalOfViewer) {
                    actions += action("shared_$target", "Share control", "rwpp.diplomacy.action.sharedControl")
                }
                if (caps.canDeclareWar && snapshot.rules.allianceDissolveEnabled) {
                    actions += action("war_$target", "Declare war", "rwpp.diplomacy.action.war")
                }
            }
        }
    }
    return RoomFeatureBoard(
        title = if (target == null) "DIPLOMACY" else "DIPLOMACY // ${name(target)}",
        rows = if (target == null) emptyList() else listOf(RoomFeatureRow(selectedUnit.toString(), name(target), valueKey =
            if (snapshot.vassalages.any { it.lord == viewer && it.vassal == target }) "rwpp.diplomacy.row.vassal" else levelOf(target).localizationKey())),
        actions = actions.take(8).map { if (target != null && !it.id.startsWith("accept_") && !it.id.startsWith("reject_")) it.copy(id = "${it.id}_$selectedUnit") else it },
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

/** Hooks every peer installs while a diplomacy match is active. */
internal object DiplomacyHooks {
    fun install(owner: EventOwner) {
        GlobalEventChannel.filter(SimulationBeforeTickEvent::class).subscribeAlways(owner) { event ->
            val host = DiplomacyRuntime.hostOrNull() ?: return@subscribeAlways
            val engine = event.engine
            if (engine.networkEngine.networked && !engine.networkEngine.isServer) return@subscribeAlways
            if (!engine.networkEngine.networked && host.session.hasFrozenTeams()) {
                engine.commandController.localPendingCommands.removeAll { it is CommandControllerCommand && host.blocksCommand(it) }
            }
            host.syncRules()
            host.refreshTerritory()
            host.resendPending()
            host.collectTributes()
        }
        for (type in listOf(UnitConstructionCompletedEvent::class, UnitDiedEvent::class,
            UnitRemovedEvent::class, UnitTeamChangedEvent::class)) {
            GlobalEventChannel.filter(type).subscribeAlways(owner) {
                DiplomacyRuntime.hostOrNull()?.refreshTerritory(force = true)
            }
        }
        GlobalEventChannel.filter(SimulationBeforeTickEvent::class).subscribeAlways(owner) {
            reportSelection()
        }
        GlobalEventChannel.filter(CommandQueueEvent::class).subscribeAlways(owner) { event ->
            val host = DiplomacyRuntime.hostOrNull() ?: return@subscribeAlways
            val command = event.command
            if (host.blocksCommand(command)) {
                event.cancel()
                return@subscribeAlways
            }
        }
        owner.own(AutoCloseable {
            selectionClient = null
            lastSelection = null
            nextSelectionTick = 0L
        })
    }

    private var selectionClient: DiplomacyRuntime.Client? = null
    private var lastSelection: WorldRect? = null
    private var nextSelectionTick = 0L

    /** Guests cannot expose local units to the host, so report only their bounding box. */
    private fun reportSelection() {
        val client = DiplomacyRuntime.clientOrNull()
        if (client !== selectionClient) {
            selectionClient = client
            lastSelection = null
            nextSelectionTick = 0L
        }
        if (client == null) return
        val engine = GameEngine.getInstance() ?: return
        if (engine.networkEngine.isServer || !engine.networkEngine.networked) return
        val tick = engine.simulationTick.toLong()
        if (tick < nextSelectionTick) return
        nextSelectionTick = tick + 10L
        val selected = engine.interfaceEngine?.selectedUnits ?: return
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (index in 0 until selected.size) {
            val unit = selected[index] as? NativeUnit ?: continue
            if (unit.dead || unit.team?.teamId != engine.playerTeam.teamId) continue
            left = minOf(left, unit.x)
            top = minOf(top, unit.y)
            right = maxOf(right, unit.x)
            bottom = maxOf(bottom, unit.y)
        }
        val rect = if (left <= right && top <= bottom) WorldRect(left - 32f, top - 32f, right + 32f, bottom + 32f) else null
        val previous = lastSelection
        if (rect == null && previous == null) return
        if (rect != null && previous != null &&
            kotlin.math.abs(previous.left - rect.left) < 8f &&
            kotlin.math.abs(previous.top - rect.top) < 8f &&
            kotlin.math.abs(previous.right - rect.right) < 8f &&
            kotlin.math.abs(previous.bottom - rect.bottom) < 8f
        ) return
        lastSelection = rect
        DiplomacyProtocol.request(
            DiplomacyCodec.encodeRequest(DiplomacyRequest(DiplomacyOp.REPORT_SELECTION, 0, 0, 0, 0, rect)),
        )
    }
}
