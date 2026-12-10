/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.theme.gemini

import io.github.rwpp.api.ui.theme.RwppDialogTransitionKind
import io.github.rwpp.api.ui.theme.RwppSceneTransitionKind
import io.github.rwpp.api.ui.theme.RwppThemeRegistry
import io.github.rwpp.api.ui.theme.RwppThemeSoundSource
import io.github.rwpp.api.ui.theme.RwppUiSoundSlot
import io.github.rwpp.api.ui.theme.themes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeminiThemeExtensionTest {
    @AfterTest
    fun tearDown() {
        RwppThemeRegistry.clearCustomThemes()
    }

    @Test
    fun definitionRegistersCleanlyAndExposesCelestialStyle() {
        val handle = RwppThemeRegistry.register(GeminiThemeSpec.definition)
        val registered = RwppThemeRegistry.find(GeminiThemeSpec.THEME_ID)
        assertNotNull(registered)
        assertEquals(GeminiThemeSpec.EXTENSION_ID, registered.extensionId)
        assertTrue(registered.style.requiresAnimationClock)
        assertEquals(RwppDialogTransitionKind.CELESTIAL_BLOOM, registered.style.transition.dialogEffect)
        assertEquals(RwppSceneTransitionKind.STARLIGHT_VEIL, registered.style.transition.sceneEffect)
        assertNotNull(registered.style.panel.backgroundPainter)
        assertNotNull(registered.style.panel.foregroundPainter)
        assertNotNull(registered.style.ambient.backdropPainter)
        assertNotNull(registered.style.input.backgroundPainter)
        assertNotNull(registered.style.toggle.indicatorPainter)
        assertNotNull(registered.style.slider.trackPainter)
        assertNotNull(registered.style.slider.thumbPainter)
        assertNotNull(registered.style.navigation.tabBackgroundPainter)
        assertNotNull(registered.style.scrollbar.trackPainter)
        assertNotNull(registered.style.scrollbar.thumbPainter)
        assertNotNull(registered.style.listCard.headerBackgroundPainter)
        assertNotNull(registered.style.listCard.backgroundPainter)
        assertNotNull(registered.style.listCard.foregroundPainter)
        for (slot in RwppUiSoundSlot.entries) {
            val source = assertIs<RwppThemeSoundSource.AudioBytes>(registered.style.sounds.resolve(slot))
            assertEquals("wav", source.formatExtension)
            val bytes = source.bytesProvider()
            assertTrue(bytes.size > 44, "WAV buffer for $slot must contain audio samples")
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        }
        assertTrue(GeminiThemeSpec.THEME_ID in themes)

        handle.close()
        assertNull(RwppThemeRegistry.find(GeminiThemeSpec.THEME_ID))
    }
}
