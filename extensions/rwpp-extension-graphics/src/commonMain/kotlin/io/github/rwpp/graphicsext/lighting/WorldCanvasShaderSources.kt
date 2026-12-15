/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

/** The exact desktop fragment programs adapted for Android RuntimeShader / Skia RuntimeEffect. */
internal object WorldCanvasShaderSources {
    val TERRAIN by lazy { WorldShaderDialect.sksl(WorldTerrainShaderSources.FRAGMENT_SHADER, terrainMask = true) }
    val POST by lazy { WorldShaderDialect.sksl(WorldPostShaderSources.FRAGMENT_SHADER) }
    val POST_DISPLACEMENT by lazy { WorldShaderDialect.sksl(WorldPostShaderSources.DISPLACEMENT_FRAGMENT_SHADER) }
    val SHADOW by lazy { WorldShaderDialect.sksl(WorldShadowShaderSources.FRAGMENT_SHADER) }
    val UNIT_MASK by lazy { WorldShaderDialect.sksl(WorldUnitShaderSources.FRAGMENT_SHADER) }
    val BACKGROUND by lazy {
        WorldShaderDialect.sksl(
            WorldUnitShaderSources.BACKGROUND_FRAGMENT_SHADER,
            backgroundMask = true
        )
    }

    // Complete SkSL adaptations of all RWPP native-shader replacements.
    val NATIVE_PLAIN by lazy { WorldShaderDialect.sksl(NativeReplacementShaderSources.PLAIN_FRAGMENT_SHADER) }
    val NATIVE_ERROR by lazy { WorldShaderDialect.sksl(NativeReplacementShaderSources.ERROR_FRAGMENT_SHADER) }
    val NATIVE_POST_BASE by lazy { WorldShaderDialect.sksl(NativeReplacementShaderSources.POST_BASE_FRAGMENT_SHADER) }
    val NATIVE_POST_DISPLACEMENT by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.POST_DISPLACEMENT_FRAGMENT_SHADER)
    }
    val NATIVE_PURE_GREEN_TEAM_COLOR by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.PURE_GREEN_TEAM_COLOR_FRAGMENT_SHADER)
    }
    val NATIVE_HUE_SHIFT_TEAM_COLOR by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.HUE_SHIFT_TEAM_COLOR_FRAGMENT_SHADER)
    }
    val NATIVE_HUE_ADD_TEAM_COLOR by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.HUE_ADD_TEAM_COLOR_FRAGMENT_SHADER)
    }
}
