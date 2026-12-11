/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("CAST_NEVER_SUCCEEDS")

package io.github.rwpp.game.sandbox

import android.graphics.PointF
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.ai.AI
import com.corrodinggames.rts.game.units.EditorUnit
import com.corrodinggames.rts.game.units.EditorUnitTab
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.TerrainTiler
import com.corrodinggames.rts.game.units.TerrainType
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.buildings.FactoryInterface
import com.corrodinggames.rts.game.units.buildings.NukeLauncher
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.sandbox.SandboxAttachmentHostInfo
import io.github.rwpp.api.game.sandbox.SandboxAttachmentSlotInfo
import io.github.rwpp.api.game.sandbox.SandboxAttachmentSnapshot
import io.github.rwpp.api.game.sandbox.SandboxAttachmentUnitInfo
import io.github.rwpp.api.game.sandbox.SandboxEditor
import io.github.rwpp.api.game.sandbox.SandboxEditorState
import io.github.rwpp.api.game.sandbox.SandboxModReloadResult
import io.github.rwpp.api.game.sandbox.SandboxTeamInfo
import io.github.rwpp.api.game.sandbox.SandboxTerrainBrush
import io.github.rwpp.api.game.sandbox.SandboxUnitEditTarget as ApiSandboxUnitEditTarget
import io.github.rwpp.api.game.sandbox.SandboxUnitField
import io.github.rwpp.api.game.sandbox.SandboxUnitFieldValue as ApiSandboxUnitFieldValue
import io.github.rwpp.api.game.sandbox.SandboxUnitResourceEdit as ApiSandboxUnitResourceEdit
import io.github.rwpp.api.game.sandbox.SandboxUnitResourceField as ApiSandboxUnitResourceField
import io.github.rwpp.api.game.sandbox.SandboxUnitSnapshot
import io.github.rwpp.api.game.sandbox.SandboxUnitTypeInfo
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.map.TerrainTilerWriteCapture
import io.github.rwpp.game.map.writeSandboxMapWithTerrain
import io.github.rwpp.mixin.sandbox.SandboxModReloadMixin
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Default client/host implementation of [SandboxEditor] backed by RWPP's deterministic sandbox
 * command queue, terrain tiler capture/TMX patcher, mod hot-reload hook, and native EditorUnit hooks.
 */
internal class SandboxEditorImpl : SandboxEditor {

    override fun isLocalSandboxAllowed(): Boolean {
        val engine = GameEngine.getInstance() ?: return false
        return sandboxUnitDataUiAllowed(engine)
    }

    override fun isNativeEditorAllowed(): Boolean {
        val engine = GameEngine.getInstance() ?: return false
        return sandboxNativeEditorActionsAllowed(engine)
    }

    override var forceBuildEnabled: Boolean
        get() = runCatching { appKoin.get<Settings>().sandboxForceBuild }.getOrDefault(false)
        set(value) {
            runCatching { appKoin.get<Settings>().sandboxForceBuild = value }
        }

    override suspend fun getState(): SandboxEditorState = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance()
        val map = engine?.map
        val aiTeams = liveTeams().filterIsInstance<AI>()
        val editorAiFrozen = (engine?.interfaceEngine as? NativeSandboxTerrainInterfaceAccess)
            ?.rwppTerrainEditor()
            ?.takeUnless { it.dead || it.removed }
            ?.let { (it as? NativeSandboxTerrainTabAccess)?.rwppAiFrozen() }
            ?: false
        val allFrozen = if (aiTeams.isNotEmpty()) {
            aiTeams.all { it.aiUpdatePaused || it.aiDelayTimer > 0f }
        } else {
            editorAiFrozen
        }
        val trackedTerrain = map != null && runCatching {
            val snap = TerrainTilerWriteCapture.snapshotFor(map)
            snap != null && snap.layers.isNotEmpty()
        }.getOrDefault(false)
        SandboxEditorState(
            localSandboxAllowed = engine != null && sandboxUnitDataUiAllowed(engine),
            nativeEditorAllowed = engine != null && sandboxNativeEditorActionsAllowed(engine),
            debugEditorMode = engine?.debugEditorMode == true,
            forceBuildEnabled = forceBuildEnabled,
            paused = engine?.isGamePaused() == true || engine?.gameSpeed == 0f,
            gameSpeed = engine?.gameSpeed ?: 1f,
            fogOfWarEnabled = map?.fogOfWarEnabled == true,
            fogRevealedAll = map?.fogRevealedAll == true,
            debugInfoEnabled = engine?.debugTempMode == true,
            aiDebugEnabled = AI.debugDrawEnabled,
            triggerDebugEnabled = engine?.PENDING_bn == true,
            allAiFrozen = allFrozen,
            activePlayerTeamId = engine?.playerTeam?.teamId ?: -1,
            hasTrackedTerrainEdits = trackedTerrain,
            hasUnitDataEdits = hasSandboxUnitDataEdits(map),
        )
    }

    override suspend fun setDebugEditorMode(enabled: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine) && !(engine.isSinglePlayer && !engine.networkEngine.networked && !engine.replayEngine.isPlayingReplay)) {
            return@withContext false
        }
        engine.debugEditorMode = enabled
        true
    }

    override suspend fun setPaused(paused: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxNativeEditorActionsAllowed(engine)) return@withContext false
        if (sandboxUnitDataUiAllowed(engine)) {
            engine.gameSpeed = if (paused) 0f else 1f
            if (!paused && engine.gamePaused) engine.gamePaused = false
            InterfaceEngine.markUiDirty()
            return@withContext true
        }
        val room = runCatching { appKoin.get<Game>().gameRoom }.getOrNull()
        if (room != null) {
            room.pauseOrResumeGame(paused)
        } else {
            engine.gamePaused = paused
        }
        true
    }

    override suspend fun setGameSpeed(speed: Float): Boolean = withContext(GameMainDispatcher) {
        if (!speed.isFinite() || speed <= 0f || speed > 64f) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        engine.gameSpeed = speed
        true
    }

    override suspend fun setFogOfWarEnabled(enabled: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val map = engine.map ?: return@withContext false
        map.fogOfWarEnabled = enabled
        map.resetSmoothFogCaches()
        true
    }

    override suspend fun revealAllFog(revealed: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val map = engine.map ?: return@withContext false
        map.fogRevealedAll = revealed
        map.resetSmoothFogCaches()
        true
    }

    override suspend fun setDebugInfoEnabled(enabled: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxNativeEditorActionsAllowed(engine)) return@withContext false
        engine.debugTempMode = enabled
        true
    }

    override suspend fun setAiDebugEnabled(enabled: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxNativeEditorActionsAllowed(engine)) return@withContext false
        AI.debugDrawEnabled = enabled
        true
    }

    override suspend fun setTriggerDebugEnabled(enabled: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxNativeEditorActionsAllowed(engine)) return@withContext false
        engine.PENDING_bn = enabled
        true
    }

    override suspend fun resetStats(): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        engine.statsHandler?.resetStats()
        true
    }

    override suspend fun listUnitTypes(): List<SandboxUnitTypeInfo> = withContext(GameMainDispatcher) {
        sandboxLoadedUnitTypes()
            .mapNotNull(::toUnitTypeInfo)
            .distinctBy { it.internalName }
            .sortedWith(compareBy<SandboxUnitTypeInfo> { it.displayName.lowercase() }.thenBy { it.internalName })
    }

    override suspend fun inspectUnits(unitIds: List<Long>): SandboxUnitSnapshot? = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext null
        val units = resolveSandboxEditableUnits(unitIds)
        val internal = sandboxUnitDataSnapshot(engine, units) ?: return@withContext null
        internal.toApiSnapshot()
    }

    override suspend fun inspectSelectedUnits(): SandboxUnitSnapshot? = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext null
        val selected = engine.interfaceEngine?.selectedUnits ?: return@withContext null
        val units = ArrayList<GameUnit>(selected.size)
        for (index in 0 until selected.size) {
            val unit = selected[index] as? GameUnit ?: continue
            units += unit
        }
        val internal = sandboxUnitDataSnapshot(engine, units) ?: return@withContext null
        internal.toApiSnapshot()
    }

    override suspend fun getUnitField(unitId: Long, field: SandboxUnitField): Float? = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext null
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext null
        val unit = resolveSandboxEditableUnits(listOf(unitId)).singleOrNull() ?: return@withContext null
        sandboxReadUnitData(unit, field.toInternalField())
    }

    override suspend fun setUnitOwner(unitIds: List<Long>, teamId: Int): Boolean = withContext(GameMainDispatcher) {
        if (teamId !in 0..99 || safeTeam(teamId) == null) return@withContext false
        queueSandboxUnitEdit(unitIds.distinct(), SANDBOX_OWNER_ACTION_BASE + teamId, 0f)
    }

    override suspend fun setUnitAllianceGroup(unitIds: List<Long>, allianceGroup: Int): Boolean =
        withContext(GameMainDispatcher) {
            if (allianceGroup !in 0..4) return@withContext false
            queueSandboxUnitEdit(unitIds.distinct(), SANDBOX_ALLIANCE_ACTION_BASE + allianceGroup, 0f)
        }

    override suspend fun editUnitData(
        unitIds: List<Long>,
        fields: Map<SandboxUnitField, Float>,
        localResources: List<ApiSandboxUnitResourceEdit>,
    ): Boolean = withContext(GameMainDispatcher) {
        if (fields.isEmpty() && localResources.isEmpty()) return@withContext false
        val selectionIds = unitIds.distinct()
        val internalEdits = LinkedHashMap<SandboxUnitDataField, Float>(fields.size)
        for ((apiField, value) in fields) {
            val internalField = apiField.toInternalField()
            if (internalField.accepts(value)) internalEdits[internalField] = value
        }
        var queued = false
        for (field in sandboxUnitDataApplyOrder) {
            val value = internalEdits[field] ?: continue
            if (queueSandboxUnitEdit(selectionIds, field.commandId, value)) queued = true
        }
        for ((internalName, value) in localResources) {
            val payload = sandboxSplitResourceAmount(value) ?: continue
            val applicable = resolveSandboxEditableUnits(selectionIds).filterIsInstance<CustomUnit>()
                .filter { sandboxCanApplyUnitResource(it, internalName) }
            if (applicable.isNotEmpty()) {
                if (queueSandboxUnitEdit(
                        applicable.map { it.id },
                        sandboxUnitResourceActionId(internalName),
                        payload.commandFloat,
                        payload.commandStepRate,
                        payload.targetPointX,
                        payload.targetPointY,
                    )
                ) {
                    queued = true
                }
            }
        }
        queued
    }

    override suspend fun setUnitPosition(
        unitIds: List<Long>,
        x: Float,
        y: Float,
        height: Float?,
    ): Boolean = withContext(GameMainDispatcher) {
        if (!x.isFinite() || !y.isFinite() || (height != null && !height.isFinite())) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val targets = resolveSandboxEditableUnits(unitIds)
        if (targets.isEmpty()) return@withContext false
        for (unit in targets) {
            unit.x = x
            unit.y = y
            if (height != null) unit.height = height
            if (unit.isBuilding()) engine.pathEngine?.updateUnitCosts(unit)
        }
        InterfaceEngine.markUiDirty()
        true
    }

    override suspend fun spawnUnit(
        unitTypeName: String,
        teamId: Int,
        x: Float,
        y: Float,
        count: Int,
        angle: Float?,
    ): List<Long> = withContext(GameMainDispatcher) {
        if (unitTypeName.isBlank() || count !in 1..512 || !x.isFinite() || !y.isFinite()) return@withContext emptyList()
        if (angle != null && !angle.isFinite()) return@withContext emptyList()
        val engine = GameEngine.getInstance() ?: return@withContext emptyList()
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext emptyList()
        val team = safeTeam(teamId) ?: return@withContext emptyList()
        val type = resolveUnitType(unitTypeName) ?: return@withContext emptyList()
        val created = ArrayList<Long>(count)
        for (index in 0 until count) {
            val unit = runCatching { type.createUnit() }.getOrNull() ?: continue
            val spread = if (count > 1) ((index % 8) - 3.5f) * 6f else 0f
            val spreadY = if (count > 1) ((index / 8) - (count / 16f)) * 6f else 0f
            unit.x = x + spread
            unit.y = y + spreadY
            unit.setTeamDirect(team)
            Team.addUnitToCache(unit)
            if (angle != null && unit is OrderableUnit) unit.setAngle(angle)
            if (unit is OrderableUnit && unit.isBuilding()) {
                engine.pathEngine?.updateUnitCosts(unit)
            }
            created += unit.id
        }
        if (created.isNotEmpty()) InterfaceEngine.markUiDirty()
        created
    }

    override suspend fun cloneUnits(
        unitIds: List<Long>,
        offsetX: Float,
        offsetY: Float,
    ): List<Long> = withContext(GameMainDispatcher) {
        if (!offsetX.isFinite() || !offsetY.isFinite()) return@withContext emptyList()
        val engine = GameEngine.getInstance() ?: return@withContext emptyList()
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext emptyList()
        val sources = resolveSandboxEditableUnits(unitIds)
            .filterNot { it.isBuilding() || it.transportedBy != null || it.attachedToUnit != null }
        if (sources.isEmpty()) return@withContext emptyList()
        val created = ArrayList<Long>(sources.size)
        for (source in sources) {
            val type = source.unitTypeInterface ?: continue
            val team = source.team ?: continue
            val clone = runCatching { type.createUnit() }.getOrNull() ?: continue
            clone.x = source.x + offsetX
            clone.y = source.y + offsetY
            clone.height = source.height
            clone.setTeamDirect(team)
            Team.addUnitToCache(clone)
            if (clone is OrderableUnit) clone.setAngle(source.angle)
            created += clone.id
        }
        if (created.isNotEmpty()) InterfaceEngine.markUiDirty()
        created
    }

    override suspend fun killUnits(unitIds: List<Long>): Int = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext 0
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext 0
        val targets = resolveSandboxEditableUnits(unitIds)
            .filter { it.transportedBy == null && it.attachedToUnit == null }
        for (unit in targets) {
            unit.hp = -1f
        }
        if (targets.isNotEmpty()) InterfaceEngine.markUiDirty()
        targets.size
    }

    override suspend fun removeUnits(unitIds: List<Long>): Int = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext 0
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext 0
        val targets = resolveSandboxEditableUnits(unitIds)
            .filter { it.transportedBy == null && it.attachedToUnit == null }
        for (unit in targets) {
            val wasBuilding = unit.isBuilding()
            unit.killAndRemove()
            if (wasBuilding) engine.pathEngine?.updateUnitCosts(unit)
        }
        if (targets.isNotEmpty()) InterfaceEngine.markUiDirty()
        targets.size
    }

    override suspend fun finishBuildQueues(unitIds: List<Long>): Int = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext 0
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext 0
        val targets = resolveSandboxEditableUnits(unitIds)
        var updated = 0
        for (unit in targets) {
            var touched = false
            if (unit.buildProgress < 1f) {
                unit.setBuildProgress(1f)
                touched = true
            }
            val factory = unit as? FactoryInterface
            if (factory != null && !factory.isQueueEmpty) {
                factory.resetBuildQueue()
                touched = true
            }
            if (touched) updated++
        }
        if (updated > 0) InterfaceEngine.markUiDirty()
        updated
    }

    override suspend fun launchNukeAt(x: Float, y: Float, teamId: Int?): Boolean = withContext(GameMainDispatcher) {
        if (!x.isFinite() || !y.isFinite()) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val team = teamId?.let(::safeTeam) ?: engine.playerTeam ?: return@withContext false
        val carrier = EditorUnit(true).apply {
            this.x = x
            this.y = y
            setTeamDirect(team)
        }
        val projectile = NukeLauncher.createNukeProjectile(carrier, x, y, x, y) ?: return@withContext false
        projectile.height = 100f
        projectile.sourceUnit = null
        true
    }

    override suspend fun inspectAttachments(hostUnitIds: List<Long>): SandboxAttachmentSnapshot? =
        withContext(GameMainDispatcher) {
            val engine = GameEngine.getInstance() ?: return@withContext null
            if (!sandboxUnitDataUiAllowed(engine)) return@withContext null
            val requestedHostIds = hostUnitIds.distinct().toSet()
            if (requestedHostIds.isEmpty()) return@withContext null
            val units = sandboxNativeUnitListSnapshot(GameUnit.unitList)
                .filterIsInstance<OrderableUnit>()
                .filterNot { it.dead || it is EditorUnit }
                .distinctBy { it.id }
            val eligibleHostIds = sandboxSelectedAttachmentHostIds(units.map { it.id }, requestedHostIds)
            val hosts = units.asSequence()
                .filter { it.id in eligibleHostIds }
                .filterIsInstance<CustomUnit>()
                .mapNotNull { host ->
                    val slots = sandboxAttachmentSlotOptions(host)
                    if (slots.isEmpty()) null else SandboxAttachmentHostInfo(
                        id = host.id,
                        label = sandboxUnitLabel(host),
                        slots = slots.map {
                            SandboxAttachmentSlotInfo(
                                index = it.index,
                                name = it.name,
                                occupiedUnitId = it.occupiedUnitId,
                                occupiedUnitName = it.occupiedUnitName,
                            )
                        },
                    )
                }.toList()
            val existing = units.map { unit ->
                SandboxAttachmentUnitInfo(
                    id = unit.id,
                    label = sandboxUnitLabel(unit),
                    typeName = runCatching { unit.unitTypeInterface?.internalName }.getOrNull().orEmpty(),
                )
            }
            val unitsById = units.associateBy { it.id }
            val types = sandboxLoadedUnitTypes()
                .mapNotNull(::toUnitTypeInfo)
                .distinctBy { it.internalName }
                .sortedWith(compareBy<SandboxUnitTypeInfo> { it.displayName.lowercase() }.thenBy { it.internalName })
            SandboxAttachmentSnapshot(
                hosts = hosts,
                unattachedUnits = existing.filter { option ->
                    unitsById[option.id]?.attachedToUnit == null && unitsById[option.id]?.transportedBy == null
                },
                attachedUnits = existing.filter { option ->
                    unitsById[option.id]?.attachedToUnit != null
                },
                unitTypes = types,
            )
        }

    override suspend fun attachExistingUnit(hostId: Long, slotIndex: Int, childId: Long): Boolean =
        withContext(GameMainDispatcher) {
            val slotPayload = sandboxAttachmentSlotPayload(slotIndex) ?: return@withContext false
            val engine = GameEngine.getInstance() ?: return@withContext false
            if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
            val host = resolveSandboxEditableUnits(listOf(hostId)).singleOrNull() as? CustomUnit
                ?: return@withContext false
            val child = resolveSandboxEditableUnits(listOf(childId)).singleOrNull() ?: return@withContext false
            if (sandboxAttachmentRejection(host, child) != SandboxAttachmentRejection.NONE) return@withContext false
            if (sandboxEmptyAttachmentSlot(host, slotIndex) == null) return@withContext false

            val command = (engine.interfaceEngine as NativeSandboxEditorCommandAccess).rwppCreatePlayerCommand()
            val payload = command as NativeSandboxEditorPayloadAccess
            payload.rwppCommandUnits().clear()
            payload.rwppPendingUnitIds().clear()
            command.addUnit(child)
            command.targetUnit = host
            command.hasSystemAction = true
            command.systemActionId = SANDBOX_ATTACH_EXISTING_ACTION
            command.changeStepRate = 0f
            command.PENDING_systemCommandFloat = slotPayload
            markSandboxUnitDataEdited(engine.map)
            true
        }

    override suspend fun spawnAndAttachUnit(hostId: Long, slotIndex: Int, unitTypeName: String): Boolean =
        withContext(GameMainDispatcher) {
            val typeName = unitTypeName.takeIf(String::isNotBlank) ?: return@withContext false
            val slotPayload = sandboxAttachmentSlotPayload(slotIndex) ?: return@withContext false
            val engine = GameEngine.getInstance() ?: return@withContext false
            if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
            val host = resolveSandboxEditableUnits(listOf(hostId)).singleOrNull() as? CustomUnit
                ?: return@withContext false
            if (sandboxEmptyAttachmentSlot(host, slotIndex) == null) return@withContext false
            val type = resolveUnitType(typeName) ?: return@withContext false

            val command = (engine.interfaceEngine as NativeSandboxEditorCommandAccess).rwppCreatePlayerCommand()
            val payload = command as NativeSandboxEditorPayloadAccess
            payload.rwppCommandUnits().clear()
            payload.rwppPendingUnitIds().clear()
            command.targetUnit = host
            command.setBuildWaypoint(host.x, host.y, type, 0)
            command.hasSystemAction = true
            command.systemActionId = SANDBOX_ATTACH_SPAWN_ACTION
            command.changeStepRate = 0f
            command.PENDING_systemCommandFloat = slotPayload
            markSandboxUnitDataEdited(engine.map)
            true
        }

    override suspend fun detachUnit(childId: Long): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val child = runCatching { GameObject.getOrderableUnitFromId(childId, true) }
            .getOrNull()?.takeIf { it.id == childId && it !is EditorUnit } ?: return@withContext false
        if (child.attachedToUnit == null) return@withContext false
        val command = (engine.interfaceEngine as NativeSandboxEditorCommandAccess).rwppCreatePlayerCommand()
        val payload = command as NativeSandboxEditorPayloadAccess
        payload.rwppCommandUnits().clear()
        payload.rwppPendingUnitIds().clear()
        command.targetUnit = child
        command.hasSystemAction = true
        command.systemActionId = SANDBOX_DETACH_ACTION
        command.changeStepRate = 0f
        command.PENDING_systemCommandFloat = 0f
        markSandboxUnitDataEdited(engine.map)
        true
    }

    override suspend fun detachSlot(hostId: Long, slotIndex: Int): Boolean = withContext(GameMainDispatcher) {
        val slotPayload = sandboxAttachmentSlotPayload(slotIndex) ?: return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val host = resolveSandboxEditableUnits(listOf(hostId)).singleOrNull() as? CustomUnit
            ?: return@withContext false
        val slot = host.getAttachmentSlotById(slotIndex.toShort()) ?: return@withContext false
        if (host.getUnitInAttachmentSlot(slot) == null) return@withContext false
        val command = (engine.interfaceEngine as NativeSandboxEditorCommandAccess).rwppCreatePlayerCommand()
        val payload = command as NativeSandboxEditorPayloadAccess
        payload.rwppCommandUnits().clear()
        payload.rwppPendingUnitIds().clear()
        command.targetUnit = host
        command.hasSystemAction = true
        command.systemActionId = SANDBOX_DETACH_SLOT_ACTION
        command.changeStepRate = 0f
        command.PENDING_systemCommandFloat = slotPayload
        markSandboxUnitDataEdited(engine.map)
        true
    }

    override suspend fun listTeams(): List<SandboxTeamInfo> = withContext(GameMainDispatcher) {
        liveTeams().map(::toTeamInfo)
    }

    override suspend fun setTeamCredits(teamId: Int, credits: Double): Boolean = withContext(GameMainDispatcher) {
        if (!credits.isFinite()) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val team = safeTeam(teamId) ?: return@withContext false
        team.credits = credits
        InterfaceEngine.markUiDirty()
        true
    }

    override suspend fun addTeamCredits(teamId: Int, delta: Double): Boolean = withContext(GameMainDispatcher) {
        if (!delta.isFinite()) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val team = safeTeam(teamId) ?: return@withContext false
        val updated = team.credits + delta
        if (!updated.isFinite()) return@withContext false
        team.credits = updated
        InterfaceEngine.markUiDirty()
        true
    }

    override suspend fun setTeamAllianceGroup(teamId: Int, allianceGroup: Int): Boolean =
        withContext(GameMainDispatcher) {
            if (allianceGroup !in 0..4) return@withContext false
            val engine = GameEngine.getInstance() ?: return@withContext false
            if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
            val team = safeTeam(teamId) ?: return@withContext false
            team.allyTeam = allianceGroup
            team.explicitAllyTeam = true
            runCatching {
                engine.networkEngine?.updateTeamStatuses()
                engine.networkEngine?.markPlayerListDirty()
            }
            InterfaceEngine.markUiDirty()
            true
        }

    override suspend fun setActivePlayerTeam(teamId: Int): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val team = safeTeam(teamId)?.takeUnless { it.isSpectator() } ?: return@withContext false
        engine.playerTeam = team
        InterfaceEngine.markUiDirty()
        true
    }

    override suspend fun setAiFrozen(teamId: Int, frozen: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val ai = safeTeam(teamId) as? AI ?: return@withContext false
        if (!frozen) ai.aiUpdatePaused = false
        ai.aiDelayTimer = if (frozen) Float.MAX_VALUE else 0f
        InterfaceEngine.markUiDirty()
        true
    }

    override suspend fun setAllAiFrozen(frozen: Boolean): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val ais = liveTeams().filterIsInstance<AI>()
        for (ai in ais) {
            if (!frozen) ai.aiUpdatePaused = false
            ai.aiDelayTimer = if (frozen) Float.MAX_VALUE else 0f
        }
        val ui = engine.interfaceEngine
        val access = ui as NativeSandboxTerrainInterfaceAccess
        val editor = access.rwppTerrainEditor()?.takeUnless { it.dead || it.removed }
            ?: if (engine.debugEditorMode) {
                EditorUnit(false).also {
                    it.setTeamDirect(engine.playerTeam)
                    access.rwppSetTerrainEditor(it)
                }
            } else {
                null
            }
        (editor as? NativeSandboxTerrainTabAccess)?.rwppSetAiFrozen(frozen)
        InterfaceEngine.markUiDirty()
        ais.isNotEmpty() || editor != null
    }

    override suspend fun openTerrainEditor(): Boolean = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        engine.debugEditorMode = true
        val ui = engine.interfaceEngine
        val access = ui as NativeSandboxTerrainInterfaceAccess
        val editor = access.rwppTerrainEditor()?.takeUnless { it.dead || it.removed }
            ?: EditorUnit(false).also {
                it.setTeamDirect(engine.playerTeam)
                access.rwppSetTerrainEditor(it)
            }
        (editor as NativeSandboxTerrainTabAccess).rwppSetTerrainTab(EditorUnitTab.terrain)
        ui.cancelActiveAction()
        ui.clearUnitSelection()
        ui.selectUnit(editor)
        true
    }

    override suspend fun paintTerrain(
        brush: SandboxTerrainBrush,
        worldX: Float,
        worldY: Float,
    ): Boolean = withContext(GameMainDispatcher) {
        if (!worldX.isFinite() || !worldY.isFinite()) return@withContext false
        val engine = GameEngine.getInstance() ?: return@withContext false
        if (!sandboxUnitDataUiAllowed(engine)) return@withContext false
        val map = engine.map ?: return@withContext false
        val nativeBrush = when (brush) {
            SandboxTerrainBrush.GRASS -> TerrainType.grass
            SandboxTerrainBrush.SEA -> TerrainType.sea
            SandboxTerrainBrush.SAND -> TerrainType.sand
            SandboxTerrainBrush.DUST -> TerrainType.dust
        }
        TerrainTilerWriteCapture.withScope(map) {
            TerrainTiler.a(nativeBrush, PointF(worldX, worldY))
        }
        true
    }

    override suspend fun hasTrackedTerrainEdits(): Boolean = withContext(GameMainDispatcher) {
        val map = GameEngine.getInstance()?.map ?: return@withContext false
        runCatching {
            val snap = TerrainTilerWriteCapture.snapshotFor(map)
            snap != null && snap.layers.isNotEmpty()
        }.getOrDefault(false)
    }

    override suspend fun exportMapTmx(sourceTmx: ByteArray): Result<ByteArray> = withContext(GameMainDispatcher) {
        runCatching {
            val engine = checkNotNull(GameEngine.getInstance()) { "GameEngine is unavailable" }
            check(sandboxUnitDataUiAllowed(engine)) { "TMX export is only available in local sandbox mode" }
            val map = checkNotNull(engine.map) { "No active map is loaded" }
            val out = ByteArrayOutputStream(sourceTmx.size.coerceAtLeast(4096))
            writeSandboxMapWithTerrain(map, ByteArrayInputStream(sourceTmx), out)
            out.toByteArray()
        }
    }

    override suspend fun saveGameAsRwSave(saveName: String): Result<String> = withContext(GameMainDispatcher) {
        runCatching {
            val engine = checkNotNull(GameEngine.getInstance()) { "GameEngine is unavailable" }
            val cleanName = saveName.trim().removeSuffix(".rwsave")
            require(
                cleanName.isNotBlank() &&
                    cleanName.length <= 80 &&
                    cleanName.none { it.isISOControl() || it in "\\/:*?\"<>|." }
            ) { "Invalid save name: $saveName" }
            engine.gameSaver.autoSaveGame(cleanName, false)
            val savedFile = engine.gameSaver.getSaveFile("$cleanName.rwsave", false)
            check(savedFile != null && savedFile.length() > 0L) {
                "Failed to write save file $cleanName.rwsave"
            }
            runCatching { appKoin.get<Game>().invalidateMapCatalog() }
            savedFile.absolutePath
        }
    }

    override suspend fun reloadMods(activeUnitsOnly: Boolean): SandboxModReloadResult = withContext(GameMainDispatcher) {
        val engine = GameEngine.getInstance()
            ?: return@withContext SandboxModReloadResult(reloaded = false, usedFullReload = false)
        if (!sandboxUnitDataUiAllowed(engine) || EditorUnit.isRecordingOrPlaying()) {
            return@withContext SandboxModReloadResult(reloaded = false, usedFullReload = false)
        }
        val modManager = engine.modManager
        if (modManager.countEnabledOrErrored() == 0) {
            return@withContext SandboxModReloadResult(reloaded = false, usedFullReload = false)
        }
        val useFullReload = !activeUnitsOnly || modManager.countErroredEnabledMods() > 0
        val (_, warnings) = SandboxModReloadMixin.withAlertCapture {
            modManager.reloadModDataInternal(true, !useFullReload)
            for (team in liveTeams()) {
                if (team is AI) team.resetUnitMixes()
            }
        }
        SandboxModReloadResult(
            reloaded = true,
            usedFullReload = useFullReload,
            warnings = warnings,
        )
    }

    private fun safeTeam(id: Int): Team? {
        if (id < 0 || id >= Team.totalTeamSlots) return null
        return Team.getTeam(id)
    }

    private fun liveTeams(): List<Team> = runCatching {
        Team.getTeams().filterIsInstance<Team>().filter { it.teamId >= 0 && !it.isSpectator() }
    }.getOrDefault(emptyList())

    private fun toTeamInfo(team: Team): SandboxTeamInfo {
        val ai = team as? AI
        return SandboxTeamInfo(
            id = team.teamId,
            name = team.name?.takeIf(String::isNotBlank) ?: "Team ${team.teamId + 1}",
            allianceGroup = team.allyTeam.coerceIn(0, 4),
            credits = team.credits,
            isAi = ai != null,
            isAiPaused = ai != null && (ai.aiUpdatePaused || ai.aiDelayTimer > 0f),
            isDefeated = team.defeated || team.wipedOut || team.eliminated,
            colorArgb = team.color or 0xFF000000.toInt(),
        )
    }

    private fun toUnitTypeInfo(type: UnitTypeInterface): SandboxUnitTypeInfo? = runCatching {
        val internalName = type.internalName
        if (internalName.isBlank()) return@runCatching null
        SandboxUnitTypeInfo(
            internalName = internalName,
            displayName = type.displayName.ifBlank { internalName },
            isBuilding = type.isBuilding,
            isCustom = type is CustomUnitMetadata,
            price = type.priceValue,
        )
    }.getOrNull()

    private fun resolveUnitType(internalName: String): UnitTypeInterface? =
        sandboxLoadedUnitTypes().singleOrNull {
            runCatching { it.internalName == internalName }.getOrDefault(false)
        }

    private fun SandboxUnitDataSnapshot.toApiSnapshot(): SandboxUnitSnapshot {
        val teamInfos = liveTeams().associateBy { it.teamId }
        val apiTeams = teams.map { opt ->
            teamInfos[opt.id]?.let(::toTeamInfo) ?: SandboxTeamInfo(
                id = opt.id,
                name = opt.name,
                allianceGroup = 0,
                credits = 0.0,
                isAi = false,
                isAiPaused = false,
                isDefeated = false,
                colorArgb = 0xFFFFFFFF.toInt(),
            )
        }
        return SandboxUnitSnapshot(
            selectionIds = selectionIds,
            editableCount = editableCount,
            teams = apiTeams,
            ownerId = ownerId,
            allianceGroup = allianceGroup,
            hp = hp,
            maxHp = maxHp,
            shield = shield,
            maxShield = maxShield,
            energy = energy,
            buildProgress = buildProgress,
            editTargets = editTargets.map { target ->
                ApiSandboxUnitEditTarget(
                    key = target.key,
                    labelKey = target.labelKey,
                    labelUnitId = target.labelUnitId,
                    labelUnitName = target.labelUnitName,
                    unitIds = target.unitIds,
                    dataValues = target.dataValues.map { ApiSandboxUnitFieldValue(it.field.toApiField(), it.value) },
                    resources = target.resources.map {
                        ApiSandboxUnitResourceField(it.internalName, it.label, it.initialValue)
                    },
                )
            },
            attachmentHostIds = attachmentHostIds,
        )
    }
}

internal fun SandboxUnitDataField.toApiField(): SandboxUnitField = when (this) {
    SandboxUnitDataField.HP -> SandboxUnitField.HP
    SandboxUnitDataField.MAX_HP -> SandboxUnitField.MAX_HP
    SandboxUnitDataField.SHIELD -> SandboxUnitField.SHIELD
    SandboxUnitDataField.MAX_SHIELD -> SandboxUnitField.MAX_SHIELD
    SandboxUnitDataField.ENERGY -> SandboxUnitField.ENERGY
    SandboxUnitDataField.BUILD_PROGRESS -> SandboxUnitField.BUILD_PROGRESS
    SandboxUnitDataField.MASS -> SandboxUnitField.MASS
    SandboxUnitDataField.MAX_ENERGY -> SandboxUnitField.MAX_ENERGY
    SandboxUnitDataField.SHIELD_REGEN -> SandboxUnitField.SHIELD_REGEN
    SandboxUnitDataField.ARMOUR -> SandboxUnitField.ARMOUR
    SandboxUnitDataField.MAX_ATTACK_RANGE -> SandboxUnitField.MAX_ATTACK_RANGE
    SandboxUnitDataField.SHOOT_DELAY_MULTIPLIER -> SandboxUnitField.SHOOT_DELAY_MULTIPLIER
    SandboxUnitDataField.SHOOT_DAMAGE_MULTIPLIER -> SandboxUnitField.SHOOT_DAMAGE_MULTIPLIER
    SandboxUnitDataField.MOVE_SPEED -> SandboxUnitField.MOVE_SPEED
    SandboxUnitDataField.MAX_TURN_SPEED -> SandboxUnitField.MAX_TURN_SPEED
    SandboxUnitDataField.FOG_OF_WAR_SIGHT_RANGE -> SandboxUnitField.FOG_OF_WAR_SIGHT_RANGE
    SandboxUnitDataField.NANO_RANGE -> SandboxUnitField.NANO_RANGE
    SandboxUnitDataField.SELF_REGEN_RATE -> SandboxUnitField.SELF_REGEN_RATE
    SandboxUnitDataField.TARGET_HEIGHT -> SandboxUnitField.TARGET_HEIGHT
    SandboxUnitDataField.NANO_FACTORY_SPEED -> SandboxUnitField.NANO_FACTORY_SPEED
    SandboxUnitDataField.AMMO -> SandboxUnitField.AMMO
    SandboxUnitDataField.KILL_COUNT -> SandboxUnitField.KILL_COUNT
    SandboxUnitDataField.TOTAL_DAMAGE_DEALT -> SandboxUnitField.TOTAL_DAMAGE_DEALT
    SandboxUnitDataField.FACING -> SandboxUnitField.FACING
}

internal fun SandboxUnitField.toInternalField(): SandboxUnitDataField = when (this) {
    SandboxUnitField.HP -> SandboxUnitDataField.HP
    SandboxUnitField.MAX_HP -> SandboxUnitDataField.MAX_HP
    SandboxUnitField.SHIELD -> SandboxUnitDataField.SHIELD
    SandboxUnitField.MAX_SHIELD -> SandboxUnitDataField.MAX_SHIELD
    SandboxUnitField.ENERGY -> SandboxUnitDataField.ENERGY
    SandboxUnitField.BUILD_PROGRESS -> SandboxUnitDataField.BUILD_PROGRESS
    SandboxUnitField.MASS -> SandboxUnitDataField.MASS
    SandboxUnitField.MAX_ENERGY -> SandboxUnitDataField.MAX_ENERGY
    SandboxUnitField.SHIELD_REGEN -> SandboxUnitDataField.SHIELD_REGEN
    SandboxUnitField.ARMOUR -> SandboxUnitDataField.ARMOUR
    SandboxUnitField.MAX_ATTACK_RANGE -> SandboxUnitDataField.MAX_ATTACK_RANGE
    SandboxUnitField.SHOOT_DELAY_MULTIPLIER -> SandboxUnitDataField.SHOOT_DELAY_MULTIPLIER
    SandboxUnitField.SHOOT_DAMAGE_MULTIPLIER -> SandboxUnitDataField.SHOOT_DAMAGE_MULTIPLIER
    SandboxUnitField.MOVE_SPEED -> SandboxUnitDataField.MOVE_SPEED
    SandboxUnitField.MAX_TURN_SPEED -> SandboxUnitDataField.MAX_TURN_SPEED
    SandboxUnitField.FOG_OF_WAR_SIGHT_RANGE -> SandboxUnitDataField.FOG_OF_WAR_SIGHT_RANGE
    SandboxUnitField.NANO_RANGE -> SandboxUnitDataField.NANO_RANGE
    SandboxUnitField.SELF_REGEN_RATE -> SandboxUnitDataField.SELF_REGEN_RATE
    SandboxUnitField.TARGET_HEIGHT -> SandboxUnitDataField.TARGET_HEIGHT
    SandboxUnitField.NANO_FACTORY_SPEED -> SandboxUnitDataField.NANO_FACTORY_SPEED
    SandboxUnitField.AMMO -> SandboxUnitDataField.AMMO
    SandboxUnitField.KILL_COUNT -> SandboxUnitDataField.KILL_COUNT
    SandboxUnitField.TOTAL_DAMAGE_DEALT -> SandboxUnitDataField.TOTAL_DAMAGE_DEALT
    SandboxUnitField.FACING -> SandboxUnitDataField.FACING
}
