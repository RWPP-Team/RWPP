package io.github.rwpp.game.camera

import io.github.rwpp.config.Settings
import io.github.rwpp.config.UNLIMITED_CAMERA_TILES
import kotlin.test.Test
import kotlin.test.assertEquals
import net.peanuuutz.tomlkt.Toml

class CameraBoundsTest {
    @Test
    fun legacyPixelSettingMigratesAtStandardScaleAndNewSettingWins() {
        val codec = Settings.serializer()
        val settings = Toml.decodeFromString(codec, "cameraOverscrollPixels = 260.0")
        assertEquals(13, settings.cameraOverscrollTiles)
        assertEquals(8, Toml.decodeFromString(codec, "allowCameraOverscroll = true").cameraOverscrollTiles)
        for (tiles in listOf(0, 8, 40, UNLIMITED_CAMERA_TILES)) {
            settings.cameraOverscrollTiles = tiles
            assertEquals(tiles, Toml.decodeFromString(codec, Toml.encodeToString(codec, settings)).cameraOverscrollTiles)
        }
    }

    @Test
    fun tileMarginIsAddedToVisibleViewportAndDoesNotScaleWithZoom() {
        for (viewport in listOf(400f, 800f, 1200f)) {
            assertEquals(2000f - viewport + 60f, cameraAxis(9999f, 2000f, viewport, 20, 3, false))
            assertEquals(-120f, cameraAxis(-9999f, 2000f, viewport, 40, 3, false))
        }
        assertEquals(-200f, cameraAxis(300f, 400f, 800f, 20, 0, false))
        assertEquals(-140f, cameraAxis(300f, 400f, 800f, 20, 3, false))
    }

    @Test
    fun unlimitedKeepsFinitePositionsAndConnectedAxesStillWrap() {
        for (x in listOf(-500000f, 600000f)) {
            assertEquals(x, cameraAxis(x, 2000f, 800f, 20, UNLIMITED_CAMERA_TILES, false))
        }
        assertEquals(0f, cameraAxis(Float.NaN, 2000f, 800f, 20, UNLIMITED_CAMERA_TILES, false))
        assertEquals(1990f, cameraAxis(-10f, 2000f, 800f, 20, UNLIMITED_CAMERA_TILES, true))
    }
}
