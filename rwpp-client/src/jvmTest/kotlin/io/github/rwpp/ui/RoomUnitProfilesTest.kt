package io.github.rwpp.ui

import com.corrodinggames.rts.game.units.MovementType
import com.corrodinggames.rts.game.units.UnitType
import com.corrodinggames.rts.game.units.UnitTypeInterface
import io.github.rwpp.generated.Res
import java.lang.reflect.Proxy
import java.util.Properties
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.ExperimentalResourceApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RoomUnitProfilesTest {
    @Test
    fun nativeUnitWithoutSharedTemplateCanStillBeRestricted() {
        val tank = UnitType.tank
        assertFailsWith<RuntimeException> { tank.movementType }
        val profile = snapshotRoomUnitProfiles(listOf(tank)).single()
        assertEquals("tank", profile.id)
        assertEquals(MovementType.NONE, profile.movement)
    }

    @OptIn(ExperimentalResourceApi::class)
    @Test
    fun allNativeMovementGroupsHaveALabel() {
        for (language in listOf("en", "zh")) {
            val text = runBlocking { Res.readBytes("files/rwpp_$language.properties").decodeToString() }
            val labels = Properties().apply { load(text.reader()) }
            for (movement in MovementType.entries) {
                val key = "rwpp.units.movementType.${movement.name.lowercase()}"
                assertTrue(!labels.getProperty(key).isNullOrBlank(), "$language is missing $key")
            }
        }
    }

    @Test
    fun duplicateOrIncompleteNativeEntriesProduceDistinctStableProfiles() {
        val missingTemplate = type(" scout ", null, null)
        val complete = type("u_scout", "Scout", MovementType.LAND)
        val unnamed = type("factory", null, MovementType.BUILDING)
        val withoutId = type(null, "Malformed", MovementType.AIR)

        assertEquals(
            listOf(
                RoomUnitProfile("scout", "Scout", MovementType.LAND),
                RoomUnitProfile("factory", "factory", MovementType.BUILDING),
            ),
            snapshotRoomUnitProfiles(listOf(missingTemplate, complete, complete, null, withoutId, unnamed)),
        )
    }

    private fun type(id: String?, label: String?, movement: MovementType?): UnitTypeInterface =
        Proxy.newProxyInstance(UnitTypeInterface::class.java.classLoader, arrayOf(UnitTypeInterface::class.java)) { _, method, _ ->
            when (method.name) {
                "getInternalName" -> id
                "getDisplayName" -> label
                "getMovementType" -> movement ?: error("Shared unit is null")
                else -> error("Unexpected type method ${method.name}")
            }
        } as UnitTypeInterface
}
