package io.github.rwpp.graphicsext.audio

import io.github.rwpp.api.extension.SoundPackBridge
import io.github.rwpp.api.extension.SoundPackPreferences
import io.github.rwpp.graphicsext.GraphicsExtensionSettings
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class SoundPackMigrationTest {
    @Test
    fun migratesLegacyAudioOnceAndRetainsLaterGraphicsChoices() {
        val directory = Files.createTempDirectory("rwpp-audio-migration").toFile()
        val previous = SoundPackBridge.legacyPreferences
        try {
            SoundPackBridge.legacyPreferences = { SoundPackPreferences(false, false, 0.3f) }
            GraphicsExtensionSettings.resetDefaults()
            GraphicsExtensionSettings.initialize(directory)
            assertEquals(SoundPackPreferences(false, false, 0.3f), GraphicsExtensionSettings.audioPreferences())
            GraphicsExtensionSettings.enhancedGameSounds = true
            GraphicsExtensionSettings.worldAmbienceVolume = 0.6f
            GraphicsExtensionSettings.save()

            SoundPackBridge.legacyPreferences = { SoundPackPreferences(false, true, 1.5f) }
            GraphicsExtensionSettings.resetDefaults()
            GraphicsExtensionSettings.initialize(directory)
            assertEquals(SoundPackPreferences(true, false, 0.6f), GraphicsExtensionSettings.audioPreferences())
        } finally {
            SoundPackBridge.legacyPreferences = previous
            GraphicsExtensionSettings.resetDefaults()
            directory.deleteRecursively()
        }
    }

}
