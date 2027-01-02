package io.github.rwpp.api.aoi.core

import kotlin.test.*

class ProjectionSecurityTest {
    private val own = unit(101, 1, "own", 5f, 5f)
    private val seen = unit(202, 2, "visible-enemy", 20f, 20f)
    private val secret = unit(999_999, 2, "secret-production", 800f, 800f)

    @Test
    fun `hidden world changes do not change serialized initial or delta projection`() {
        val left = ProjectionSession(1)
        val right = ProjectionSession(1)
        val a = world(0, listOf(own, seen, secret), setOf(seen.id))
        val b = world(
            0,
            listOf(
                own,
                secret.copy(id = 17, type = "other-secret", x = 500f),
                seen,
                secret.copy(id = 18, type = "extra-hidden"),
            ),
            setOf(seen.id),
        )
        assertPacketsEqual(project(left, a), project(right, b))
        assertPacketsEqual(
            project(left, a.copy(tick = 1, entities = listOf(own, seen))),
            project(
                right,
                b.copy(
                    tick = 1,
                    entities = b.entities.map {
                        if (it.id == seen.id || it.id == own.id) it else it.copy(x = it.x + 50, hitPoints = 0f)
                    },
                ),
            ),
        )
    }

    @Test
    fun `leaving fog revokes handle and reentry gets a fresh complete alias`() {
        val session = ProjectionSession(1)
        val initial = project(session, world(0, listOf(own, seen), setOf(seen.id)))
        val old = initial.upserts.single { it.ownerTeam == 2 }.handle
        assertEquals(seen.id, session.resolve(old))
        val hidden = project(session, world(1, listOf(own, seen.copy(x = 600f)), emptySet()))
        assertEquals(listOf(old), hidden.forgotten)
        assertNull(session.resolve(old))
        assertTrue(hidden.upserts.isEmpty())
        val returned = project(session, world(2, listOf(own, seen.copy(hitPoints = 10f)), setOf(seen.id)))
        val replica = returned.upserts.single()
        assertNotEquals(old, replica.handle)
        assertEquals(10f, replica.hitPoints)
        assertEquals("visible-enemy", replica.type)
        assertEquals(seen.id, session.resolve(replica.handle))
    }

    @Test
    fun `hiding and deletion are indistinguishable and hidden death emits no update`() {
        val hiddenSession = ProjectionSession(1)
        val deadSession = ProjectionSession(1)
        val initial = world(0, listOf(own, seen), setOf(seen.id))
        assertPacketsEqual(project(hiddenSession, initial), project(deadSession, initial))
        val hidden = project(hiddenSession, world(1, listOf(own, seen), emptySet()))
        val deleted = project(deadSession, world(1, listOf(own), emptySet()))
        assertPacketsEqual(hidden, deleted)
        val diedUnseen = project(hiddenSession, world(2, listOf(own), emptySet()))
        val stillHidden = project(deadSession, world(2, listOf(own, seen.copy(hitPoints = 7f)), emptySet()))
        assertPacketsEqual(diedUnseen, stillHidden)
        assertTrue(diedUnseen.forgotten.isEmpty())
        assertTrue(diedUnseen.upserts.isEmpty())
    }

    @Test
    fun `reconnect and full resync contain only current visible whitelist state`() {
        val world = world(9, listOf(own, seen, secret), setOf(seen.id))
        val session = ProjectionSession(1)
        project(session, world)
        val resync = project(session, world, full = true)
        val reconnect = project(ProjectionSession(1), world)
        assertTrue(resync.full)
        assertEquals(setOf("own", "visible-enemy"), resync.upserts.map { it.type }.toSet())
        assertPacketsEqual(resync, reconnect)
        val view = ReplicaView()
        val initial = ProjectionFrame(8, true, listOf(ReplicaUnit(50, 3, "stale", 0f, 0f, 1f, 0f)), emptyList())
        WireCodec.encodeProjection(initial).forEach { view.accept(WireCodec.decodeProjection(it)) }
        WireCodec.encodeProjection(resync).forEach { view.accept(WireCodec.decodeProjection(it)) }
        assertFalse(view.entities.values.any { it.type == "stale" })
        assertEquals(9L, view.tick)
    }

    @Test
    fun `chunk candidates never bypass exact visibility and always retain owned units`() {
        val nearButHidden = unit(303, 2, "same-chunk-hidden", 8f, 8f)
        val visible = seen.copy(x = 3f, y = 3f)
        val distantOwn = own.copy(x = 900f, y = 900f)
        val visibility = object : VisibilityOracle {
            override fun regions(team: Int) = listOf(InterestRegion(0f, 0f, 4f, 4f))

            override fun visible(team: Int, entity: EntityState) = entity.x <= 4 && entity.y <= 4
        }
        val indexed = WorldSnapshot(0, listOf(distantOwn, nearButHidden, visible), visibility)
        val frame = project(ProjectionSession(1), indexed)
        assertEquals(setOf("own", "visible-enemy"), frame.upserts.map { it.type }.toSet())
        assertEquals(
            3,
            ChunkIndex(indexed.entities).query(visibility.regions(1), 1).size,
            "The hidden entity is deliberately in a coarse bucket; the oracle must reject it",
        )
    }

    @Test
    fun `overlapping and enormous interest regions do not duplicate units`() {
        val entities = listOf(own, seen.copy(x = -1f, y = -1f), secret)
        val index = ChunkIndex(entities)
        val query = index.query(
            listOf(
                InterestRegion(-256f, -256f, 0f, 0f),
                InterestRegion(-1e30f, -1e30f, 1e30f, 1e30f),
            ),
            1,
        )
        assertEquals(entities.map { it.id }.toSet(), query.map { it.id }.toSet())
        assertEquals(entities.size, query.size)
    }

    @Test
    fun `hidden bucket growth cannot change visible entity alias allocation`() {
        val a = seen.copy(id = 202, x = 17 * 256f, y = 0f)
        val b = seen.copy(id = 203, type = "second-visible-enemy", x = 256f, y = 0f)
        val visibility = object : VisibilityOracle {
            override fun visible(team: Int, entity: EntityState) = entity.id == a.id || entity.id == b.id

            override fun regions(team: Int) = listOf(InterestRegion(-1e9f, -1e9f, 1e9f, 1e9f))
        }
        val small = WorldSnapshot(0, listOf(own, a, b), visibility)
        // Hash bucket 1 initially contains cells 17 then 1; hidden cell growth splits that bucket.
        val large = small.copy(
            entities = small.entities + (2..15).map {
                secret.copy(id = 10000L + it, x = it * 256f, y = 0f)
            },
        )
        assertPacketsEqual(project(ProjectionSession(1), small), project(ProjectionSession(1), large))
    }

    @Test
    fun `team visibility cache separates observers and refreshes for a replacement snapshot`() {
        val all = listOf(own, seen)
        val first = WorldSnapshot(0, all) { team, entity -> team == 1 && entity.id == seen.id }
        val index = ChunkIndex(all)
        assertEquals(2, index.visible(first, 1).size)
        assertEquals(listOf(seen.id), index.visible(first, 2).map { it.id })
        val replacement = first.copy(visibility = VisibilityOracle { _, _ -> false })
        assertEquals(listOf(own.id), index.visible(replacement, 1).map { it.id })
    }

    @Test
    fun `visibility entity cap fails before admitting oversized replica`() {
        assertFailsWith<IllegalArgumentException> {
            project(ProjectionSession(1, maxVisibleEntities = 1), world(0, listOf(own, seen), setOf(seen.id)))
        }
    }

    @Test
    fun `native corrections use admitted handles and never follow enemies into fog`() {
        val session = ProjectionSession(1, policy = ReplicationPolicy(60, 10), localSimulation = true)
        session.nativeCorrections = true
        val initial = project(session, world(0, listOf(own, seen, secret), setOf(seen.id)))
        val enemy = initial.upserts.single { it.ownerTeam == 2 }
        val samples = (1L..12L).flatMap { tick ->
            val entities = listOf(own, seen.copy(x = 35f, hitPoints = 50f), secret.copy(x = tick.toFloat()))
            val frame = project(session, world(tick, entities, setOf(seen.id)))
            assertTrue(frame.upserts.isEmpty())
            WireCodec.encodeProjection(frame).flatMap { WireCodec.decodeProjection(it).deltas }
        }
        val delta = samples.single()
        assertEquals(enemy.handle, delta.handle)
        assertEquals(UnitDelta.POSITION or UnitDelta.HEALTH, delta.mask)
        assertEquals(35f, delta.value.x)
        assertEquals(50f, delta.value.hitPoints)
        val hidden = project(session, world(13, listOf(own, seen, secret), emptySet()))
        assertEquals(listOf(enemy.handle), hidden.forgotten)
        assertTrue(hidden.deltas.isEmpty())
        assertNull(session.resolve(enemy.handle))
        for (tick in 14L..22L) {
            assertTrue(project(session, world(tick, listOf(own, seen.copy(x = 999f)), emptySet())).deltas.isEmpty())
        }
    }

    private fun unit(id: Long, owner: Int, type: String, x: Float, y: Float) =
        EntityState(id, owner, type, x, y, 100f, 0f)

    private fun world(tick: Long, entities: List<EntityState>, visible: Set<Long>) =
        WorldSnapshot(tick, entities) { _, entity -> entity.id in visible }

    private fun project(session: ProjectionSession, world: WorldSnapshot, full: Boolean = false) =
        session.project(world, ChunkIndex(world.entities), full)

    private fun assertPacketsEqual(a: ProjectionFrame, b: ProjectionFrame) {
        val left = WireCodec.encodeProjection(a)
        val right = WireCodec.encodeProjection(b)
        assertEquals(left.size, right.size)
        left.zip(right).forEach { (x, y) -> assertContentEquals(x, y) }
    }
}
