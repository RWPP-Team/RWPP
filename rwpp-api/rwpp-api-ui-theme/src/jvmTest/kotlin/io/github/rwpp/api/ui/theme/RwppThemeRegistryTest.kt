/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RwppThemeRegistryTest {
    @AfterTest
    fun tearDown() {
        RwppThemeRegistry.clearCustomThemes()
    }

    @Test
    fun builtInThemesAreAvailableAndDefaultResolvesFallback() {
        assertTrue(RwppThemeRegistry.isBuiltIn("RWPP"))
        assertTrue("RWPP" in themes)
        assertEquals("RWPP", RwppThemeRegistry.resolve("DoesNotExist").id)
    }

    @Test
    fun registerReplaceAndUnregisterAreTokenScopedAndBumpRevision() {
        val rev0 = RwppThemeRegistry.revision
        val first = RwppThemeDefinition(
            id = "Test Theme",
            colorScheme = darkColorScheme(primary = Color(0xFF112233)),
            extensionId = "io.github.test",
        )
        val handle1 = RwppThemeRegistry.register(first)
        val rev1 = RwppThemeRegistry.revision
        assertTrue(rev1 > rev0)
        assertEquals(Color(0xFF112233), RwppThemeRegistry.find("Test Theme")?.colorScheme?.primary)
        assertEquals(Color(0xFF112233), themes["Test Theme"]?.primary)

        val second = first.copy(colorScheme = darkColorScheme(primary = Color(0xFF445566)))
        val handle2 = RwppThemeRegistry.register(second)
        assertEquals(Color(0xFF445566), RwppThemeRegistry.find("Test Theme")?.colorScheme?.primary)

        // Closing the superseded handle must not evict the newer registration.
        handle1.close()
        assertNotNull(RwppThemeRegistry.find("Test Theme"))

        handle2.close()
        assertNull(RwppThemeRegistry.find("Test Theme"))
        assertFalse("Test Theme" in themes)
    }
}
