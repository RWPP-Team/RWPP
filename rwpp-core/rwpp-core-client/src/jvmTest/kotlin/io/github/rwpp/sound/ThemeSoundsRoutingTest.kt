package io.github.rwpp.sound

import io.github.rwpp.api.ui.theme.RwppThemeDefinition
import io.github.rwpp.api.ui.theme.RwppThemeRegistry
import io.github.rwpp.api.ui.theme.RwppThemeSoundSource
import io.github.rwpp.api.ui.theme.RwppThemeSoundStyle
import io.github.rwpp.api.ui.theme.RwppThemeStyle
import io.github.rwpp.api.ui.theme.RwppUiSoundSlot
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ThemeSoundsRoutingTest {
    @AfterTest
    fun tearDown() {
        RwppThemeRegistry.selectTheme("RWPP")
        RwppThemeRegistry.clearCustomThemes()
    }

    @Test
    fun `Sounds resolves active theme sound palette dynamically when theme changes`() {
        assertEquals(RwppThemeSoundSource.Default, Sounds.resolveActiveSoundSource(RwppUiSoundSlot.SELECT))
        assertEquals(RwppThemeSoundSource.Default, Sounds.resolveActiveSoundSource(RwppUiSoundSlot.CANCEL))

        val base = RwppThemeRegistry.resolve("RWPP")
        val customTheme = RwppThemeDefinition(
            id = "Test Sound Theme",
            colorScheme = base.colorScheme,
            style = RwppThemeStyle(
                sounds = RwppThemeSoundStyle(
                    hover = RwppThemeSoundSource.Silent,
                    select = RwppThemeSoundSource.NativeGameSound("click", volumeScale = 0.9f, pitch = 1.05f),
                    cancel = RwppThemeSoundSource.AudioBytes("test_cancel") { byteArrayOf(1, 2, 3) },
                ),
            ),
        )
        val registration = RwppThemeRegistry.register(customTheme)
        try {
            assertEquals(true, RwppThemeRegistry.selectTheme("Test Sound Theme"))
            assertEquals(RwppThemeSoundSource.Silent, Sounds.resolveActiveSoundSource(RwppUiSoundSlot.HOVER))
            val selectSource = assertIs<RwppThemeSoundSource.NativeGameSound>(
                Sounds.resolveActiveSoundSource(RwppUiSoundSlot.SELECT),
            )
            assertEquals("click", selectSource.id)
            assertEquals(1.05f, selectSource.pitch)
            val cancelSource = assertIs<RwppThemeSoundSource.AudioBytes>(
                Sounds.resolveActiveSoundSource(RwppUiSoundSlot.CANCEL),
            )
            assertEquals("test_cancel", cancelSource.cacheKey)
            assertEquals(RwppThemeSoundSource.Default, Sounds.resolveActiveSoundSource(RwppUiSoundSlot.SWIPE))
        } finally {
            registration.close()
        }

        // Unregistering falls back cleanly to built-in default sounds.
        assertEquals(RwppThemeSoundSource.Default, Sounds.resolveActiveSoundSource(RwppUiSoundSlot.SELECT))
    }
}
