/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused", "HttpUrlsUsage")

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.StockTypes

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.effects.Blueprint
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.client.network.ClientSnapshot
import io.github.rwpp.api.aoi.client.network.CommandIntent
import io.github.rwpp.api.aoi.client.network.CommandSubmission
import io.github.rwpp.api.aoi.client.network.GroupDelivery
import io.github.rwpp.api.aoi.client.network.MotionPresentation
import io.github.rwpp.api.aoi.core.AssetSource
import io.github.rwpp.api.aoi.core.CommandReceipt
import io.github.rwpp.api.aoi.core.GroupRef
import io.github.rwpp.api.aoi.core.MapArchive
import io.github.rwpp.api.aoi.core.NativeObjectState
import io.github.rwpp.api.aoi.core.NativeStateFrame
import io.github.rwpp.api.aoi.core.ProjectionFrame
import io.github.rwpp.api.aoi.core.ReplicaUnit
import io.github.rwpp.api.aoi.core.UnitDelta
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.*
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.Transformer
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Native selection/render objects, optionally driven by a partial native simulation. */
class NativeProjection(private val engine: RWGameEngine, val hybrid: Boolean = false) {
    private val units = LinkedHashMap<Int, GameUnit>()
    private val handles = IdentityHashMap<GameUnit, Int>()
    private val combatContacts = HashSet<Int>()
    private val replicas = LinkedHashMap<Int, ReplicaUnit>()
    private var presentation: MotionPresentation? = null
    private val unitTypes by lazy { StockTypes.definitions() }
    private val simulation = if (hybrid) LocalGroupSimulation(engine, this) else null
    private var admissions = emptyMap<Int, NativeObjectState>()
    private var authorityMembership: Map<Int, ReplicaUnit>? = null
    var tick: Long = -1
        private set

    val size: Int get() = units.size

    fun unit(handle: Int): GameUnit? = units[handle]
    fun handle(unit: GameUnit): Int? = handles[unit]
    fun isCombatContact(unit: GameUnit): Boolean = handles[unit] in combatContacts

    fun setCombatContact(handle: Int, visible: Boolean) {
        if (visible && handle in units) combatContacts.add(handle) else combatContacts.remove(handle)
    }
    fun clearCombatContacts() = combatContacts.clear()

    fun configurePresentation(team: Int, tickHz: Int, horizonMillis: Int) {
        check(presentation == null)
        presentation = MotionPresentation(team, tickHz, horizonMillis)
    }
    fun acceptPresentation(snapshot: Map<Int, ReplicaUnit>, samples: Map<Int, Long>, tick: Long) {
        presentation?.accept(snapshot, samples, tick, System.nanoTime())
    }
    fun predict(intent: CommandIntent, submission: CommandSubmission) {
        if (hybrid) {
            simulation!!.predict(intent, submission)
        } else {
            presentation?.predict(intent, submission, System.nanoTime())
        }
    }
    fun receipts(receipts: List<CommandReceipt>) {
        simulation?.receipts(receipts)
        presentation?.receipts(receipts)
    }

    fun commit(delivery: GroupDelivery): Boolean = simulation?.commit(delivery) ?: false

    private var committingSnapshot: Map<Int, ReplicaUnit>? = null
    private var samples: List<UnitDelta> = emptyList()
    private var membershipUnchanged = false

    internal fun commitNative(delivery: GroupDelivery, corrections: List<UnitDelta>, membershipChanged: Boolean) {
        committingSnapshot = delivery.snapshot.entities
        samples = corrections
        // A delta cannot change identity, type or owner. Reuse the live objects for a
        // delta-only tick instead of walking the whole army to rediscover that fact.
        membershipUnchanged = !delivery.reset && !membershipChanged && delivery.snapshot.entities.size == units.size
        try {
            commit(delivery)
        } finally {
            committingSnapshot = null
            samples = emptyList()
            membershipUnchanged = false
        }
    }

    // The authority has already completed this step. A predicted lethal hit must not
    // destroy a live, still-admitted proxy. A forgotten handle never qualifies.
    internal fun retainConfirmedUnit(unit: GameUnit): Boolean {
        val current = committingSnapshot ?: return false
        val handle = handles[unit] ?: return false
        val sample = current[handle] ?: return false
        if (unit.dead || unit.removed || sample.hitPoints <= 0f) return false
        // An unchanged health value won't be sent again, so a placeholder HP would persist.
        unit.hp = sample.hitPoints
        return true
    }

    internal fun reconcileSamples(predicted: Set<Int>) {
        for (delta in samples) {
            val unit = units[delta.handle] ?: continue
            if (unit.dead || unit.removed) continue
            val sample = delta.value
            if (delta.mask and UnitDelta.HEALTH != 0) {
                require(sample.maxHitPoints > 0f)
                unit.maxHp = sample.maxHitPoints
                unit.hp = sample.hitPoints
                unit.maxShield = sample.maxShield
                unit.shield = sample.shield
            }
            if (delta.mask and UnitDelta.POSITION == 0 || delta.handle in predicted) continue
            val oldX = unit.x
            val oldY = unit.y
            val dx = oldX - sample.x
            val dy = oldY - sample.y
            unit.height = sample.height
            if (dx == 0f && dy == 0f) continue
            unit.x = sample.x
            unit.y = sample.y
            engine.unitGeoIndex.updateUnitBucket(unit)
            if (dx * dx + dy * dy > 0.25f) RenderCorrections.correct(unit, oldX, oldY)
        }
    }

    fun drainResync(nowNanos: Long): List<GroupRef> = simulation?.drainResync(nowNanos).orEmpty()
    val hasPendingResync: Boolean get() = simulation?.hasPendingResync == true
    fun authoritySnapshot(
        snapshot: ClientSnapshot,
        checkpoint: NativeStateFrame?,
        isCurrentBirth: (GameUnit) -> Boolean = { false },
    ) {
        if (checkpoint == null && (snapshot.entities === authorityMembership || membershipUnchanged)) {
            check(snapshot.tick >= tick)
            tick = snapshot.tick
            return
        }
        admissions = checkpoint?.objects?.filterNot { it.projectile }?.associateBy { it.handle }.orEmpty()
        try {
            apply(snapshot.entities, snapshot.tick, isCurrentBirth)
            authorityMembership = snapshot.entities
            checkpoint?.objects?.filterNot { it.projectile }?.forEach { state ->
                units[state.handle]?.let { unit ->
                    require(StockTypes.wireName(unit.unitTypeInterface) == state.type)
                    val oldId = unit.id
                    if (oldId != state.simulationId) {
                        unit.id = state.simulationId
                        if (hybrid) NativeObstacleCosts.rekey(engine, oldId, unit)
                    }
                }
            }
            if (hybrid) {
                NativeObstacleCosts.initialize(engine)
                NativeObstacleCosts.synchronizeIfUnitCountChanged(engine)
                NativeObstacleCosts.flush(engine)
            }
        } finally {
            admissions = emptyMap()
        }
    }

    /** Rollback can recreate a previously admitted child with the same authority identity. */
    fun rebindNativeBirths() {
        val live = GameUnit.getNewUnits().filterIsInstance<GameUnit>().filter { !it.dead && !it.removed }
            .associateBy { it.id }
        for ((handle, old) in units.toMap()) {
            if (!old.dead && !old.removed) continue
            val replacement = live[old.id] ?: continue
            if (StockTypes.wireName(replacement.unitTypeInterface) != replicas[handle]?.type) continue
            handles.remove(old)
            units[handle] = replacement
            handles[replacement] = handle
            replacement.unitAIDisabled = false
            engine.unitGeoIndex.updateUnitBucket(replacement)
            if (hybrid) NativeObstacleCosts.observe(engine, replacement)
        }
    }

    fun registeredUnits(): List<GameUnit> = units.values.toList()
    fun localTick(): Long = simulation?.tick ?: -1
    fun constructionProgress(unit: GameUnit): Float? = simulation?.constructionProgress(unit)
    fun productionProgress(
        factory: com.corrodinggames.rts.game.units.buildings.Factory,
        item: com.corrodinggames.rts.game.units.buildings.BuildQueueItem,
    ): Float? = simulation?.productionProgress(factory, item)
    fun present() {
        if (hybrid) return
        val positions = presentation?.advance(System.nanoTime()) { handle, fromX, fromY, toX, toY ->
            val unit = units[handle] as? OrderableUnit
            if (unit == null) {
                false
            } else {
                val steps = kotlin.math.ceil(
                    kotlin.math.hypot((toX - fromX).toDouble(), (toY - fromY).toDouble()) /
                        maxOf(1.0, engine.map.tileWidth / 4.0),
                ).toInt().coerceIn(1, 128)
                (1..steps).all { index ->
                    val x = fromX + (toX - fromX) * index / steps
                    val y = fromY + (toY - fromY) * index / steps
                    x >= 0 && y >= 0 && x < engine.map.mapWidthInTiles * engine.map.tileWidth &&
                        y < engine.map.mapHeightInTiles * engine.map.tileHeight &&
                        !engine.pathEngine.isBlockedIgnoreUnits(
                            unit.movementType,
                            (x * engine.map.inverseTileWidth).toInt(),
                            (y * engine.map.inverseTileHeight).toInt(),
                        )
                }
            }
        } ?: return
        positions.forEach { (handle, position) ->
            units[handle]?.let {
                it.x = position.x
                it.y = position.y
                engine.unitGeoIndex.updateUnitBucket(it)
            }
        }
    }

    /** All calls must run on RW's game thread, while its render lock is held. */
    fun apply(frame: ProjectionFrame) {
        val current = if (frame.full) LinkedHashMap() else LinkedHashMap(replicas)
        frame.forgotten.forEach(current::remove)
        frame.upserts.forEach { current[it.handle] = it }
        frame.deltas.forEach { current[it.handle] = it.apply(requireNotNull(current[it.handle])) }
        apply(current, frame.tick)
        if (hybrid) NativeObstacleCosts.synchronize(engine)
    }

    /** Install the latest complete client snapshot; missed render frames cannot lose deltas. */
    fun apply(snapshot: Map<Int, ReplicaUnit>, tick: Long) = apply(snapshot, tick) { false }

    private fun apply(snapshot: Map<Int, ReplicaUnit>, tick: Long, isCurrentBirth: (GameUnit) -> Boolean) {
        require(tick >= 0 && tick >= this.tick) { AoiText.text("veil.nativeprojection.7c330a8c") }
        val types = snapshot.mapValues { (handle, replica) ->
            require(handle == replica.handle && handle > 0) { AoiText.text("veil.nativeprojection.2c45057f") }
            require(
                replica.x.isFinite() && replica.y.isFinite() && replica.heading.isFinite() &&
                    replica.hitPoints.isFinite() && replica.hitPoints >= 0,
            ) { AoiText.text("veil.nativeprojection.d3f83c43") }
            require(
                replica.height.isFinite() && replica.maxHitPoints.isFinite() && replica.maxHitPoints > 0 &&
                    replica.shield.isFinite() && replica.shield >= 0 &&
                    replica.maxShield.isFinite() && replica.maxShield >= 0 &&
                    replica.buildProgress.isFinite() && replica.buildProgress in 0f..1f && replica.techLevel in 1..3,
            ) {
                AoiText.text("veil.nativeprojection.0359fb1f")
            }
            requireNotNull(Team.getTeam(replica.ownerTeam)) { AoiText.text("veil.nativeprojection.6f55d5ee") }
            requireNotNull(unitTypes[replica.type]) {
                AoiText.text("veil.nativeprojection.791001f3", replica.type)
            }
        }
        (units.keys - snapshot.keys).forEach(::forget)
        combatContacts.retainAll(snapshot.keys)
        val untrackedById by lazy(LazyThreadSafetyMode.NONE) {
            GameUnit.unitList.asSequence().filterIsInstance<GameUnit>()
                .filter { it !in handles && !it.dead && !it.removed && it.id > 0L }
                .associateBy { it.id }
        }
        snapshot.forEach { (handle, replica) ->
            var unit = units[handle]
            val admission = admissions[handle]
            val locallyLost = hybrid && unit != null && (unit.removed || unit.dead)
            // A hybrid projection may only have the position from the original admission.
            // Wait for the current native checkpoint before replacing a lost proxy.
            if (SessionMode.nativeGuest && locallyLost && admission == null) return@forEach
            if (unit != null && (
                    StockTypes.wireName(unit.unitTypeInterface) != replica.type ||
                        locallyLost
                    )
            ) {
                forget(handle)
                unit = null
            }
            if (unit == null) {
                // createUnit(false) registers Unit.unitList and GameObject.fastGameObjectList.
                unit = if (hybrid) {
                    val born = admission?.let { untrackedById[it.simulationId] }?.takeIf {
                        it !in handles && it.team?.teamId == replica.ownerTeam &&
                            StockTypes.wireName(it.unitTypeInterface) == replica.type
                    }
                    val lead = ((simulation?.tick ?: tick) - tick).coerceIn(0, 120)
                    born ?: if (SessionMode.nativeGuest) null else GameUnit.unitList.filterIsInstance<GameUnit>().filter {
                        it !in handles && !it.dead && !it.removed && it.id < -1 &&
                            it.team?.teamId == replica.ownerTeam &&
                            StockTypes.wireName(it.unitTypeInterface) == replica.type &&
                            kotlin.math.hypot((it.x - replica.x).toDouble(), (it.y - replica.y).toDouble()) <
                            maxOf(16.0, it.radius.toDouble() * 2) +
                            ((it as? OrderableUnit)?.moveSpeed ?: 0f).coerceAtLeast(0f) * lead * 2
                    }.minByOrNull {
                        kotlin.math.hypot((it.x - replica.x).toDouble(), (it.y - replica.y).toDouble())
                    }
                } else {
                    null
                }
                if (unit == null) unit = types.getValue(handle).createUnit()
                units[handle] = unit
                handles[unit] = handle
                // The original factory already set position, exit/rally waypoints, velocity
                // and collision state on this object. Admission only assigns its network handle.
                if (SessionMode.nativeGuest && admission?.simulationId == unit.id && isCurrentBirth(unit)) {
                    return@forEach
                }
                val spawn = if (admission == null) replica else {
                    replica.copy(x = admission.x, y = admission.y, height = admission.height)
                }
                update(unit, spawn)
            } else if (!hybrid) {
                update(unit, replica)
            }
        }
        replicas.clear()
        replicas.putAll(snapshot)
        this.tick = tick
        GameObject.processNewObjects()
        // Selection/hit tests use the native spatial index even though simulation is stopped.
        engine.unitGeoIndex.updateStaleUnitBuckets()
    }

    private fun update(unit: GameUnit, replica: ReplicaUnit) {
        val team = requireNotNull(Team.getTeam(replica.ownerTeam))
        val updateCache = unit.team !== team || unit.buildProgress != replica.buildProgress ||
            (unit is OrderableUnit && unit.techLevel != replica.techLevel)
        if (updateCache) Team.removeUnitFromCache(unit)
        if (unit.team !== team) {
            // setTeam would independently reveal fog; only the server chooses visibility.
            unit.setTeamDirect(team)
        }
        if (unit is OrderableUnit && unit.techLevel != replica.techLevel) {
            unit.setTechLevel(replica.techLevel)
        }
        unit.x = replica.x
        unit.y = replica.y
        unit.angle = replica.heading
        unit.height = replica.height
        unit.maxHp = replica.maxHitPoints
        unit.hp = replica.hitPoints
        unit.shield = replica.shield
        unit.maxShield = replica.maxShield
        unit.buildProgress = replica.buildProgress
        if (updateCache || !unit.inTeamCache) Team.addUnitToCache(unit)
        unit.unitAIDisabled = true
        unit.needsCollisionRecheck = false
        unit.speedX = 0f
        unit.speedY = 0f
        unit.moveThrottle = 0f
        if (unit is OrderableUnit) {
            unit.clearWaypoints()
            unit.clearPathAndCollisionState()
            unit.attackTarget = null
        }
        unit.turrets?.forEach { it.target = null }
        engine.unitGeoIndex.updateUnitBucket(unit)
        if (hybrid) NativeObstacleCosts.observe(engine, unit)
    }

    private fun forget(handle: Int) {
        val unit = units.remove(handle) ?: return
        handles.remove(unit)
        replicas.remove(handle)
        // Original fog-memory sprites and construction previews must not retain forgotten proxies.
        Blueprint.activeBlueprints.toList().filterIsInstance<Blueprint>().filter {
            it.targetUnit === unit || it.buildUnit === unit
        }.forEach {
            it.removed = true
            it.targetUnit = null
            it.buildUnit = null
            Blueprint.activeBlueprints.deferredRemove(it)
        }
        Blueprint.activeBlueprints.applyChanges()
        if (hybrid) {
            // Finish already-admitted shells locally at the last known target point. Forgetting
            // a proxy must not teleport an in-flight shell toward the cleared unit coordinates.
            Projectile.allProjectiles.filterIsInstance<Projectile>()
                .filter { it.targetUnit === unit }.forEach { shell ->
                    shell.staticTargetX = unit.x
                    shell.staticTargetY = unit.y
                    shell.staticTargetHeight = unit.height
                    shell.hasStaticTarget = true
                    shell.usesTargetCoordinates = true
                    shell.targetUnit = null
                }
        }
        // killAndRemove never calls die/doDeathEffect; hiding and death look identical locally.
        unit.killAndRemove()
        unit.x = 0f
        unit.y = 0f
        unit.height = 0f
        unit.lastAttacker = null
        unit.interactTargetUnit = null
        unit.queuedInteractTargetUnit = null
        if (unit is OrderableUnit) unit.attackTarget = null
        if (hybrid) NativeObstacleCosts.forget(unit)
    }

    fun clear() {
        simulation?.clear()
        presentation?.clear()
        units.keys.toList().forEach(::forget)
        combatContacts.clear()
        replicas.clear()
        authorityMembership = null
        tick = -1
        GameObject.processNewObjects()
        if (hybrid) {
            NativeObstacleCosts.flush(engine)
            NativeObstacleCosts.clear()
        }
    }

    /** Remove native map-start units before the first filtered projection is presented. */
    fun clearUntrackedUnits() {
        GameUnit.unitList.filterIsInstance<GameUnit>().toList().forEach { unit ->
            if (unit !in handles && !unit.dead && !unit.removed) {
                Team.removeUnitFromCache(unit)
                unit.killAndRemove()
            }
        }
        GameObject.processNewObjects()
        engine.unitGeoIndex.updateStaleUnitBuckets()
    }
}

/** Public terrain only. No initial units, trigger objects, spawn tiles, or fog reveals reach RW. */
object TerrainMapSanitizer {
    private const val MAX_XML_BYTES = 64 * 1024 * 1024
    private const val MAX_TILES = 4_000_000
    private val layers = setOf("ground", "grounddetails", "grounddetails2", "items", "objects", "pathingoverride")
    private val terrainProperties = setOf(
        "water", "water-bridge", "lava", "lava-cliff", "cliff-soft", "cliff",
        "large-cliff", "trees", "res_pool", "tree", "small-rock", "large-rock", "block-land",
        "block-buildings", "randomTileBy", "randomTileFixedOffset",
    )

    /** Destination is a new temporary TMX; source files and source assets are never edited. */
    fun sanitize(source: Path, assetsRoot: Path, destination: Path, preserveStatics: Boolean = false): Path =
        sanitize(source, destination, preserveStatics, { name -> parse(resolveTileset(assetsRoot, name)) }, null)

    internal fun sanitizeForRoom(source: Path, destination: Path, assets: AssetSource): Path =
        sanitize(source, destination, true, { name ->
            val bytes = MapArchive.tilesetCandidates(name).firstNotNullOfOrNull(assets::read)
                ?: error(AoiText.text("veil.nativeprojection.29fc79a4", name))
            require(bytes.size <= MapArchive.MAX_FILE)
            ByteArrayInputStream(bytes).use { factory().newDocumentBuilder().parse(it) }
        }, assets)

    private fun sanitize(
        source: Path,
        destination: Path,
        preserveStatics: Boolean,
        readTileset: (String) -> Document,
        roomAssets: AssetSource?,
    ): Path {
        require(source.toAbsolutePath().normalize() != destination.toAbsolutePath().normalize())
        val original = parse(source)
        val originalMap = original.documentElement
        require(originalMap.tagName == "map" && originalMap.getAttribute("orientation") == "orthogonal") {
            AoiText.text("veil.nativeprojection.2c369223")
        }
        require(originalMap.getAttribute("infinite") != "1") { AoiText.text("veil.nativeprojection.6bc6a187") }
        val width = originalMap.getAttribute("width").toInt()
        val height = originalMap.getAttribute("height").toInt()
        require(width in 1..32767 && height in 1..32767 && width.toLong() * height <= MAX_TILES)
        val output = factory().newDocumentBuilder().newDocument()
        val map = output.createElement("map")
        output.appendChild(map)
        copyAttributes(
            originalMap,
            map,
            "version",
            "tiledversion",
            "orientation",
            "renderorder",
            "width",
            "height",
            "tilewidth",
            "tileheight",
        )
        val dynamicGids = HashSet<Int>()
        val staticGids = HashSet<Int>()
        val tilesets = children(originalMap, "tileset")
        require(tilesets.isNotEmpty()) { AoiText.text("veil.nativeprojection.47f17d12") }
        val seenFirstGids = HashSet<Int>()
        val firstGids = tilesets.map { it.getAttribute("firstgid").toInt() }
        for (originalTileset in tilesets) {
            val firstGid = originalTileset.getAttribute("firstgid").toInt()
            val endGid = firstGids.filter { it > firstGid }.minOrNull() ?: 0x20000000
            require(firstGid > 0 && seenFirstGids.add(firstGid)) { AoiText.text("veil.nativeprojection.4a175a27") }
            val sourceName = originalTileset.getAttribute("source")
            val input = if (sourceName.isBlank()) {
                originalTileset
            } else {
                readTileset(sourceName).documentElement
            }
            require(input.tagName == "tileset") { AoiText.text("veil.nativeprojection.13fd1956") }
            val tileset = output.createElement("tileset")
            tileset.setAttribute("firstgid", firstGid.toString())
            copyAttributes(
                input,
                tileset,
                "name",
                "tilewidth",
                "tileheight",
                "spacing",
                "margin",
                "tilecount",
                "columns",
            )
            map.appendChild(tileset)
            val embedded = properties(input).firstOrNull { it.getAttribute("name") == "embedded_png" }
            if (embedded != null) {
                val value = propertyValue(embedded)
                if (roomAssets != null) validateRoomTilesetPng(Base64.getMimeDecoder().decode(value))
                addProperty(output, tileset, "embedded_png", value)
            }
            children(input, "image").forEach { image ->
                val reference = image.getAttribute("source").replace('\\', '/')
                val imageName = reference.substringAfterLast('/')
                require(imageName.isNotBlank() && imageName != "." && imageName != ".." && ':' !in reference)
                if (roomAssets != null && embedded == null) {
                    val candidates = buildList {
                        if (sourceName.isNotBlank()) {
                            val directory = sourceName.replace('\\', '/').substringBeforeLast('/', "")
                            if (directory.isNotBlank()) addAll(MapArchive.tilesetCandidates("$directory/$reference"))
                        }
                        addAll(MapArchive.tilesetCandidates(reference))
                    }
                    val png = candidates.firstNotNullOfOrNull(roomAssets::read)
                        ?: error("Missing tileset image: $imageName")
                    validateRoomTilesetPng(png)
                    addProperty(output, tileset, "embedded_png", Base64.getEncoder().encodeToString(png))
                }
                val safeImage = output.createElement("image")
                copyAttributes(image, safeImage, "width", "height", "trans")
                safeImage.setAttribute("source", imageName)
                tileset.appendChild(safeImage)
            }
            for (tile in children(input, "tile")) {
                val id = tile.getAttribute("id").toInt()
                require(id >= 0 && firstGid.toLong() + id < 0x20000000)
                // Shared TSX files can define more tiles than this map assigns to the set.
                // RW resolves GIDs by the next firstgid; trailing definitions belong to another set.
                if (firstGid.toLong() + id >= endGid) continue
                val props = properties(tile)
                val staticTree = preserveStatics &&
                    props.any { it.getAttribute("name") == "unit" && propertyValue(it) == "tree" } &&
                    props.any { it.getAttribute("name") == "team" && propertyValue(it) == "none" } &&
                    props.all { it.getAttribute("name") in setOf("unit", "team") }
                if (staticTree) {
                    staticGids.add(firstGid + id)
                    val safeTile = output.createElement("tile")
                    safeTile.setAttribute("id", id.toString())
                    tileset.appendChild(safeTile)
                    addProperty(output, safeTile, "unit", "tree")
                    addProperty(output, safeTile, "team", "none")
                    continue
                }
                if (props.any {
                        it.getAttribute("name").lowercase(Locale.ROOT) in setOf("unit", "customunit", "showfog")
                    }
                ) {
                    dynamicGids.add(firstGid + id)
                    continue
                }
                val terrain = props.filter { it.getAttribute("name") in terrainProperties }
                if (terrain.isNotEmpty()) {
                    val safeTile = output.createElement("tile")
                    safeTile.setAttribute("id", id.toString())
                    tileset.appendChild(safeTile)
                    terrain.forEach { addProperty(output, safeTile, it.getAttribute("name"), propertyValue(it)) }
                }
            }
        }
        val names = HashSet<String>()
        for (originalLayer in children(originalMap, "layer")) {
            val name = originalLayer.getAttribute("name").lowercase(Locale.ROOT)
            if (name !in layers && !(preserveStatics && name == "units")) continue
            // Objects/Items are aliases of one native terrain layer.
            require(
                names.add(
                    if (name ==
                        "objects"
                    ) {
                        "items"
                    } else {
                        name
                    },
                ),
            ) { AoiText.text("veil.nativeprojection.4843d0ef") }
            require(
                originalLayer.getAttribute("width").toInt() == width &&
                    originalLayer.getAttribute("height").toInt() == height,
            )
            val bytes = readLayer(originalLayer, width * height)
            val gids = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (index in 0 until width * height) {
                val gid = gids.getInt(index * 4) and 0x1fffffff
                if (name == "units" && gid !in staticGids) {
                    gids.putInt(index * 4, 0)
                    continue
                }
                if (gid in dynamicGids) {
                    require(name != "ground") { AoiText.text("veil.nativeprojection.cd5a49c9") }
                    gids.putInt(index * 4, 0)
                }
            }
            val layer = output.createElement("layer")
            copyAttributes(originalLayer, layer, "name", "width", "height")
            val data = output.createElement("data")
            data.setAttribute("encoding", "base64")
            if (roomAssets == null) {
                data.textContent = Base64.getEncoder().encodeToString(bytes)
            } else {
                data.setAttribute("compression", "zlib")
                val compressed = ByteArrayOutputStream()
                java.util.zip.DeflaterOutputStream(compressed).use { it.write(bytes) }
                data.textContent = Base64.getEncoder().encodeToString(compressed.toByteArray())
            }
            layer.appendChild(data)
            map.appendChild(layer)
        }
        require("ground" in names) { AoiText.text("veil.nativeprojection.f36ffddc") }
        if ("items" !in names) {
            val layer = output.createElement("layer")
            layer.setAttribute("name", "Items")
            layer.setAttribute("width", width.toString())
            layer.setAttribute("height", height.toString())
            val data = output.createElement("data")
            data.setAttribute("encoding", "base64")
            data.textContent = Base64.getEncoder().encodeToString(ByteArray(width * height * 4))
            layer.appendChild(data)
            map.appendChild(layer)
        }
        val transformer = transformer()
        Files.newOutputStream(destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use {
            transformer.transform(DOMSource(output), StreamResult(it))
        }
        return destination.toAbsolutePath().normalize()
    }

    private fun validateRoomTilesetPng(bytes: ByteArray) {
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        require(bytes.size in 24..MapArchive.MAX_FILE && signature.indices.all { bytes[it] == signature[it] }) {
            "AOI room tilesets require bounded PNG assets"
        }
        val dimensions = ByteBuffer.wrap(bytes, 16, 8)
        val width = dimensions.int
        val height = dimensions.int
        require(width in 1..8192 && height in 1..8192 && width.toLong() * height <= 16_777_216)
    }

    private fun readLayer(layer: Element, count: Int): ByteArray {
        val data = children(layer, "data").singleOrNull() ?: error(AoiText.text("veil.nativeprojection.964c118b"))
        val expected = count * 4
        val raw = when (data.getAttribute("encoding")) {
            "base64" -> Base64.getMimeDecoder().decode(data.textContent)

            "csv" -> {
                val values = data.textContent.trim().split(',').map { it.trim() }
                require(values.size == count) { AoiText.text("veil.nativeprojection.829e1ed0") }
                ByteBuffer.allocate(expected).order(ByteOrder.LITTLE_ENDIAN).apply {
                    values.forEach { putInt(it.toLong().also { v -> require(v in 0..0xffffffffL) }.toInt()) }
                }.array()
            }

            "" -> ByteBuffer.allocate(expected).order(ByteOrder.LITTLE_ENDIAN).apply {
                val tiles = children(data, "tile")
                require(tiles.size == count) { AoiText.text("veil.nativeprojection.829e1ed0") }
                tiles.forEach { tile ->
                    val gid = tile.getAttribute("gid").toLong().also { value -> require(value in 0..0xffffffffL) }
                    putInt(gid.toInt())
                }
            }.array()

            else -> error(AoiText.text("veil.nativeprojection.4c5f5590"))
        }
        val stream = when (data.getAttribute("compression")) {
            "" -> ByteArrayInputStream(raw)
            "gzip" -> GZIPInputStream(ByteArrayInputStream(raw))
            "zlib" -> InflaterInputStream(ByteArrayInputStream(raw))
            else -> error(AoiText.text("veil.nativeprojection.a0a26918"))
        }
        return DataInputStream(stream).use {
            val decoded = ByteArray(expected)
            it.readFully(decoded)
            require(it.read() == -1) { AoiText.text("veil.nativeprojection.52302f72") }
            decoded
        }
    }

    /**
     * Tile sets are looked up by name under `tilesets/`, exactly as the game does it. The reference
     * in the map is not a path relative to the map, so resolving it that way loses the map.
     */
    private fun resolveTileset(assets: Path, source: String): Path {
        val root = assets.toAbsolutePath().normalize()
        return MapArchive.tilesetCandidates(source).map { root.resolve(it).normalize() }.firstOrNull {
            it.startsWith(root) && Files.isRegularFile(it) && it.toRealPath().startsWith(root.toRealPath())
        } ?: error(AoiText.text("veil.nativeprojection.29fc79a4", source))
    }

    private fun parse(path: Path): Document {
        require(Files.size(path) <= MAX_XML_BYTES) { AoiText.text("veil.nativeprojection.91ca1f43") }
        return Files.newInputStream(path).use { factory().newDocumentBuilder().parse(it) }
    }

    private fun factory() = harden(DocumentBuilderFactory.newInstance())

    private fun transformer(): Transformer {
        val factory = harden(TransformerFactory.newInstance())
        return factory.newTransformer().apply { setOutputProperty(OutputKeys.ENCODING, "UTF-8") }
    }

    private fun children(element: Element, tag: String): List<Element> = buildList {
        val nodes = element.childNodes
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node is Element && node.tagName == tag) add(node)
        }
    }

    private fun properties(element: Element) = children(element, "properties").flatMap { children(it, "property") }
    private fun propertyValue(property: Element): String =
        if (property.hasAttribute("value")) property.getAttribute("value") else property.textContent
    private fun copyAttributes(from: Element, to: Element, vararg names: String) {
        names.forEach { if (from.hasAttribute(it)) to.setAttribute(it, from.getAttribute(it)) }
    }

    private fun addProperty(document: Document, parent: Element, name: String, value: String) {
        val container = children(parent, "properties").firstOrNull()
            ?: document.createElement("properties").also { parent.appendChild(it) }
        val property = document.createElement("property")
        property.setAttribute("name", name)
        property.setAttribute("value", value)
        container.appendChild(property)
    }
}

/**
 * Asks a parser for only what it can be asked for.
 *
 * <p>What a factory accepts is the platform's own choice: the secure-processing feature and the
 * external-access attributes belong to a desktop JAXP, and the one Android carries refuses both by
 * name, which is enough to leave a map unread. Each request is therefore made on its own and left
 * out where it is not understood. The parser on Android resolves no external entity of its own, and
 * the documents a map is read from are the maps this client already carries.</p>
 */
internal fun harden(factory: DocumentBuilderFactory): DocumentBuilderFactory = factory.apply {
    guard { isXIncludeAware = false }
    guard { isExpandEntityReferences = false }
    guard { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
    guard { setFeature(DISALLOW_DOCTYPE, true) }
    guard { setFeature("http://xml.org/sax/features/external-general-entities", false) }
    guard { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    guard { setAttribute(EXTERNAL_ACCESS_PROPERTY + "accessExternalDTD", "") }
    guard { setAttribute(EXTERNAL_ACCESS_PROPERTY + "accessExternalSchema", "") }
}

/** The same, for the factory that writes the terrain a match is played on. */
internal fun harden(factory: TransformerFactory): TransformerFactory = factory.apply {
    guard { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
    guard { setAttribute(EXTERNAL_ACCESS_PROPERTY + "accessExternalDTD", "") }
    guard { setAttribute(EXTERNAL_ACCESS_PROPERTY + "accessExternalStylesheet", "") }
}

private const val DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
private const val EXTERNAL_ACCESS_PROPERTY = "http://javax.xml.XMLConstants/property/"

/** @return whether the factory took the request, which a platform is free to refuse */
private inline fun guard(request: () -> Unit): Boolean = runCatching(request).isSuccess
