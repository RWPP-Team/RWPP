/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.game.Player
import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.ai.AI
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.buildings.Factory
import com.corrodinggames.rts.game.units.custom.CustomTag
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngineMapType
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.core.*
import io.github.rwpp.api.aoi.host.LobbyPlayer
import io.github.rwpp.api.aoi.host.RoomSettings
import io.github.rwpp.api.game.map.NativeMapEdges
import java.nio.file.Paths
import com.corrodinggames.rts.game.units.Unit as RwUnit

/** The dedicated simulation thread is the sole owner of live RW objects. */
class RwGameAdapter(
    private val engine: RWGameEngine,
    private var localSimulation: Boolean = true,
    private val allowNativeHostConnections: Boolean = false,
    private val fullWorld: Boolean = false,
) : EngineAdapter {
    private var ownerThread: Thread? = null
    private var closed = false
    private var indexedTick = Long.MIN_VALUE
    private val unitById = HashMap<Long, RwUnit>()
    private var interested = emptyMap<Int, Set<Long>>()
    private var guestCombatContacts = emptyMap<Int, Set<Long>>()
    private var nativeRoomWorkUnits = emptyList<RwUnit>()
    private val projectileAliases = HashMap<Long, Int>()
    private var nextProjectile = -1
    private val combatGroups = CombatGroups()
    private val combatActivity = CombatActivityTracker()
    private val combatCollisionLinks = CombatCollisionLinks()
    private var groups = emptyList<SimulationGroup>()
    private var inputs = GroupTick(0, 0, 0)
    private var discontinuities = emptySet<Long>()
    private var teamStateTick = Long.MIN_VALUE
    private var teamStateSnapshot = emptyList<GroupTeamState>()
    private var externalAudience: Set<Int>? = null
    private val birthParticipants = HashMap<Long, Set<Long>>()
    override val tick: Long get() = engine.simulationTick.toLong()
    private fun checkThread() {
        check(!closed)
        val current = Thread.currentThread()
        if (ownerThread == null) {
            ownerThread = current
        }
        check(ownerThread === current) { AoiText.text("veil.rwgameadapter.acc6052d") }
        if (allowNativeHostConnections) {
            check(engine.networkEngine.isServer && engine.networkEngine.gameStarted) {
                "The AOI host adapter requires the live native room owner."
            }
        } else {
            check(engine.networkEngine.connections.isEmpty())
        }
    }

    fun setExternalAudience(teams: Set<Int>) {
        check(allowNativeHostConnections)
        externalAudience = teams.toSet()
    }

    fun beginExternalFrame() {
        checkThread()
        check(allowNativeHostConnections && localSimulation)
        val liveIds = GameObject.fastGameObjectList.filterIsInstance<GameObject>()
            .filterNot { it.removed }.mapTo(HashSet()) { it.id }
        birthParticipants.keys.retainAll(liveIds)
        Projectile.allProjectiles.filterIsInstance<Projectile>().filterNot { it.removed }.forEach { shell ->
            birthParticipants[shell.id] = listOfNotNull(shell.sourceUnit?.id, shell.targetUnit?.id).toSet()
        }
        ServerUnitSpatialOrder.prepare(engine)
        NativeCommandJournal.beginFrame(true)
        ServerBirthOrder.beginFrame(tick + 1)
        ServerObjectStep.beginFrame()
        NativePathScheduling.deferUnfinished(engine.pathEngine)
        AuthoritativePaths.beginFrame(engine, tick + 1, releaseCompletedPaths = true)
    }

    fun finishExternalFrame() {
        checkThread()
        collectFrameInputs()
        discontinuities = NativeMapEdges.drainCrossings()
    }

    override fun discontinuousUnits(): Set<Long> = discontinuities

    private fun collectFrameInputs() {
        inputs = GroupTick(
            tick, engine.gameTimeMillis, engine.randomSeed,
            commands = NativeCommandJournal.drain(),
            paths = AuthoritativePaths.drain(),
            births = ServerBirthOrder.drain(),
            stepDelta = if (allowNativeHostConnections) engine.lastDeltaSpeed else 1f,
        )
        inputs.births.forEach { birth ->
            val participants = birthParticipants[birth.parentId] ?: setOf(birth.parentId).filter { it > 0 }.toSet()
            if (participants.isNotEmpty()) birthParticipants[birth.simulationId] = participants
        }
        indexedTick = Long.MIN_VALUE
    }

    override fun step() {
        checkThread()
        check(!allowNativeHostConnections) {
            "The AOI host observes the native engine tick and must not advance a second engine."
        }
        synchronized(engine.gameUpdateLock) {
            check(!engine.loadingGame && engine.map != null)
            // Keep parents alive at the start of this step, including shells that explode and
            // disappear before interest filtering. Their children must consume the same IDs.
            val liveIds = GameObject.fastGameObjectList.filterIsInstance<GameObject>()
                .filterNot { it.removed }.mapTo(HashSet()) { it.id }
            birthParticipants.keys.retainAll(liveIds)
            Projectile.allProjectiles.filterIsInstance<Projectile>().filterNot { it.removed }.forEach { shell ->
                birthParticipants[shell.id] = listOfNotNull(shell.sourceUnit?.id, shell.targetUnit?.id).toSet()
            }
            ServerUnitSpatialOrder.prepare(engine)
            // Native AI queues network commands. The dedicated server owns their scheduling,
            // since the original socket/update path is disabled by the network boundary.
            val controller = engine.commandController
            NativeCommandJournal.beginFrame(localSimulation)
            ServerBirthOrder.beginFrame(tick + 1L)
            ServerObjectStep.beginFrame()
            val pending = controller.networkPendingCommands.iterator()
            while (pending.hasNext()) {
                val command = pending.next() as CommandControllerCommand
                check(command.team is AI) { AoiText.text("veil.rwgameadapter.794cc193") }
                if (!command.pathfindingQueued) command.queuePathfinding()
                if (!command.allPathsReady()) continue
                if (!command.isComplete && command.rebuildAllowedTeamMask()) {
                    command.applyQueuedActionBookkeeping()
                    command.deferUnitsToIds()
                    command.scheduledTick = engine.simulationTick
                    @Suppress("UNCHECKED_CAST")
                    (controller.localPendingCommands as MutableList<CommandControllerCommand>).add(command)
                }
                pending.remove()
            }
            NativePathScheduling.deferUnfinished(engine.pathEngine)
            AuthoritativePaths.beginFrame(engine, tick + 1, localSimulation)
            engine.updateAllGame(1f)
            collectFrameInputs()
        }
    }

    private fun indexUnits() {
        if (indexedTick == tick) return
        unitById.clear()
        for (item in RwUnit.getNewUnits()) {
            val unit = item as RwUnit
            if (!unit.removed) {
                unitById[unit.id] = unit
            }
        }
        indexedTick = tick
    }

    override fun snapshot(): WorldSnapshot {
        checkThread()
        indexUnits()
        val entities = ArrayList<EntityState>()
        val working = ArrayList<RwUnit>()
        val visibleByTeam = HashMap<Int, MutableSet<Long>>()
        val teams = Team.getTeams().map { it as Team }.filter { !it.isSpectator }
        val viewers = externalAudience?.let { audience -> teams.filter { it.teamId in audience } } ?: teams
        viewers.forEach { visibleByTeam[it.teamId] = HashSet() }
        val controlledTeams = if (externalAudience == null) null else teams.filter { owner ->
            viewers.any { viewer -> canControlTeam(viewer.teamId, owner.teamId) }
        }.mapTo(HashSet()) { it.teamId }
        for (unit in unitById.values) {
            if (!projectable(unit)) continue
            if (allowNativeHostConnections && (unit.buildProgress < 1f ||
                    unit is Factory && unit.queuedItems.isNotEmpty())
            ) {
                working.add(unit)
            }
            entities.add(
                EntityState(
                    unit.id,
                    unit.team.teamId,
                    StockTypes.wireName(unit.unitTypeInterface),
                    unit.x,
                    unit.y,
                    unit.hp,
                    unit.angle,
                    if (unit is OrderableUnit) unit.sightRange * engine.map.tileWidth.toFloat() else 0f,
                    if (controlledTeams == null || unit.team.teamId in controlledTeams) publicActions(unit) else emptyList(),
                    unit.height,
                    unit.maxHp,
                    unit.shield,
                    unit.maxShield,
                    unit.buildProgress.coerceIn(0f, 1f),
                    if (unit is OrderableUnit) unit.techLevel.coerceIn(1, 3) else 1,
                    moveSpeed = if (unit is OrderableUnit) unit.moveSpeed.coerceIn(0f, 100f) else 0f,
                ),
            )
            for (team in viewers) {
                if (visible(unit, team)) {
                    visibleByTeam.getValue(team.teamId).add(unit.id)
                }
            }
        }
        nativeRoomWorkUnits = working

        if (!localSimulation) {
            val frozen = visibleByTeam.mapValues { (_, ids) -> ids.toSet() }
            interested = frozen
            return WorldSnapshot(
                tick,
                entities.toList(),
                object : VisibilityOracle {
                    override fun visible(team: Int, entity: EntityState) = frozen[team]?.contains(entity.id) == true

                    override fun canControlTeam(team: Int, ownerTeam: Int) =
                        this@RwGameAdapter.canControlTeam(team, ownerTeam)
                },
            )
        }

        val valid = entities.mapTo(HashSet()) { it.id }
        val links = ArrayList<Pair<Long, Long>>()
        val combatIds = HashSet<Long>()
        val observedFireLinks = ArrayList<Pair<Long, Long>>()
        val directFire = ArrayList<Pair<Long, Long>>()
        fun liveMember(unit: RwUnit?) = unit != null && unit.id in valid && !unit.dead && !unit.removed
        unitById.values.filterIsInstance<OrderableUnit>()
            .filter { liveMember(it) }
            .forEach { unit ->
                val currentWaypoint = unit.currentWaypoint
                currentWaypoint?.let { waypoint ->
                    waypoint.targetUnit?.takeIf(::liveMember)?.let { target ->
                        val enemyCombatIntent =
                            waypoint.type == WaypointType.attack || waypoint.type == WaypointType.guard
                        val sameOrAllied = unit.team === target.team || !unit.team.isEnemy(target.team)
                        if (!enemyCombatIntent || sameOrAllied) {
                            links.add(unit.id to target.id)
                        }
                    }
                }
                unit.transportedBy?.let { links.add(unit.id to it.id) }
                // queueLeader may outlive the order that formed the group. Native movement only
                // follows it while both members still have matching active waypoints.
                unit.queueLeader?.takeIf(::liveMember)?.let { leader ->
                    val leaderWaypoint = leader.currentWaypoint
                    if (currentWaypoint != null && leaderWaypoint != null && currentWaypoint.matches(leaderWaypoint)) {
                        links.add(unit.id to leader.id)
                    }
                }
            }
        val areaZones = ArrayList<CombatAreaZone>()
        Projectile.allProjectiles.filterIsInstance<Projectile>().filter { !it.removed }.forEach { projectile ->
            val source = projectile.sourceUnit?.takeIf(::liveMember)
            val target = projectile.targetUnit?.takeIf(::liveMember)
            if (hasCurrentCombatDependency(projectile)) {
                if (source != null && target != null) {
                    val shot = source.id to target.id
                    observedFireLinks.add(shot)
                    if (allowNativeHostConnections) directFire.add(shot)
                }
                projectile.interceptTargetProjectile?.sourceUnit?.takeIf(::liveMember)?.let { other ->
                    source?.let {
                        observedFireLinks.add(it.id to other.id)
                    }
                }
            }
            projectileAreaZone(projectile, valid, teams)?.let(areaZones::add)
        }
        if (areaZones.isNotEmpty()) {
            val areaBodies = unitById.values.asSequence()
                .filter { it.id in valid && it.team != null }
                .mapNotNull { unit ->
                    val radius = unit.radius
                    val height = unit.height
                    if (!radius.isFinite() || radius < 0f || !height.isFinite()) return@mapNotNull null
                    CombatAreaBody(
                        id = unit.id,
                        x = unit.x,
                        y = unit.y,
                        radius = radius,
                        height = height,
                        teamId = unit.team.teamId,
                        airUnit = unit.isAirUnit,
                        transported = unit.transportedBy != null,
                    )
                }.toList()
            val edges = NativeMapEdges.edges
            val map = engine.map
            val areaClosure = CombatAreaInterest.resolve(areaBodies, areaZones,
                if (edges.horizontal) map.pixelWidth else 0f, if (edges.vertical) map.pixelHeight else 0f)
            links.addAll(areaClosure.links)
            combatIds.addAll(areaClosure.combatIds)
            observedFireLinks.addAll(areaClosure.links)
        }
        val activitySnapshot = combatActivity.update(
            tick = tick,
            validIds = valid,
            observedFireLinks = observedFireLinks,
            damageObservations = unitById.values.asSequence()
                .filter(::liveMember)
                .map { unit -> CombatDamageObservation(unit.id, unit.lastDamagedAt, unit.lastAttacker?.id) }
                .asIterable(),
            directFire = directFire,
        )
        links.addAll(activitySnapshot.links)
        combatIds.addAll(activitySnapshot.combatIds)
        if (allowNativeHostConnections) {
            val contacts = HashMap<Int, MutableSet<Long>>()
            for ((sourceId, targetId) in activitySnapshot.attacks) {
                val team = unitById.getValue(targetId).team
                if (team.teamId !in visibleByTeam) continue
                val source = unitById.getValue(sourceId)
                if (source.team.isEnemy(team) && source.isVisibleToAllPlayers) {
                    contacts.getOrPut(team.teamId) { HashSet() }.add(sourceId)
                }
            }
            guestCombatContacts = contacts
        }
        // updateAllCollisions queries an axis-aligned rectangle expanded by radius + 7
        // (moving units) or radius + 5 (stationary units), then keeps the nearest ten
        // candidates. Even candidates outside physical contact can affect that cache and its
        // retry schedule, so the component graph must cover the full broad-phase rectangle.
        // A spatial hash keeps sparse armies linear instead of comparing every pair.
        val bodies = unitById.values.filter { it.id in valid }
        val collisionBodies = bodies.map { unit ->
            val orderable = unit as? OrderableUnit
            CombatCollisionBody(
                id = unit.id,
                x = unit.x,
                y = unit.y,
                radius = unit.radius,
                collisionLayer = unit.collisionLayer,
                canReceiveOrders = orderable?.canReceiveOrders() == true,
                interactTargetId = unit.interactTargetUnit?.id,
            )
        }
        val edges = NativeMapEdges.edges
        val map = engine.map
        val collisions = CombatCollisionInterest.resolve(collisionBodies,
            if (edges.horizontal) map.pixelWidth else 0f, if (edges.vertical) map.pixelHeight else 0f)
        links.addAll(collisions)
        val frozen = visibleByTeam.mapValues { (_, ids) ->
            // Previous visibility never grants access to current state. Tactical peers remain
            // admitted only while a current target/projectile relation connects them to a seed.
            CombatInterest.expand(ids, links, valid)
        }
        if (allowNativeHostConnections && !fullWorld) {
            val stableCollisions = combatCollisionLinks.update(tick, collisions, valid) { left, right ->
                val leftOwner = unitById.getValue(left).team.teamId
                val rightOwner = unitById.getValue(right).team.teamId
                frozen.all { (team, visible) ->
                    (team == leftOwner || left in visible) == (team == rightOwner || right in visible)
                }
            }
            for (link in stableCollisions) if (link !in collisions) links.add(link)
        }
        groups = combatGroups.update(valid, links, combatIds).map {
            SimulationGroup(GroupRef(it.id, it.epoch), it.members, it.engaged)
        }
        interested = frozen
        return WorldSnapshot(
            tick,
            entities.toList(),
            object : VisibilityOracle {
                override fun visible(team: Int, entity: EntityState) = frozen[team]?.contains(entity.id) == true

                override fun canControlTeam(team: Int, ownerTeam: Int) =
                    this@RwGameAdapter.canControlTeam(team, ownerTeam)
            },
        )
    }

    override fun playerState(team: Int): ReplicaPlayer? {
        checkThread()
        indexUnits()
        val player = Team.getTeam(team) ?: return null
        return ReplicaPlayer(
            team,
            player.credits,
            player.unitsMax,
            player.unitCapCount,
            player.defeated,
            player.wipedOut,
            player.isSpectator || player.defeated || player.wipedOut || player.eliminated,
        )
    }

    override fun drainAnnouncements(): List<String> = ServerAnnouncements.drain()

    override fun contestingTeams(): Set<Int> {
        checkThread()
        indexUnits()
        val standing = HashSet<Int>()
        for (unit in unitById.values) {
            if (unit.dead || unit.removed) continue
            val team = unit.team?.teamId ?: continue
            if (team >= 0) standing.add(team)
        }
        val alive = HashSet<Int>()
        for (item in Team.getTeams()) {
            val team = item as? Team ?: continue
            if (team.isSpectator || team.teamId < 0) continue
            if (team.defeated || team.wipedOut || team.eliminated) continue
            // Vanilla defeat flags are not the only way out: a team with nothing left is out too.
            if (team.teamId !in standing) continue
            alive.add(team.teamId)
        }
        return alive
    }

    override fun fogState(team: Int): ReplicaFog? {
        checkThread()
        val player = Team.getTeam(team) ?: return null
        if (player.isSpectator) return null
        val grid = player.fogGrid ?: return null
        val width = engine.map.mapWidthInTiles
        val height = engine.map.mapHeightInTiles
        require(width.toLong() * height <= 1_000_000)
        val cells = ByteArray(width * height)
        for (x in 0 until width) {
            for (y in 0 until height) {
                cells[x * height + y] = grid[x][y].coerceIn(0, 10)
            }
        }
        return ReplicaFog(team, width, height, cells)
    }

    private fun projectable(unit: RwUnit): Boolean =
        !unit.dead && !unit.removed && unit.id > 0 && unit.team != null && unit.team.teamId >= (if (fullWorld) -2 else 0) &&
            StockTypes.supported(unit.unitTypeInterface) &&
            unit.x.isFinite() && unit.y.isFinite() && unit.hp.isFinite() && unit.angle.isFinite()

    /** Visual tails may remain in the native list after their combat and interception work ended. */
    private fun hasCurrentCombatDependency(projectile: Projectile): Boolean = !projectile.destroyRequested &&
        !(
            projectile.areaDamageDone && !projectile.beamWeapon &&
                projectile.metadata.spawnProjectilesOnEndOfLife == null
            )

    private fun projectileAreaZone(projectile: Projectile, valid: Set<Long>, teams: List<Team>): CombatAreaZone? {
        val metadata = projectile.metadata
        if (projectile.destroyRequested || projectile.areaDamageDone || metadata.hasNoAreaDamage) return null

        val radius = projectile.areaRadius
        val areaEnabled = metadata.hasAreaDamage ||
            (projectile.areaDamage != 0f && radius > 0f) ||
            ((projectile.pushForce != 0f || projectile.pushVelocity != 0f) && radius > 0f)
        if (!areaEnabled || !radius.isFinite() || radius < 0f) return null

        val centers = LinkedHashSet<CombatAreaCenter>()
        fun addCenter(x: Float, y: Float, hitHeight: Float) {
            if (x.isFinite() && y.isFinite() && hitHeight.isFinite()) {
                centers.add(CombatAreaCenter(x, y, hitHeight))
            }
        }
        fun addCurrentCenter() = addCenter(projectile.x, projectile.y, projectile.height)
        fun addStaticCenter(instantGroundHit: Boolean) {
            val offsetX = if (instantGroundHit) 0f else projectile.targetX
            val offsetY = if (instantGroundHit) 0f else projectile.targetY
            addCenter(
                projectile.staticTargetX + offsetX,
                projectile.staticTargetY + offsetY,
                if (instantGroundHit) 0f else projectile.staticTargetHeight,
            )
        }

        val target = projectile.targetUnit
        val inAreaDamage = projectile.areaDamageTimer > 0f
        if (inAreaDamage) {
            if (!projectile.instantHit) {
                // A moving projectile stays at its actual impact point during delayed AOE.
                addCurrentCenter()
            } else if (target != null) {
                addCenter(target.x + projectile.targetX, target.y + projectile.targetY, target.height)
            } else if (projectile.usesTargetCoordinates) {
                addStaticCenter(instantGroundHit = true)
            } else {
                addCurrentCenter()
            }
        } else {
            if (target != null) {
                addCenter(target.x + projectile.targetX, target.y + projectile.targetY, target.height)
            }
            projectile.interceptTargetProjectile?.let { intercepted ->
                addCenter(
                    intercepted.x + projectile.targetX,
                    intercepted.y + projectile.targetY,
                    intercepted.height,
                )
            }
            if (target == null && projectile.interceptTargetProjectile == null &&
                (projectile.hasStaticTarget || projectile.usesTargetCoordinates)
            ) {
                addStaticCenter(instantGroundHit = projectile.instantHit && projectile.usesTargetCoordinates)
            }
            if (projectile.hitAnyNearbyUnit || projectile.explodeOnEndOfLife ||
                projectile.interceptTargetProjectile != null
            ) {
                addCurrentCenter()
            }
        }
        if (centers.isEmpty()) return null

        val sourceTeam = projectile.sourceUnit?.team
        val eligibleTeams = sourceTeam?.let { source ->
            teams.asSequence()
                .filter { targetTeam ->
                    (targetTeam === source || !source.isSameTeam(targetTeam)) &&
                        (!projectile.hitEnemiesOnly || source.isEnemy(targetTeam)) &&
                        (!projectile.hitAlliesOnly || !source.isEnemy(targetTeam))
                }
                .mapTo(HashSet()) { it.teamId }
        }
        val excluded = HashSet<Long>()
        projectile.areaDamageList?.let { previousTargets ->
            val items = previousTargets.items()
            for (index in previousTargets.indices) {
                (items[index] as? RwUnit)?.id?.let(excluded::add)
            }
        }

        return CombatAreaZone(
            sourceId = projectile.sourceUnit?.id?.takeIf { it > 0L && it in valid },
            centers = centers.toList(),
            radius = radius,
            radiusFromUnitEdge = metadata.areaRadiusFromEdge,
            edgeSearchExtra = 150f,
            ignoreUnitsCloserThan = metadata.areaIgnoreUnitsCloserThan,
            eligibleTeamIds = eligibleTeams,
            hitUnderwater = projectile.hitUnderwater,
            requireAirLandMatch = projectile.requireAirLandMatch,
            hitAirAndLandAtSameTime = projectile.areaHitAirAndLandAtSameTime,
            excludedUnitIds = excluded,
        )
    }

    private fun visible(unit: RwUnit, team: Team): Boolean {
        if (team.isSpectator || !unit.isVisibleToAllPlayers) return false
        if (unit.team === team) return true
        // The native check respects each room's actual fog mode. In particular, no-fog reveals
        // enemy units while start-revealed continues to reveal terrain without revealing units.
        return unit.isVisibleToTeam(team)
    }

    override fun canControlTeam(playerTeam: Int, ownerTeam: Int): Boolean {
        if (playerTeam == ownerTeam) return true
        if (!engine.networkEngine.gameSetup.sharedControl) return false
        val actor = Team.getTeam(playerTeam) ?: return false
        val owner = Team.getTeam(ownerTeam) ?: return false
        return !actor.isSpectator && owner.hasSharedControl() && actor.isSameTeam(owner)
    }

    private fun targetAdmitted(unit: RwUnit, team: Team) =
        unit.id in interested[team.teamId].orEmpty() || visible(unit, team)

    /** Only direct combat participants qualify for drawing outside the native terrain fog. */
    fun guestCombatContacts(team: Int): Set<Long> = guestCombatContacts[team].orEmpty()

    /** The room transport indexes only units already admitted to this guest's projection. */
    fun nativeRoomUnit(id: Long): RwUnit? = unitById[id]

    fun nativeRoomWorkUnits(): List<RwUnit> = nativeRoomWorkUnits

    fun canSeeNativeRoomUnit(unit: RwUnit, team: Int): Boolean =
        Team.getTeam(team)?.let { visible(unit, it) } == true

    override fun nativeCheckpoint(identities: Map<Long, Int>, includeAllProjectiles: Boolean) = NativeStateFrame(
        tick,
        nativeState(identities, includeAllProjectiles),
        engine.gameTimeMillis,
        engine.randomSeed,
    )

    override fun globalCheckpoint(identities: Map<Long, Int>, worldIds: Set<Long>, reset: Boolean) = NativeStateFrame(
        tick,
        nativeState(identities, includeAllProjectiles = reset, referenceIds = worldIds),
        engine.gameTimeMillis,
        engine.randomSeed,
    )

    override fun groupFrame() = inputs.copy(
        tick = tick,
        timeMillis = engine.gameTimeMillis,
        randomSeed = engine.randomSeed,
        groups = groups,
        teams = teamStates(),
    )

    private fun teamStates(): List<GroupTeamState> {
        if (teamStateTick == tick) return teamStateSnapshot
        teamStateSnapshot = Team.getTeams().filterIsInstance<Team>().filter { !it.isSpectator && it.teamId >= 0 }.map { team ->
            val rules = if (fullWorld) {
                val out = OutputNetStream(96)
                team.getStoredResources().write(out)
                CustomTag.write(team.getTeamTags(), out)
                GlobalTeamRules(team.allyTeam, out.toByteArray())
            } else null
            GroupTeamState(team.teamId, team.credits, rules)
        }
        teamStateTick = tick
        return teamStateSnapshot
    }
    override fun groupDigests(groups: List<SimulationGroup>): List<GroupDigest> {
        indexUnits()
        return groups.map { group ->
            val members = group.members.mapNotNull(unitById::get)
            require(members.size == group.members.size)
            val digests = members.map { it to GroupDigestSampler.sampleDigest(it, engine.gameTimeMillis) }
            val hash = GroupChecksums.hash(group.ref, digests.map { it.second })
            if (GroupDigestSampler.traceEnabled()) {
                println(
                    "AOIVEIL_GROUP_TRACE|digest|server|$tick|${group.ref.id}|${group.ref.epoch}|$hash|${digests.size}",
                )
                digests.sortedBy { it.second.id }.forEach { (unit, digest) ->
                    println(
                        "AOIVEIL_GROUP_TRACE|member|server|$tick|${group.ref.id}|${group.ref.epoch}|" +
                            GroupDigestSampler.traceRow(unit, digest),
                    )
                }
            }
            GroupDigest(group.ref, hash)
        }
    }
    override fun projectGroupCommand(command: GroupCommand, admitted: Set<Long>) =
        NativeCommandJournal.project(command, admitted)

    override fun projectGroupBirths(births: List<GroupBirth>, admitted: Set<Long>): List<GroupBirth> {
        val parents = birthParticipants.filterValues { ids -> ids.any(admitted::contains) }.keys
        return GroupBirthProjection.filter(births, admitted, parents)
    }

    override fun nativeState(identities: Map<Long, Int>): List<NativeObjectState> =
        nativeState(identities, includeAllProjectiles = false)

    override fun nativeState(identities: Map<Long, Int>, includeAllProjectiles: Boolean): List<NativeObjectState> =
        nativeState(identities, includeAllProjectiles, identities.keys)

    private fun nativeState(
        identities: Map<Long, Int>, includeAllProjectiles: Boolean, referenceIds: Set<Long>,
    ): List<NativeObjectState> {
        checkThread()
        indexUnits()
        val objects = identities.keys.mapNotNull(unitById::get).filter(::projectable)
        val shells = Projectile.allProjectiles.filterIsInstance<Projectile>().filter { projectile ->
            !projectile.removed &&
                (
                    includeAllProjectiles || projectile.sourceUnit?.id in identities ||
                        projectile.targetUnit?.id in identities
                    )
        }
        val projectileParticipants = HashSet<Long>()
        Projectile.allProjectiles.filterIsInstance<Projectile>().filterNot { it.removed }.forEach { projectile ->
            projectile.sourceUnit?.let { projectileParticipants.add(it.id) }
            projectile.targetUnit?.let { projectileParticipants.add(it.id) }
        }
        val allowed = referenceIds + shells.map { it.id }
        projectileAliases.keys.retainAll(Projectile.allProjectiles.filterIsInstance<Projectile>().map { it.id }.toSet())

        fun capture(obj: GameObject, handle: Int, type: String): NativeObjectState {
            val writer = object : OutputNetStream(96) {
                override fun writeGameObject(value: GameObject?) {
                    super.writeGameObject(value?.takeIf { it.id in allowed })
                }

                override fun writeGameObjectIfNotRemoved(value: GameObject?) {
                    writeGameObject(value?.takeUnless { it.removed })
                }
            }
            obj.write(writer)
            val continuity = (obj as? RwUnit)?.let { unit ->
                NativeContinuitySampler.sample(unit, engine.gameTimeMillis).let { sampled ->
                    if (unit.id in projectileParticipants) sampled.copy(peaceful = false) else sampled
                }
            }
            return NativeObjectState(
                handle,
                obj.id,
                type,
                obj.x,
                obj.y,
                obj.height,
                (obj as? OrderableUnit)?.let {
                    NativeCollisionStateSidecar.append(it, writer.toByteArray(), identities.keys, engine.simulationTick)
                } ?: writer.toByteArray(),
                continuity,
            )
        }
        return objects.map { capture(it, identities.getValue(it.id), StockTypes.wireName(it.unitTypeInterface)) } +
            shells.map { shell ->
                capture(
                    shell,
                    projectileAliases.getOrPut(shell.id) {
                        check(nextProjectile > Int.MIN_VALUE)
                        nextProjectile--
                    },
                    "@projectile",
                )
            }
    }

    private fun actionKind(action: SpecialAction): ActionKind? = when (action.actionType) {
        ActionType.placeBuilding -> if (StockTypes.supported(action.guiBuildUnitType) &&
            action.techLevel in 1..3
        ) {
            ActionKind.BUILD
        } else {
            null
        }

        ActionType.popupQueue, ActionType.directToAction, ActionType.targetGround ->
            if (action.unitType == null || StockTypes.supported(action.unitType)) ActionKind.ACTION else null

        ActionType.none -> if ((action is com.corrodinggames.rts.game.units.actions.QueueUnitAction || isDiveModeAction(action)) &&
            (action.unitType == null || StockTypes.supported(action.unitType))
        ) ActionKind.ACTION else null

        else -> null
    }

    private fun publicActions(unit: RwUnit): List<PublicAction> {
        if (unit !is OrderableUnit || unit.team.teamId < 0) return emptyList()
        return unit.specialActions.asSequence().filterIsInstance<SpecialAction>().mapNotNull { action ->
            val kind = actionKind(action) ?: return@mapNotNull null
            val id = action.actionIdString
            if (id.isBlank() || id.toByteArray(Charsets.UTF_8).size > 128 ||
                !action.isVisibleForUnit(unit)
            ) {
                return@mapNotNull null
            }
            PublicAction(id, kind, action.isAvailableForUnit(unit) && action.canAffordForUnit(unit, false))
        }.take(64).toList()
    }

    /** Never intern arbitrary client strings through ActionId.getOrCreate. */
    private fun findAction(unit: OrderableUnit, id: String): SpecialAction? =
        unit.specialActions.asSequence().filterIsInstance<SpecialAction>()
            .firstOrNull { it.actionIdString == id }

    private fun withinMap(x: Float, y: Float): Boolean = x.isFinite() && y.isFinite() &&
        x >= 0 && y >= 0 && x < engine.map.mapWidthInTiles * engine.map.tileWidth &&
        y < engine.map.mapHeightInTiles * engine.map.tileHeight

    internal fun isProductionAction(entityId: Long?, actionId: String): Boolean {
        indexUnits()
        val unit = unitById[entityId] as? OrderableUnit ?: return false
        val action = findAction(unit, actionId)
        return action is com.corrodinggames.rts.game.units.actions.QueueUnitAction &&
            (action.actionType == ActionType.popupQueue || action.actionType == ActionType.none)
    }

    internal fun isUnfinishedBuilding(entityId: Long?): Boolean {
        indexUnits()
        val unit = unitById[entityId] ?: return false
        return unit.isBuilding && unit.buildProgress in 0f..<1f && projectable(unit)
    }

    override fun canApply(command: ValidatedCommand): Boolean {
        checkThread()
        indexUnits()
        if (command.executeTick != tick + 1 || command.entityIds.isEmpty()) return false
        if ((command.kind in TARGET_COMMANDS) != (command.targetId != null)) return false
        if (command.kind !in setOf(CommandKind.BUILD, CommandKind.ACTION, CommandKind.ACTION_POINT) &&
            command.actionId != null
        ) {
            return false
        }
        val team = Team.getTeam(command.team) ?: return false
        if (team.isSpectator) return false
        if (command.cancel && command.kind != CommandKind.ACTION) return false
        if ((command.kind == CommandKind.ATTACK_MODE) != (command.attackMode != null) ||
            (command.attackMode != null && command.attackMode !in 0..5)
        ) {
            return false
        }
        val units = ArrayList<OrderableUnit>(command.entityIds.size)
        for (id in command.entityIds) {
            val unit = unitById[id] as? OrderableUnit ?: return false
            if (!projectable(unit) || !canControlTeam(team.teamId, unit.team.teamId)) return false
            units.add(unit)
        }
        return when (command.kind) {
            CommandKind.MOVE, CommandKind.REVERSE_MOVE, CommandKind.ATTACK_MOVE, CommandKind.PATROL -> withinMap(command.x, command.y)

            CommandKind.ATTACK -> {
                val targetId = command.targetId ?: return false
                val target = unitById[targetId] ?: return false
                projectable(target) && targetAdmitted(
                    target,
                    team,
                ) && team.isEnemy(target.team) && units.all { it.canTargetUnit(target) }
            }

            CommandKind.STOP -> true

            CommandKind.ATTACK_MODE -> true

            CommandKind.RALLY -> withinMap(
                command.x,
                command.y,
            ) && units.all { it is Factory }

            CommandKind.REPAIR, CommandKind.RECLAIM, CommandKind.GUARD, CommandKind.LOAD, CommandKind.UNLOAD -> {
                val target = unitById[command.targetId] ?: return false
                projectable(target) && targetAdmitted(target, team) && when (command.kind) {
                    CommandKind.REPAIR ->
                        team.allyTeam == target.team.allyTeam &&
                            units.all { it.canRepairUnit(target) }

                    CommandKind.RECLAIM -> units.all { it.canReclaimUnit(target) }

                    CommandKind.GUARD, CommandKind.LOAD, CommandKind.UNLOAD -> team.allyTeam == target.team.allyTeam

                    else -> false
                }
            }

            CommandKind.BUILD, CommandKind.ACTION, CommandKind.ACTION_POINT -> {
                val actionId = command.actionId ?: return false
                if (actionId.isBlank() || actionId.toByteArray(Charsets.UTF_8).size > 128) return false
                if (command.kind in setOf(CommandKind.BUILD, CommandKind.ACTION_POINT) &&
                    !withinMap(command.x, command.y)
                ) {
                    return false
                }
                val expected = if (command.kind == CommandKind.BUILD) ActionKind.BUILD else ActionKind.ACTION
                units.all { unit ->
                    val action = findAction(unit, actionId)
                    val matchesType = action != null && when (command.kind) {
                        CommandKind.BUILD -> action.actionType == ActionType.placeBuilding

                        CommandKind.ACTION ->
                            action.actionType == ActionType.popupQueue || action is com.corrodinggames.rts.game.units.actions.QueueUnitAction ||
                                action.actionType == ActionType.directToAction ||
                                (!command.cancel && isDiveModeAction(action))

                        CommandKind.ACTION_POINT -> action.actionType == ActionType.targetGround

                        else -> false
                    }
                    action != null && matchesType && actionKind(action) == expected && action.isVisibleForUnit(unit) &&
                        (
                            command.cancel || (
                                action.isAvailableForUnit(unit) && action.canAffordForUnit(
                                    unit,
                                    false,
                                )
                                )
                            )
                }
            }
        }
    }

    override fun apply(command: ValidatedCommand) {
        check(tryApply(command)) { AoiText.text("veil.rwgameadapter.427f7498") }
    }

    override fun tryApply(command: ValidatedCommand): Boolean {
        checkThread()
        if (!canApply(command)) return false
        val team = requireNotNull(Team.getTeam(command.team)) { AoiText.text("veil.rwgameadapter.12c31f7b") }
        require(!team.isSpectator)
        val units = command.entityIds.map { id ->
            val unit = requireNotNull(unitById[id] as? OrderableUnit) { AoiText.text("veil.rwgameadapter.3f4343fa") }
            require(projectable(unit) && canControlTeam(team.teamId, unit.team.teamId)) {
                AoiText.text("veil.rwgameadapter.795122f2")
            }
            unit
        }
        require(units.isNotEmpty())
        val target = if (command.kind in TARGET_COMMANDS) {
            requireNotNull(command.targetId).let { id ->
                requireNotNull(unitById[id]).also {
                    require(projectable(it) && targetAdmitted(it, team)) { AoiText.text("veil.rwgameadapter.8b738265") }
                }
            }
        } else {
            null
        }
        if (command.kind == CommandKind.MOVE || command.kind == CommandKind.REVERSE_MOVE) {
            require(command.x.isFinite() && command.y.isFinite())
            require(
                command.x >= 0 && command.y >= 0 &&
                    command.x < engine.map.mapWidthInTiles * engine.map.tileWidth &&
                    command.y < engine.map.mapHeightInTiles * engine.map.tileHeight,
            ) { AoiText.text("veil.rwgameadapter.0d412848") }
        }
        val original = engine.commandController.createCommand()
        original.team = team
        original.player = team
        original.scheduledTick = engine.simulationTick
        original.createdGameTimeMillis = engine.gameTimeMillis
        units.forEach(original::addUnit)
        NativeOrders.configure(
            original, command.kind, command.x, command.y, target,
            command.actionId, units, command.queued, command.cancel, command.attackMode,
            command.finishNonBuild, command.cancelDuplicate,
        )
        if (io.github.rwpp.api.event.hooks.NativeDecisionCallbacks.beforeQueue(engine.networkEngine, original) ||
            !original.rebuildAllowedTeamMask()
        ) return false
        @Suppress("UNCHECKED_CAST")
        NativeCommandJournal.tag(original, command)
        (engine.commandController.localPendingCommands as MutableList<Any>).add(original)
        return true
    }

    override fun configureRoom(settings: RoomSettings) {
        loadRoom(
            settings,
            List(settings.players) {
                LobbyPlayer(it, it, AoiText.text("veil.rwgameadapter.3da8a348", it + 1), allyTeam = settings.allies[it])
            },
        )
    }

    override fun startRoom(settings: RoomSettings, players: List<LobbyPlayer>) {
        require(players.isNotEmpty())
        loadRoom(settings, players)
    }

    private fun loadRoom(settings: RoomSettings, players: List<LobbyPlayer>) {
        checkThread()
        settings.mapFile(Paths.get("assets"))
        synchronized(engine.gameUpdateLock) {
            engine.unloadMap(false)
            Team.getTeams().toList().filterIsInstance<Team>().forEach { it.removeFromTeamArray() }
            Team.setMaxTeamId(maxOf(10, settings.players), false)
            for (player in players) {
                (if (player.isAi) AI(player.team) else Player(player.team)).apply {
                    name = player.name
                    allyTeam = player.allyTeam
                    aiDifficulty = player.aiDifficulty
                    aiDifficultyOverride = if (player.isAi) player.aiDifficulty else null
                }
            }
            engine.playerTeam = Team.getTeam(players.first().team)
            engine.networkEngine.localTeam = engine.playerTeam
            val network = engine.networkEngine
            network.gameSetup.fogMode = settings.fogMode
            network.gameSetup.revealedMap = settings.revealedMap
            network.gameSetup.incomeMultiplier = settings.incomeMultiplier
            network.gameSetup.noNukes = settings.noNukes
            network.gameSetup.sharedControl = settings.sharedControl
            engine.networkEngine.gameSetup.randomSeed = settings.seed
            engine.networkEngine.gameSetup.aiDifficulty = settings.aiDifficulty
            engine.settings.aiDifficulty = settings.aiDifficulty
            engine.networkEngine.gameSetup.startingUnits = settings.startingUnits
            network.gameSetup.startingCredits = (0..8).first {
                network.getStartingCreditsOptionValue(it) == settings.startingCredits
            }
            engine.networkEngine.teamUnitCap = settings.unitCap
            engine.networkEngine.teamUnitCapMax = settings.unitCap
            engine.unitsMaxDefault = settings.unitCap
            engine.unitsMaxCap = settings.unitCap
            engine.settings.teamUnitCapSinglePlayer = settings.unitCap
            engine.settings.teamUnitCapHostedGame = settings.unitCap
            engine.currentMapPath = settings.map
            engine.loadMap(false, false, GameEngineMapType.normal)
            Team.refreshUnitCaps()
            check(engine.map != null && engine.map.mapLoaded && !engine.loadingGame) {
                AoiText.text("veil.rwgameadapter.85f01266")
            }
            check(engine.map.fogOfWarEnabled == (settings.fogMode != 0))
            check(engine.map.losFogEnabled == (settings.fogMode == 2))
            // Keep tactical interest in the same mode as the room metadata and checkpoint sender,
            // including callers that reconfigure an existing adapter for another room.
            localSimulation = settings.localSimulation
            players.forEach { Team.getTeam(it.team).credits = settings.startingCredits.toDouble() }
            indexedTick = Long.MIN_VALUE
            unitById.clear()
            interested = emptyMap()
            projectileAliases.clear()
            nextProjectile = -1
            groups = emptyList()
            birthParticipants.clear()
            combatGroups.clear()
            combatActivity.clear()
            combatCollisionLinks.clear()
            inputs = GroupTick(tick, engine.gameTimeMillis, engine.randomSeed)
            NativeCommandJournal.clear()
            AuthoritativePaths.clear()
            ServerBirthOrder.clear()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        birthParticipants.clear()
        combatActivity.clear()
        combatCollisionLinks.clear()
        NativeCommandJournal.clear()
        AuthoritativePaths.clear()
        ServerBirthOrder.clear()
        if (!allowNativeHostConnections) {
            engine.setStopped()
            engine.gameJustLoaded = false
            engine.unloadMap(false)
        }
    }
}
