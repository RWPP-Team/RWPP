/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.game.sandbox

/**
 * Public API exposing the full capability set of the RWPP & native Rusted Warfare sandbox editor.
 *
 * All suspending operations execute on the serialized game simulation dispatcher and honor the
 * host's sandbox eligibility rules (local single-player sandbox/debug-editor vs networked sandbox).
 * Extensions can obtain the active implementation via `appKoin.get<SandboxEditor>()`,
 * [SandboxEditors.current], or `game.sandboxEditor`.
 */
interface SandboxEditor {
    // -------------------------------------------------------------------------
    // Availability & session/simulation state
    // -------------------------------------------------------------------------

    /** True when full local sandbox editing (unit data, attachments, terrain export) is allowed. */
    fun isLocalSandboxAllowed(): Boolean

    /** True when native sandbox editor actions (including networked sandboxes) are allowed. */
    fun isNativeEditorAllowed(): Boolean

    /**
     * When enabled in sandbox mode, editor placement bypasses build cost, placement errors,
     * blueprint overlap, build range, and terrain constraints.
     */
    var forceBuildEnabled: Boolean

    /** Samples the current sandbox availability, speed, fog, AI freeze, and debug flags. */
    suspend fun getState(): SandboxEditorState

    /** Enables or disables the native debug editor mode in a local sandbox. */
    suspend fun setDebugEditorMode(enabled: Boolean): Boolean

    /** Pauses or resumes the active sandbox match. */
    suspend fun setPaused(paused: Boolean): Boolean

    /** Sets the simulation speed multiplier (for example `0.25f`, `1f`, `2f`, `5f`). */
    suspend fun setGameSpeed(speed: Float): Boolean

    /** Enables or disables map fog of war. */
    suspend fun setFogOfWarEnabled(enabled: Boolean): Boolean

    /** Reveals or hides the entire map fog. */
    suspend fun revealAllFog(revealed: Boolean): Boolean

    /** Toggles the native debug overlay/temp mode flag (`enableDebug`). */
    suspend fun setDebugInfoEnabled(enabled: Boolean): Boolean

    /** Toggles the native AI debug draw overlay (`enableAIDebug`). */
    suspend fun setAiDebugEnabled(enabled: Boolean): Boolean

    /** Toggles the native map trigger debug flag (`enableTriggerDebug`). */
    suspend fun setTriggerDebugEnabled(enabled: Boolean): Boolean

    /** Clears match stats / save history counters (`clearSaveHistory`). */
    suspend fun resetStats(): Boolean

    // -------------------------------------------------------------------------
    // Unit inspection & type catalog
    // -------------------------------------------------------------------------

    /** Lists all loaded built-in and active custom mod unit types. */
    suspend fun listUnitTypes(): List<SandboxUnitTypeInfo>

    /**
     * Inspects the specified live units, including recursively discovered attached child units
     * and custom mod local resources. Returns `null` if local sandbox editing is unavailable or
     * none of [unitIds] resolve to editable live units.
     */
    suspend fun inspectUnits(unitIds: List<Long>): SandboxUnitSnapshot?

    /** Convenience wrapper inspecting the local player's currently selected units. */
    suspend fun inspectSelectedUnits(): SandboxUnitSnapshot?

    /** Reads a single [SandboxUnitField] directly from a live editable unit. */
    suspend fun getUnitField(unitId: Long, field: SandboxUnitField): Float?

    // -------------------------------------------------------------------------
    // Unit data, custom resources, ownership, alliance & transform editing
    // -------------------------------------------------------------------------

    /** Changes the owning team of [unitIds] through the deterministic sandbox command path. */
    suspend fun setUnitOwner(unitIds: List<Long>, teamId: Int): Boolean

    /** Changes the alliance group (`0..4`) of the teams owning [unitIds]. */
    suspend fun setUnitAllianceGroup(unitIds: List<Long>, allianceGroup: Int): Boolean

    /**
     * Applies any combination of [SandboxUnitField] values and custom local mod resource writes
     * (`l_<key>`) to [unitIds] via the deterministic sandbox command queue.
     */
    suspend fun editUnitData(
        unitIds: List<Long>,
        fields: Map<SandboxUnitField, Float> = emptyMap(),
        localResources: List<SandboxUnitResourceEdit> = emptyList(),
    ): Boolean

    /** Repositions [unitIds] to world coordinates `([x], [y])` and optional [height]. */
    suspend fun setUnitPosition(
        unitIds: List<Long>,
        x: Float,
        y: Float,
        height: Float? = null,
    ): Boolean

    // -------------------------------------------------------------------------
    // Unit lifecycle & native sandbox world actions
    // -------------------------------------------------------------------------

    /**
     * Spawns [count] instances of [unitTypeName] (built-in or custom mod internal name) for
     * [teamId] at world coordinates `([x], [y])`. Returns the newly created unit IDs.
     */
    suspend fun spawnUnit(
        unitTypeName: String,
        teamId: Int,
        x: Float,
        y: Float,
        count: Int = 1,
        angle: Float? = null,
    ): List<Long>

    /** Clones live non-building units in [unitIds] with an optional world offset, returning new IDs. */
    suspend fun cloneUnits(
        unitIds: List<Long>,
        offsetX: Float = 40f,
        offsetY: Float = 0f,
    ): List<Long>

    /** Kills the specified live units with normal death effects. Returns the count affected. */
    suspend fun killUnits(unitIds: List<Long>): Int

    /** Silently removes the specified live units and refreshes building path costs. Returns count. */
    suspend fun removeUnits(unitIds: List<Long>): Int

    /**
     * Instantly completes active build progress and factory production queues on [unitIds].
     * Returns the number of units updated.
     */
    suspend fun finishBuildQueues(unitIds: List<Long>): Int

    /** Spawns a sandbox nuclear strike at world coordinates `([x], [y])`. */
    suspend fun launchNukeAt(x: Float, y: Float, teamId: Int? = null): Boolean

    // -------------------------------------------------------------------------
    // Unit attachment slot management (CustomUnit)
    // -------------------------------------------------------------------------

    /** Inspects attachment slots on [hostUnitIds], available candidate units, and unit types. */
    suspend fun inspectAttachments(hostUnitIds: List<Long>): SandboxAttachmentSnapshot?

    /** Attaches an existing unattached live unit [childId] into empty slot [slotIndex] on [hostId]. */
    suspend fun attachExistingUnit(hostId: Long, slotIndex: Int, childId: Long): Boolean

    /** Spawns a unit of [unitTypeName] and attaches it into empty slot [slotIndex] on [hostId]. */
    suspend fun spawnAndAttachUnit(hostId: Long, slotIndex: Int, unitTypeName: String): Boolean

    /** Detaches an attached child unit [childId] from its parent unit. */
    suspend fun detachUnit(childId: Long): Boolean

    /** Detaches whatever unit currently occupies [slotIndex] on [hostId]. */
    suspend fun detachSlot(hostId: Long, slotIndex: Int): Boolean

    // -------------------------------------------------------------------------
    // Teams, economy & AI controls
    // -------------------------------------------------------------------------

    /** Lists all active non-spectator teams in the match. */
    suspend fun listTeams(): List<SandboxTeamInfo>

    /** Sets absolute credits for [teamId]. */
    suspend fun setTeamCredits(teamId: Int, credits: Double): Boolean

    /** Adds [delta] (positive or negative) to [teamId]'s credits. */
    suspend fun addTeamCredits(teamId: Int, delta: Double): Boolean

    /** Sets the alliance group (`0..4`) of [teamId]. */
    suspend fun setTeamAllianceGroup(teamId: Int, allianceGroup: Int): Boolean

    /** Switches the locally controlled player team in a local sandbox. */
    suspend fun setActivePlayerTeam(teamId: Int): Boolean

    /** Freezes or unfreezes a specific AI team (`freezeAI`). */
    suspend fun setAiFrozen(teamId: Int, frozen: Boolean): Boolean

    /** Freezes or unfreezes all AI teams (`freezeAllAI`). */
    suspend fun setAllAiFrozen(frozen: Boolean): Boolean

    // -------------------------------------------------------------------------
    // Terrain editing & TMX map export
    // -------------------------------------------------------------------------

    /** Opens the native terrain editor and selects the EditorUnit on the terrain tab. */
    suspend fun openTerrainEditor(): Boolean

    /**
     * Paints [brush] terrain at world coordinates `([worldX], [worldY])` via the native
     * TerrainTiler inside RWPP's change-capture scope so the edit is included in TMX exports.
     */
    suspend fun paintTerrain(brush: SandboxTerrainBrush, worldX: Float, worldY: Float): Boolean

    /** True when tracked terrain edits exist for the currently loaded map. */
    suspend fun hasTrackedTerrainEdits(): Boolean

    /**
     * Exports the current sandbox map units and any tracked terrain edits patched safely onto
     * [sourceTmx]. Returns the resulting TMX XML bytes.
     */
    suspend fun exportMapTmx(sourceTmx: ByteArray): Result<ByteArray>

    /**
     * Saves the live match (including modified unit runtime stats, custom local resources,
     * attachments, and game state that TMX cannot encode) as a native `.rwsave` file.
     * Returns the written `.rwsave` path on success.
     */
    suspend fun saveGameAsRwSave(saveName: String): Result<String>

    // -------------------------------------------------------------------------
    // Mod hot-reload
    // -------------------------------------------------------------------------

    /**
     * Reloads custom mod unit definitions in local sandbox mode. When [activeUnitsOnly] is true
     * and any enabled mod currently has load errors, automatically promotes to a full reload so
     * previously failed mods can recover.
     */
    suspend fun reloadMods(activeUnitsOnly: Boolean = false): SandboxModReloadResult
}

/**
 * Global runtime bridge for [SandboxEditor], mirroring [io.github.rwpp.api.extension.MapOverlays]
 * and [io.github.rwpp.api.game.rules.SyncedRoomRules] so extensions can resolve it even without
 * direct Koin lookup.
 */
object SandboxEditors {
    @Volatile
    var current: SandboxEditor? = null
        private set

    fun register(editor: SandboxEditor) {
        current = editor
    }

    fun clear(editor: SandboxEditor? = null) {
        if (editor == null || current === editor) current = null
    }

    fun require(): SandboxEditor =
        current ?: error("SandboxEditor runtime is not registered")
}
