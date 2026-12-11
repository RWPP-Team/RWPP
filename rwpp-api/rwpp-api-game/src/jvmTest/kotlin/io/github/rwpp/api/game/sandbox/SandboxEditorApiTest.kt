/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.game.sandbox

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SandboxEditorApiTest {
    @AfterTest
    fun tearDown() {
        SandboxEditors.clear()
    }

    @Test
    fun unitFieldValidationMatchesContract() {
        assertEquals(24, SandboxUnitField.entries.size)
        assertEquals(10, SandboxUnitField.entries.count { !it.customOnly })
        assertEquals(14, SandboxUnitField.entries.count { it.customOnly })

        assertTrue(SandboxUnitField.HP.accepts(0f))
        assertTrue(SandboxUnitField.HP.accepts(125.5f))
        assertFalse(SandboxUnitField.HP.accepts(-1f))
        assertFalse(SandboxUnitField.HP.accepts(Float.NaN))
        assertFalse(SandboxUnitField.HP.accepts(Float.POSITIVE_INFINITY))

        assertTrue(SandboxUnitField.MAX_HP.accepts(1f))
        assertFalse(SandboxUnitField.MAX_HP.accepts(0f))
        assertFalse(SandboxUnitField.MAX_HP.accepts(1.5f))

        assertTrue(SandboxUnitField.BUILD_PROGRESS.accepts(0f))
        assertTrue(SandboxUnitField.BUILD_PROGRESS.accepts(0.5f))
        assertTrue(SandboxUnitField.BUILD_PROGRESS.accepts(1f))
        assertFalse(SandboxUnitField.BUILD_PROGRESS.accepts(1.1f))

        assertTrue(SandboxUnitField.NANO_RANGE.accepts(-1f))
        assertFalse(SandboxUnitField.NANO_RANGE.accepts(-2f))
        assertFalse(SandboxUnitField.NANO_RANGE.accepts(10.5f))

        assertTrue(SandboxUnitField.SHOOT_DELAY_MULTIPLIER.accepts(0.0001f))
        assertFalse(SandboxUnitField.SHOOT_DELAY_MULTIPLIER.accepts(0f))

        assertTrue(SandboxUnitField.FACING.accepts(-360f))
        assertTrue(SandboxUnitField.FACING.accepts(360f))
        assertFalse(SandboxUnitField.FACING.accepts(361f))
    }

    @Test
    fun registryManagesLifecycleSafely() {
        assertNull(SandboxEditors.current)
        assertFailsWith<IllegalStateException> { SandboxEditors.require() }

        val first = StubSandboxEditor()
        val second = StubSandboxEditor()
        SandboxEditors.register(first)
        assertSame(first, SandboxEditors.current)
        assertSame(first, SandboxEditors.require())

        // Clearing a non-current instance must not wipe out the active registration.
        SandboxEditors.clear(second)
        assertSame(first, SandboxEditors.current)

        SandboxEditors.register(second)
        assertSame(second, SandboxEditors.current)
        SandboxEditors.clear(second)
        assertNull(SandboxEditors.current)
    }

    private class StubSandboxEditor : SandboxEditor {
        override fun isLocalSandboxAllowed(): Boolean = false
        override fun isNativeEditorAllowed(): Boolean = false
        override var forceBuildEnabled: Boolean = false
        override suspend fun getState(): SandboxEditorState = throw UnsupportedOperationException()
        override suspend fun setDebugEditorMode(enabled: Boolean): Boolean = false
        override suspend fun setPaused(paused: Boolean): Boolean = false
        override suspend fun setGameSpeed(speed: Float): Boolean = false
        override suspend fun setFogOfWarEnabled(enabled: Boolean): Boolean = false
        override suspend fun revealAllFog(revealed: Boolean): Boolean = false
        override suspend fun setDebugInfoEnabled(enabled: Boolean): Boolean = false
        override suspend fun setAiDebugEnabled(enabled: Boolean): Boolean = false
        override suspend fun setTriggerDebugEnabled(enabled: Boolean): Boolean = false
        override suspend fun resetStats(): Boolean = false
        override suspend fun listUnitTypes(): List<SandboxUnitTypeInfo> = emptyList()
        override suspend fun inspectUnits(unitIds: List<Long>): SandboxUnitSnapshot? = null
        override suspend fun inspectSelectedUnits(): SandboxUnitSnapshot? = null
        override suspend fun getUnitField(unitId: Long, field: SandboxUnitField): Float? = null
        override suspend fun setUnitOwner(unitIds: List<Long>, teamId: Int): Boolean = false
        override suspend fun setUnitAllianceGroup(unitIds: List<Long>, allianceGroup: Int): Boolean = false
        override suspend fun editUnitData(
            unitIds: List<Long>,
            fields: Map<SandboxUnitField, Float>,
            localResources: List<SandboxUnitResourceEdit>,
        ): Boolean = false
        override suspend fun setUnitPosition(unitIds: List<Long>, x: Float, y: Float, height: Float?): Boolean = false
        override suspend fun spawnUnit(
            unitTypeName: String,
            teamId: Int,
            x: Float,
            y: Float,
            count: Int,
            angle: Float?,
        ): List<Long> = emptyList()
        override suspend fun cloneUnits(unitIds: List<Long>, offsetX: Float, offsetY: Float): List<Long> = emptyList()
        override suspend fun killUnits(unitIds: List<Long>): Int = 0
        override suspend fun removeUnits(unitIds: List<Long>): Int = 0
        override suspend fun finishBuildQueues(unitIds: List<Long>): Int = 0
        override suspend fun launchNukeAt(x: Float, y: Float, teamId: Int?): Boolean = false
        override suspend fun inspectAttachments(hostUnitIds: List<Long>): SandboxAttachmentSnapshot? = null
        override suspend fun attachExistingUnit(hostId: Long, slotIndex: Int, childId: Long): Boolean = false
        override suspend fun spawnAndAttachUnit(hostId: Long, slotIndex: Int, unitTypeName: String): Boolean = false
        override suspend fun detachUnit(childId: Long): Boolean = false
        override suspend fun detachSlot(hostId: Long, slotIndex: Int): Boolean = false
        override suspend fun listTeams(): List<SandboxTeamInfo> = emptyList()
        override suspend fun setTeamCredits(teamId: Int, credits: Double): Boolean = false
        override suspend fun addTeamCredits(teamId: Int, delta: Double): Boolean = false
        override suspend fun setTeamAllianceGroup(teamId: Int, allianceGroup: Int): Boolean = false
        override suspend fun setActivePlayerTeam(teamId: Int): Boolean = false
        override suspend fun setAiFrozen(teamId: Int, frozen: Boolean): Boolean = false
        override suspend fun setAllAiFrozen(frozen: Boolean): Boolean = false
        override suspend fun openTerrainEditor(): Boolean = false
        override suspend fun paintTerrain(brush: SandboxTerrainBrush, worldX: Float, worldY: Float): Boolean = false
        override suspend fun hasTrackedTerrainEdits(): Boolean = false
        override suspend fun exportMapTmx(sourceTmx: ByteArray): Result<ByteArray> =
            Result.failure(UnsupportedOperationException())
        override suspend fun saveGameAsRwSave(saveName: String): Result<String> =
            Result.failure(UnsupportedOperationException())
        override suspend fun reloadMods(activeUnitsOnly: Boolean): SandboxModReloadResult =
            SandboxModReloadResult(reloaded = false, usedFullReload = false)
    }
}
