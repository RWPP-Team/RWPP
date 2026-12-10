/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.theme.librocket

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

class LibRocketThemeExtensionTest {
    @AfterTest
    fun tearDown() {
        RwppThemeRegistry.clearCustomThemes()
    }

    @Test
    fun definitionRegistersCleanlyAndUnregistersOnClose() {
        val handle = RwppThemeRegistry.register(LibRocketThemeSpec.definition)
        val registered = RwppThemeRegistry.find(LibRocketThemeSpec.THEME_ID)
        assertNotNull(registered)
        assertEquals(LibRocketThemeSpec.EXTENSION_ID, registered.extensionId)
        assertEquals(RwppDialogTransitionKind.CLASSIC_POP, registered.style.transition.dialogEffect)
        assertEquals(RwppSceneTransitionKind.CLASSIC_FADE, registered.style.transition.sceneEffect)
        assertNotNull(registered.style.panel.foregroundPainter)
        assertNotNull(registered.style.button.buttonBackgroundPainter)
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
            val source = assertIs<RwppThemeSoundSource.NativeGameSound>(registered.style.sounds.resolve(slot))
            assertTrue(source.id in setOf("click", "clickAdd", "clickRemove"), "Unexpected sound id ${source.id} for $slot")
        }
        assertTrue(LibRocketThemeSpec.THEME_ID in themes)

        handle.close()
        assertNull(RwppThemeRegistry.find(LibRocketThemeSpec.THEME_ID))
    }
}
