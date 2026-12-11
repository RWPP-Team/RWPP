/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.game.sandbox

private const val MAX_SANDBOX_FIELD_VALUE: Float = 1_000_000_000f

/**
 * Editable unit fields exposed by the RWPP sandbox editor.
 *
 * Core fields ([customOnly] == false) apply to every live [com.corrodinggames.rts.game.units.OrderableUnit].
 * Custom fields ([customOnly] == true) use native per-instance copy-on-write DynamicMetadata on
 * [com.corrodinggames.rts.game.units.custom.CustomUnit] instances.
 */
enum class SandboxUnitField(
    val labelKey: String,
    val minimum: Float,
    val maximum: Float,
    val integral: Boolean = false,
    val customOnly: Boolean = false,
) {
    HP("rwpp.sandbox.editor.hp", 0f, MAX_SANDBOX_FIELD_VALUE),
    MAX_HP("rwpp.sandbox.editor.maxHp", 1f, MAX_SANDBOX_FIELD_VALUE, integral = true),
    SHIELD("rwpp.sandbox.editor.shield", 0f, MAX_SANDBOX_FIELD_VALUE),
    MAX_SHIELD("rwpp.sandbox.editor.maxShield", 0f, MAX_SANDBOX_FIELD_VALUE, integral = true),
    ENERGY("rwpp.sandbox.editor.energy", 0f, MAX_SANDBOX_FIELD_VALUE),
    BUILD_PROGRESS("rwpp.sandbox.editor.buildProgress", 0f, 1f),
    MASS("rwpp.sandbox.editor.mass", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    MAX_ENERGY("rwpp.sandbox.editor.maxEnergy", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    SHIELD_REGEN("rwpp.sandbox.editor.shieldRegen", -MAX_SANDBOX_FIELD_VALUE, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    ARMOUR("rwpp.sandbox.editor.armour", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    MAX_ATTACK_RANGE("rwpp.sandbox.editor.maxAttackRange", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    SHOOT_DELAY_MULTIPLIER("rwpp.sandbox.editor.shootDelayMultiplier", 0.0001f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    SHOOT_DAMAGE_MULTIPLIER("rwpp.sandbox.editor.shootDamageMultiplier", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    MOVE_SPEED("rwpp.sandbox.editor.moveSpeed", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    MAX_TURN_SPEED("rwpp.sandbox.editor.maxTurnSpeed", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    FOG_OF_WAR_SIGHT_RANGE("rwpp.sandbox.editor.fogOfWarSightRange", 0f, MAX_SANDBOX_FIELD_VALUE, integral = true, customOnly = true),
    NANO_RANGE("rwpp.sandbox.editor.nanoRange", -1f, MAX_SANDBOX_FIELD_VALUE, integral = true, customOnly = true),
    SELF_REGEN_RATE("rwpp.sandbox.editor.selfRegenRate", -MAX_SANDBOX_FIELD_VALUE, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    TARGET_HEIGHT("rwpp.sandbox.editor.targetHeight", -MAX_SANDBOX_FIELD_VALUE, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    NANO_FACTORY_SPEED("rwpp.sandbox.editor.nanoFactorySpeed", 0f, MAX_SANDBOX_FIELD_VALUE, customOnly = true),
    AMMO("rwpp.sandbox.editor.ammo", 0f, 16_777_216f, integral = true),
    KILL_COUNT("rwpp.sandbox.editor.killCount", 0f, 16_777_216f, integral = true),
    TOTAL_DAMAGE_DEALT("rwpp.sandbox.editor.totalDamageDealt", -MAX_SANDBOX_FIELD_VALUE, MAX_SANDBOX_FIELD_VALUE),
    FACING("rwpp.sandbox.editor.facing", -360f, 360f);

    /** Returns true if [value] is finite, within [minimum]..[maximum], and whole when [integral]. */
    fun accepts(value: Float): Boolean =
        value.isFinite() && value in minimum..maximum && (!integral || value % 1f == 0f)

    companion object {
        const val MAX_EDIT_VALUE: Float = MAX_SANDBOX_FIELD_VALUE
    }
}

/** Snapshot of one editable unit field value. */
data class SandboxUnitFieldValue(
    val field: SandboxUnitField,
    val value: Float,
)

/** Local custom mod resource (`l_<key>`) discovered on an inspected unit target. */
data class SandboxUnitResourceField(
    val internalName: String,
    val label: String,
    val initialValue: Double,
)

/** Mutation request for one local custom mod resource (`l_<key>`). */
data class SandboxUnitResourceEdit(
    val internalName: String,
    val value: Double,
)

/** Editable unit target group (either the primary selection or a recursively discovered attached child unit). */
data class SandboxUnitEditTarget(
    val key: String,
    val labelKey: String,
    val labelUnitId: Long? = null,
    val labelUnitName: String? = null,
    val unitIds: List<Long>,
    val dataValues: List<SandboxUnitFieldValue>,
    val resources: List<SandboxUnitResourceField>,
)

/** Snapshot of a non-spectator team in the active match. */
data class SandboxTeamInfo(
    val id: Int,
    val name: String,
    val allianceGroup: Int,
    val credits: Double,
    val isAi: Boolean,
    val isAiPaused: Boolean,
    val isDefeated: Boolean,
    val colorArgb: Int,
)

/** Metadata of a loaded built-in or custom mod unit type. */
data class SandboxUnitTypeInfo(
    val internalName: String,
    val displayName: String,
    val isBuilding: Boolean,
    val isCustom: Boolean,
    val price: Int,
)

/** Aggregated sandbox inspection snapshot for one or more selected units. */
data class SandboxUnitSnapshot(
    val selectionIds: List<Long>,
    val editableCount: Int,
    val teams: List<SandboxTeamInfo>,
    val ownerId: Int?,
    val allianceGroup: Int,
    val hp: Float,
    val maxHp: Float,
    val shield: Float,
    val maxShield: Float,
    val energy: Float,
    val buildProgress: Float,
    val editTargets: List<SandboxUnitEditTarget>,
    /** Selected custom units exposing at least one native attachment slot. */
    val attachmentHostIds: List<Long> = emptyList(),
)

/** Occupancy details for one native attachment slot on a custom unit. */
data class SandboxAttachmentSlotInfo(
    val index: Int,
    val name: String,
    val occupiedUnitId: Long?,
    val occupiedUnitName: String?,
)

/** A custom unit capable of hosting attachments along with its current slots. */
data class SandboxAttachmentHostInfo(
    val id: Long,
    val label: String,
    val slots: List<SandboxAttachmentSlotInfo>,
)

/** Summary of a live unit that can be attached or detached. */
data class SandboxAttachmentUnitInfo(
    val id: Long,
    val label: String,
    val typeName: String,
)

/** Snapshot of attachment hosts, candidate unattached/attached units, and spawnable unit types. */
data class SandboxAttachmentSnapshot(
    val hosts: List<SandboxAttachmentHostInfo>,
    val unattachedUnits: List<SandboxAttachmentUnitInfo>,
    val attachedUnits: List<SandboxAttachmentUnitInfo>,
    val unitTypes: List<SandboxUnitTypeInfo>,
)

/** Reason an attachment operation was rejected. */
enum class SandboxAttachmentRejection {
    NONE,
    DEAD_UNIT,
    SAME_UNIT,
    CHILD_ALREADY_ATTACHED,
    CHILD_IS_TRANSPORTED,
    CYCLE,
    CORRUPT_PARENT_CHAIN,
}

/** Native terrain brush supported by the sandbox terrain tiler. */
enum class SandboxTerrainBrush {
    GRASS,
    SEA,
    SAND,
    DUST,
}

/** Result of a sandbox mod hot-reload invocation. */
data class SandboxModReloadResult(
    val reloaded: Boolean,
    val usedFullReload: Boolean,
    val warnings: List<String> = emptyList(),
)

/** High-level snapshot of sandbox availability, simulation speed, debug toggles, and terrain state. */
data class SandboxEditorState(
    val localSandboxAllowed: Boolean,
    val nativeEditorAllowed: Boolean,
    val debugEditorMode: Boolean,
    val forceBuildEnabled: Boolean,
    val paused: Boolean,
    val gameSpeed: Float,
    val fogOfWarEnabled: Boolean,
    val fogRevealedAll: Boolean,
    val debugInfoEnabled: Boolean,
    val aiDebugEnabled: Boolean,
    val triggerDebugEnabled: Boolean,
    val allAiFrozen: Boolean,
    val activePlayerTeamId: Int,
    val hasTrackedTerrainEdits: Boolean,
    val hasUnitDataEdits: Boolean = false,
)
