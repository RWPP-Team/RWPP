package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.modCatalogDigest
import io.github.rwpp.api.aoi.rwml.modWireId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ModUnitCatalogTest {
    @Test fun `peers with the same native definitions agree independently of load order`() {
        val tank = modWireId("tank", 1)
        val plane = modWireId("plane", 7)
        val host = modCatalogDigest(listOf(tank, plane))
        assertEquals("@mod/1/tank", tank)
        assertContentEquals(host, modCatalogDigest(listOf(plane, tank)))
        assertFalse(host.contentEquals(modCatalogDigest(listOf(modWireId("tank", 2), plane))))
        assertFalse(host.contentEquals(modCatalogDigest(listOf(tank))))
    }

    @Test fun `wire names are bounded by the group checkpoint protocol`() {
        assertFailsWith<IllegalArgumentException> { modWireId("a".repeat(128), 1) }
        assertFailsWith<IllegalArgumentException> { modWireId(" ", 1) }
    }
}
