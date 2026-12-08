/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import io.github.rwpp.api.ui.theme.generated.*
import org.jetbrains.compose.resources.Font

@Composable
fun JostFonts(): FontFamily {
    return FontFamily(
        Font(Res.font.Jost_Regular, FontWeight.Normal),
        Font(Res.font.Jost_Thin, FontWeight.Thin),
        Font(Res.font.Jost_Light, FontWeight.Light),
        Font(Res.font.Jost_LightItalic, FontWeight.Light, FontStyle.Italic),
        Font(Res.font.Jost_ExtraLight, FontWeight.ExtraLight),
        Font(Res.font.Jost_ExtraLightItalic, FontWeight.ExtraLight, FontStyle.Italic),
        Font(Res.font.Jost_Medium, FontWeight.Medium),
        Font(Res.font.Jost_MediumItalic, FontWeight.Medium, FontStyle.Italic),
        Font(Res.font.Jost_ThinItalic, FontWeight.Thin, FontStyle.Italic),
        Font(Res.font.Jost_BoldItalic, FontWeight.Bold, FontStyle.Italic),
        Font(Res.font.Jost_Italic, FontWeight.Normal, FontStyle.Italic),
        Font(Res.font.Jost_ExtraBold, FontWeight.ExtraBold, FontStyle.Normal),
        Font(Res.font.Jost_SemiBold, FontWeight.SemiBold, FontStyle.Normal),
        Font(Res.font.Jost_SemiBoldItalic, FontWeight.SemiBold, FontStyle.Italic),
        Font(Res.font.Jost_ExtraBoldItalic, FontWeight.ExtraBold, FontStyle.Italic)
    )
}

@Composable
fun ValoraxFont(): FontFamily =
    FontFamily(
        Font(Res.font.Valorax_lg25V, FontWeight.Normal)
    )