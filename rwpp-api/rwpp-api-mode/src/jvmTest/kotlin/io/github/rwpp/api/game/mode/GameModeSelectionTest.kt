package io.github.rwpp.api.game.mode

import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.RwppRoomOptions
import java.lang.reflect.Proxy
import kotlin.test.*
import kotlinx.coroutines.flow.MutableStateFlow

class GameModeSelectionTest {
    @Test
    fun `preview resolves transitive dependencies and unused automatic modes are removed`() {
        val registry = GameModeRegistry()
        val events = mutableListOf<String>()
        val base = Mode("base", kind = GameModeKind.BASE, events = events)
        val bridge = Mode("bridge", requires = setOf("base"), events = events)
        val addOn = Mode("addon", requires = setOf("bridge"), events = events)
        val independent = Mode("independent", events = events)
        registry.register(base)
        registry.register(bridge)
        session(registry).use { session ->
            val preview = session.previewSelection(listOf(addOn, independent))
            assertEquals(listOf("base", "independent", "bridge", "addon"), preview.effective.map(GameMode::id))
            assertEquals(listOf(bridge), preview.requiredBy(base.id))
            assertTrue(events.isEmpty())
            session.applySelection(listOf(addOn, independent))
            assertEquals(listOf("base", "bridge"), session.advertisedModes.value.filter(RoomGameMode::automatic).map { it.id })
            assertFailsWith<GameModeDependencyException> { session.deactivate(base.id) }
            session.applySelection(listOf(independent))
            assertEquals(listOf("+base", "+independent", "+bridge", "+addon", "-addon", "-bridge", "-base"), events)
            assertEquals(listOf(independent), session.selectedModes)
        }
    }

    @Test
    fun `conflicts are symmetric and exclusive groups leave the native base slot available`() {
        val base = Mode("base", kind = GameModeKind.BASE)
        val left = Mode("left", exclusiveGroup = "edges")
        val right = Mode("right", exclusiveGroup = "edges")
        val excluded = Mode("excluded", conflictsWith = setOf(left.id))
        session().use { session ->
            session.applySelection(listOf(base, left))
            assertFailsWith<GameModeConflictException> { session.applySelection(listOf(base, excluded, left)) }
            assertFailsWith<GameModeConflictException> { session.applySelection(listOf(base, left, excluded)) }
            assertFailsWith<GameModeConflictException> { session.applySelection(listOf(base, left, right)) }
            assertEquals(listOf(base, left), session.activeModes)
            session.replace(right)
            assertEquals(listOf(base, right), session.activeModes)
        }
    }

    @Test
    fun `missing or cyclic dependencies fail before any callbacks`() {
        val registry = GameModeRegistry()
        val events = mutableListOf<String>()
        val first = Mode("first", requires = setOf("second"), events = events)
        val second = Mode("second", requires = setOf(first.id), events = events)
        session(registry).use { session ->
            assertEquals("second", assertFailsWith<MissingGameModeException> { session.applySelection(listOf(first)) }.modeId)
            registry.register(second)
            assertFailsWith<GameModeDependencyException> { session.applySelection(listOf(first)) }
            assertTrue(session.activeModes.isEmpty())
            assertTrue(events.isEmpty())
        }
    }

    @Test
    fun `failed batch restores prior configurations and their dependent resources`() {
        val events = mutableListOf<String>()
        val primary = Mode("primary", kind = GameModeKind.BASE, events = events)
        val dependent = Mode("dependent", requires = setOf(primary.id), events = events)
        val bad = Mode(primary.id, kind = GameModeKind.BASE, events = events, fail = true)
        session().use { session ->
            session.applySelection(listOf(primary, dependent))
            assertFailsWith<GameModeException> { session.applySelection(listOf(dependent, bad)) }
            assertEquals(listOf(primary, dependent), session.activeModes)
            assertEquals(listOf("+primary", "+dependent", "-dependent", "-primary",
                "+primary", "-primary", "+primary", "+dependent"), events)
            assertEquals(listOf(primary.id, dependent.id), session.advertisedModes.value.map { it.id })
        }
    }

    @Test
    fun `published restrictions combine all compatible configured modes`() {
        val values = combinedRoomRules(listOf(
            BanUnitsMode(setOf("a"), id = "package:a"), BanUnitsMode(setOf("b")),
            RecyclingRulesMode(false, setOf("tank"), id = "package:no-tank"),
            RecyclingRulesMode(true, setOf("builder")),
            GameSpeedMode(1.5f), GameSpeedMode(2f, id = "package:fast"),
        ))
        assertEquals(setOf("a", "b"), values.bannedUnits)
        assertEquals(setOf("tank", "builder"), values.recyclingDisabledUnits)
        assertTrue(values.recyclingDisabled)
        assertEquals(3f, values.gameSpeed)
    }

    private fun session(registry: GameModeRegistry = GameModeRegistry()): GameModeSession {
        val options = MutableStateFlow(RwppRoomOptions(exclusive = true, localOnly = true))
        val room = Proxy.newProxyInstance(GameRoom::class.java.classLoader, arrayOf(GameRoom::class.java)) { _, method, _ ->
            when (method.name) {
                "isHost" -> true
                "getRwppOptions" -> options
                else -> error("Unexpected room call ${method.name}")
            }
        } as GameRoom
        return GameModeSession(room, registry)
    }

    private class Mode(
        override val id: String,
        override val kind: GameModeKind = GameModeKind.MODIFIER,
        override val requires: Set<String> = emptySet(),
        override val conflictsWith: Set<String> = emptySet(),
        override val exclusiveGroup: String? = null,
        private val events: MutableList<String> = mutableListOf(),
        private val fail: Boolean = false,
    ) : GameMode {
        override fun onEnable(context: GameModeContext) {
            assertTrue(context.session.activeModes.mapTo(HashSet(), GameMode::id).containsAll(requires))
            events += "+$id"
            context.onClose { events += "-$id" }
            check(!fail)
        }
    }
}
