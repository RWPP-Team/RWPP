package io.github.rwpp.api.aoi.core

import kotlin.test.*

class ReplicaAtomicityTest {
    @Test
    fun `multipart projection commits a tick only after every part arrives`() {
        val view = ReplicaView()
        val initial = ProjectionFrame(1, true, listOf(unit(1)), emptyList())
        apply(view, initial)
        val before = view.entities
        val update = ProjectionFrame(2, false, (2..600).map(::unit), listOf(1))
        val parts = WireCodec.encodeProjection(update).map(WireCodec::decodeProjection)
        assertEquals(3, parts.size)
        parts.dropLast(1).forEach {
            assertFalse(view.accept(it))
            assertEquals(1L, view.tick)
            assertEquals(before, view.entities)
        }
        assertTrue(view.accept(parts.last()))
        assertEquals(2L, view.tick)
        assertEquals((2..600).toSet(), view.entities.keys)
    }

    @Test
    fun `missing reordered mismatched or repeated parts cannot partially replace the view`() {
        val parts = WireCodec.encodeProjection(ProjectionFrame(2, true, (1..600).map(::unit), emptyList()))
            .map(WireCodec::decodeProjection)
        for (invalid in listOf(
            parts[2],
            parts[1].copy(tick = 3),
            parts[1].copy(full = false),
            parts[1].copy(count = 4),
            parts[0],
        )) {
            val view = ReplicaView()
            apply(view, ProjectionFrame(1, true, listOf(unit(999)), emptyList()))
            assertFalse(view.accept(parts[0]))
            assertFailsWith<Exception> { view.accept(invalid) }
            assertEquals(1L, view.tick)
            assertEquals(setOf(999), view.entities.keys)
        }
        assertFailsWith<Exception> { ReplicaView().accept(parts[1]) }
    }

    @Test
    fun `full resync replaces all replicas including at the current tick`() {
        val view = ReplicaView()
        apply(view, ProjectionFrame(3, true, listOf(unit(1), unit(2)), emptyList()))
        apply(view, ProjectionFrame(3, true, listOf(unit(3)), emptyList()))
        assertEquals(setOf(3), view.entities.keys)
        assertFailsWith<Exception> { apply(view, ProjectionFrame(3, false, emptyList(), emptyList())) }
        assertFailsWith<Exception> { apply(view, ProjectionFrame(2, true, emptyList(), emptyList())) }
    }

    @Test
    fun `replica limit failure keeps previously committed tick intact`() {
        val view = ReplicaView(maxEntities = 1)
        apply(view, ProjectionFrame(1, true, listOf(unit(1)), emptyList()))
        assertFailsWith<Exception> {
            apply(
                view,
                ProjectionFrame(2, true, listOf(unit(2), unit(3)), emptyList()),
            )
        }
        assertEquals(1L, view.tick)
        assertEquals(setOf(1), view.entities.keys)
    }

    @Test
    fun `projection codec rejects malformed counts nonfinite values and trailing bytes`() {
        val part = WireCodec.encodeProjection(ProjectionFrame(1, true, listOf(unit(1)), emptyList())).single()
        val invalidCount = part.copyOf().also {
            it[12] = 0
            it[13] = 0
        }
        assertFailsWith<Exception> { WireCodec.decodeProjection(invalidCount) }
        val nonfinite =
            WireCodec.encodeProjection(ProjectionFrame(1, true, listOf(unit(1).copy(x = Float.NaN)), emptyList()))
                .single()
        assertFailsWith<Exception> { WireCodec.decodeProjection(nonfinite) }
        assertFailsWith<Exception> { WireCodec.decodeProjection(part + byteArrayOf(0)) }
        assertFailsWith<Exception> { WireCodec.decodeProjection(part.copyOf(part.size - 1)) }
    }

    private fun unit(handle: Int) = ReplicaUnit(handle, 1, "tank", handle.toFloat(), 0f, 100f, 0f)

    private fun apply(view: ReplicaView, frame: ProjectionFrame) {
        WireCodec.encodeProjection(frame).forEach { view.accept(WireCodec.decodeProjection(it)) }
    }
}
