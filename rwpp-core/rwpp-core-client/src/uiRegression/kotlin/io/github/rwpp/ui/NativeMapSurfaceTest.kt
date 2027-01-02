package io.github.rwpp.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeMapSurfaceTest {
    @Test
    fun streamedMapHidesWallpaperOnlyDuringActivePlay() {
        assertTrue(nativeMapOwnsSurface(true, true, "", true))
        assertFalse(nativeMapOwnsSurface(true, false, "", true))
        assertFalse(nativeMapOwnsSurface(false, true, "", true))
        assertFalse(nativeMapOwnsSurface(true, true, "", false))
        assertFalse(nativeMapOwnsSurface(true, true, "assets\\maps\\menu_background\\map1.tmx", true))
        assertTrue(nativeMapOwnsSurface(true, true, "maps/skirmish/map.tmx", false))
    }
}
