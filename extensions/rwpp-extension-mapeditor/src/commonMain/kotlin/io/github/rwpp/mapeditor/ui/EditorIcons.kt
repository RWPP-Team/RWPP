/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import io.github.rwpp.mapeditor.editor.Tool

/**
 * Google Material Icons (24×24dp Apache-2.0 paths) for map editing tools and primary controls.
 */
object EditorIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.White),
                pathFillType = PathFillType.NonZero,
                pathBuilder = block,
            )
        }.build()

    fun forTool(tool: Tool): ImageVector = when (tool) {
        Tool.PAN -> Pan
        Tool.BRUSH -> Brush
        Tool.AUTOTILE -> AutoTile
        Tool.ERASE -> Erase
        Tool.RECT -> Rect
        Tool.FILL -> Fill
        Tool.PICKER -> Picker
        Tool.OBJECT -> ObjectTool
        Tool.UNIT -> UnitTool
    }

    /** Material `open_with` (pan / drag view). */
    val Pan: ImageVector by lazy {
        icon("Pan") {
            moveTo(10f, 9f); horizontalLineToRelative(4f); verticalLineTo(6f); horizontalLineToRelative(3f)
            lineToRelative(-5f, -5f); lineToRelative(-5f, 5f); horizontalLineToRelative(3f); verticalLineToRelative(3f); close()
            moveTo(9f, 10f); horizontalLineTo(6f); verticalLineTo(7f); lineToRelative(-5f, 5f); lineToRelative(5f, 5f)
            verticalLineToRelative(-3f); horizontalLineToRelative(3f); verticalLineToRelative(-4f); close()
            moveTo(23f, 12f); lineToRelative(-5f, -5f); verticalLineToRelative(3f); horizontalLineToRelative(-3f)
            verticalLineToRelative(4f); horizontalLineToRelative(3f); verticalLineToRelative(3f); lineToRelative(5f, -5f); close()
            moveTo(14f, 15f); horizontalLineToRelative(-4f); verticalLineToRelative(3f); horizontalLineTo(7f)
            lineToRelative(5f, 5f); lineToRelative(5f, -5f); horizontalLineToRelative(-3f); verticalLineToRelative(-3f); close()
        }
    }

    /** Material `brush`. */
    val Brush: ImageVector by lazy {
        icon("Brush") {
            moveTo(7f, 14f)
            curveToRelative(-1.66f, 0f, -3f, 1.34f, -3f, 3f)
            curveToRelative(0f, 1.31f, -1.16f, 2f, -2f, 2f)
            curveToRelative(0.92f, 1.22f, 2.49f, 2f, 4f, 2f)
            curveToRelative(2.21f, 0f, 4f, -1.79f, 4f, -4f)
            curveToRelative(0f, -1.66f, -1.34f, -3f, -3f, -3f); close()
            moveTo(20.71f, 4.63f); lineToRelative(-1.34f, -1.34f)
            curveToRelative(-0.39f, -0.39f, -1.02f, -0.39f, -1.41f, 0f)
            lineTo(9f, 12.25f); lineTo(11.75f, 15f); lineToRelative(8.96f, -8.96f)
            curveToRelative(0.39f, -0.39f, 0.39f, -1.02f, 0f, -1.41f); close()
        }
    }

    /** Material `auto_fix_high` (NotTiled-style auto-tile paint brush). */
    val AutoTile: ImageVector by lazy {
        icon("AutoTile") {
            moveTo(20f, 7f); lineToRelative(0.94f, -2.06f); lineTo(23f, 4f); lineToRelative(-2.06f, -0.94f)
            lineTo(20f, 1f); lineToRelative(-0.94f, 2.06f); lineTo(17f, 4f); lineToRelative(2.06f, 0.94f); close()
            moveTo(8.5f, 7f); lineToRelative(0.94f, -2.06f); lineTo(11.5f, 4f); lineToRelative(-2.06f, -0.94f)
            lineTo(8.5f, 1f); lineToRelative(-0.94f, 2.06f); lineTo(5.5f, 4f); lineToRelative(2.06f, 0.94f); close()
            moveTo(20f, 12.5f); lineToRelative(-0.94f, 2.06f); lineToRelative(-2.06f, 0.94f); lineToRelative(2.06f, 0.94f)
            lineToRelative(0.94f, 2.06f); lineToRelative(0.94f, -2.06f); lineTo(23f, 15.5f); lineToRelative(-2.06f, -0.94f); close()
            moveTo(17.71f, 9.12f); lineToRelative(-2.83f, -2.83f)
            curveToRelative(-0.39f, -0.39f, -1.02f, -0.39f, -1.41f, 0f)
            lineTo(2.29f, 17.46f); curveToRelative(-0.39f, 0.39f, -0.39f, 1.02f, 0f, 1.41f)
            lineToRelative(2.83f, 2.83f); curveToRelative(0.39f, 0.39f, 1.02f, 0.39f, 1.41f, 0f)
            lineToRelative(11.18f, -11.17f); curveToRelative(0.39f, -0.39f, 0.39f, -1.03f, 0f, -1.41f); close()
            moveTo(14.21f, 11.21f); lineToRelative(-1.42f, -1.42f); lineToRelative(1.38f, -1.38f); lineToRelative(1.42f, 1.42f); close()
        }
    }

    /** Material `ink_eraser` (eraser block + baseline). */
    val Erase: ImageVector by lazy {
        icon("Erase") {
            moveTo(16.24f, 3.56f); lineToRelative(4.95f, 4.94f)
            curveToRelative(0.78f, 0.79f, 0.78f, 2.05f, 0f, 2.84f)
            lineTo(12f, 20.53f); curveToRelative(-0.78f, 0.78f, -2.05f, 0.78f, -2.83f, 0f)
            lineTo(2.81f, 14.17f); curveToRelative(-0.78f, -0.78f, -0.78f, -2.05f, 0f, -2.83f)
            lineToRelative(10.6f, -10.6f); curveToRelative(0.78f, -0.78f, 2.05f, -0.78f, 2.83f, 0f); close()
            moveTo(4.22f, 12.76f); lineToRelative(5.66f, 5.66f); lineToRelative(3.54f, -3.54f)
            lineToRelative(-5.66f, -5.66f); lineToRelative(-3.54f, 3.54f); close()
            moveTo(13f, 20f); horizontalLineToRelative(9f); verticalLineToRelative(2f); horizontalLineToRelative(-9f); close()
        }
    }

    /** Material `crop_square` (rectangle fill tool). */
    val Rect: ImageVector by lazy {
        icon("Rect") {
            moveTo(18f, 4f); horizontalLineTo(6f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(12f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(12f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(6f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
            moveTo(18f, 18f); horizontalLineTo(6f); verticalLineTo(6f); horizontalLineToRelative(12f); verticalLineToRelative(12f); close()
            moveTo(8f, 8f); horizontalLineToRelative(8f); verticalLineToRelative(8f); horizontalLineTo(8f); close()
        }
    }

    /** Material `format_color_fill` (flood fill bucket). */
    val Fill: ImageVector by lazy {
        icon("Fill") {
            moveTo(16.56f, 8.94f); lineTo(7.62f, 0f); lineTo(6.21f, 1.41f); lineToRelative(2.38f, 2.38f)
            lineTo(3.44f, 8.94f); curveToRelative(-0.59f, 0.59f, -0.59f, 1.54f, 0f, 2.12f)
            lineToRelative(5.5f, 5.5f); curveToRelative(0.29f, 0.29f, 0.68f, 0.44f, 1.06f, 0.44f)
            reflectiveCurveToRelative(0.77f, -0.15f, 1.06f, -0.44f); lineToRelative(5.5f, -5.5f)
            curveToRelative(0.59f, -0.58f, 0.59f, -1.53f, 0f, -2.12f); close()
            moveTo(5.21f, 10f); lineTo(10f, 5.21f); lineTo(14.79f, 10f); horizontalLineTo(5.21f); close()
            moveTo(19f, 11.5f); curveToRelative(0f, 0f, -2f, 2.17f, -2f, 3.5f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); reflectiveCurveToRelative(2f, -0.9f, 2f, -2f)
            curveToRelative(0f, -1.33f, -2f, -3.5f, -2f, -3.5f); close()
            moveTo(2f, 20f); horizontalLineToRelative(20f); verticalLineToRelative(3f); horizontalLineTo(2f); close()
        }
    }

    /** Material `colorize` (eyedropper / tile picker). */
    val Picker: ImageVector by lazy {
        icon("Picker") {
            moveTo(20.71f, 5.63f); lineToRelative(-2.34f, -2.34f)
            curveToRelative(-0.39f, -0.39f, -1.02f, -0.39f, -1.41f, 0f)
            lineToRelative(-3.12f, 3.12f); lineToRelative(-1.93f, -1.91f); lineToRelative(-1.41f, 1.41f)
            lineToRelative(1.42f, 1.42f); lineTo(3f, 16.25f); verticalLineTo(21f); horizontalLineToRelative(4.75f)
            lineToRelative(8.92f, -8.92f); lineToRelative(1.42f, 1.42f); lineToRelative(1.41f, -1.41f)
            lineToRelative(-1.92f, -1.92f); lineToRelative(3.12f, -3.12f)
            curveToRelative(0.4f, -0.4f, 0.4f, -1.03f, 0.01f, -1.42f); close()
            moveTo(6.92f, 19f); lineTo(5f, 17.08f); lineToRelative(8.06f, -8.06f); lineToRelative(1.92f, 1.92f)
            lineTo(6.92f, 19f); close()
        }
    }

    /** Material `category` / `interests` (triggers & objects). */
    val ObjectTool: ImageVector by lazy {
        icon("ObjectTool") {
            moveTo(12f, 2f); lineToRelative(-5.5f, 9f); horizontalLineToRelative(11f); close()
            moveTo(17.5f, 13f); curveToRelative(-2.49f, 0f, -4.5f, 2.01f, -4.5f, 4.5f)
            reflectiveCurveToRelative(2.01f, 4.5f, 4.5f, 4.5f); reflectiveCurveToRelative(4.5f, -2.01f, 4.5f, -4.5f)
            reflectiveCurveToRelative(-2.01f, -4.5f, -4.5f, -4.5f); close()
            moveTo(3f, 13.5f); horizontalLineToRelative(8f); verticalLineToRelative(8f); horizontalLineTo(3f); close()
        }
    }

    /** Material `military_tech` / `shield` (unit placement). */
    val UnitTool: ImageVector by lazy {
        icon("UnitTool") {
            moveTo(12f, 1f); lineTo(3f, 5f); verticalLineToRelative(6f)
            curveToRelative(0f, 5.55f, 3.84f, 10.74f, 9f, 12f)
            curveToRelative(5.16f, -1.26f, 9f, -6.45f, 9f, -12f); verticalLineTo(5f); lineToRelative(-9f, -4f); close()
            moveTo(12f, 11.99f); horizontalLineToRelative(7f)
            curveToRelative(-0.53f, 4.12f, -3.28f, 7.79f, -7f, 8.94f); verticalLineTo(12f); horizontalLineTo(5f)
            verticalLineTo(6.3f); lineToRelative(7f, -3.11f); verticalLineToRelative(8.8f); close()
        }
    }

    /** Material `play_arrow` (live playtest). */
    val Play: ImageVector by lazy {
        icon("Play") {
            moveTo(8f, 5f); verticalLineToRelative(14f); lineToRelative(11f, -7f); close()
        }
    }

    /** Material `science` (sandbox playtest). */
    val Sandbox: ImageVector by lazy {
        icon("Sandbox") {
            moveTo(19.8f, 18.4f); lineTo(14f, 10.67f); verticalLineTo(6.5f); horizontalLineToRelative(1.35f)
            curveToRelative(0.36f, 0f, 0.65f, -0.29f, 0.65f, -0.65f); verticalLineToRelative(-0.7f)
            curveToRelative(0f, -0.36f, -0.29f, -0.65f, -0.65f, -0.65f); horizontalLineToRelative(-6.7f)
            curveToRelative(-0.36f, 0f, -0.65f, 0.29f, -0.65f, 0.65f); verticalLineToRelative(0.7f)
            curveToRelative(0f, 0.36f, 0.29f, 0.65f, 0.65f, 0.65f); horizontalLineTo(10f); verticalLineToRelative(4.17f)
            lineTo(4.2f, 18.4f); curveToRelative(-0.49f, 0.66f, -0.02f, 1.6f, 0.8f, 1.6f); horizontalLineToRelative(14f)
            curveToRelative(0.82f, 0f, 1.29f, -0.94f, 0.8f, -1.6f); close()
        }
    }

    /** Material `tune` (sandbox data editor). */
    val SandboxData: ImageVector by lazy {
        icon("SandboxData") {
            moveTo(3f, 17f); verticalLineToRelative(2f); horizontalLineToRelative(6f); verticalLineToRelative(-2f); horizontalLineTo(3f); close()
            moveTo(3f, 5f); verticalLineToRelative(2f); horizontalLineToRelative(10f); verticalLineTo(5f); horizontalLineTo(3f); close()
            moveTo(13f, 21f); verticalLineToRelative(-2f); horizontalLineToRelative(8f); verticalLineToRelative(-2f); horizontalLineToRelative(-8f)
            verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); horizontalLineToRelative(2f); close()
            moveTo(7f, 9f); verticalLineToRelative(2f); horizontalLineTo(3f); verticalLineToRelative(2f); horizontalLineToRelative(4f)
            verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineTo(9f); horizontalLineTo(7f); close()
            moveTo(21f, 13f); verticalLineToRelative(-2f); horizontalLineTo(11f); verticalLineToRelative(2f); horizontalLineToRelative(10f); close()
            moveTo(15f, 9f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(4f); verticalLineTo(5f)
            horizontalLineToRelative(-4f); verticalLineTo(3f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); close()
        }
    }

    /** Material `timeline` / `show_chart` (survival wave curves). */
    val Survival: ImageVector by lazy {
        icon("Survival") {
            moveTo(3.5f, 18.49f); lineToRelative(6f, -6.01f); lineToRelative(4f, 4f); lineTo(22f, 6.92f)
            lineToRelative(-1.41f, -1.41f); lineToRelative(-7.09f, 7.97f); lineToRelative(-4f, -4f)
            lineTo(2f, 16.99f); close()
        }
    }

    /** Material `undo`. */
    val Undo: ImageVector by lazy {
        icon("Undo") {
            moveTo(12.5f, 8f); curveToRelative(-2.65f, 0f, -5.05f, 0.99f, -6.9f, 2.6f)
            lineTo(2f, 7f); verticalLineToRelative(9f); horizontalLineToRelative(9f); lineToRelative(-3.62f, -3.62f)
            curveToRelative(1.39f, -1.16f, 3.16f, -1.88f, 5.12f, -1.88f)
            curveToRelative(3.54f, 0f, 6.55f, 2.31f, 7.6f, 5.5f); lineToRelative(2.37f, -0.78f)
            curveTo(21.08f, 11.03f, 17.15f, 8f, 12.5f, 8f); close()
        }
    }

    /** Material `redo`. */
    val Redo: ImageVector by lazy {
        icon("Redo") {
            moveTo(18.4f, 10.6f); curveTo(16.55f, 8.99f, 14.15f, 8f, 11.5f, 8f)
            curveToRelative(-4.65f, 0f, -8.58f, 3.03f, -9.96f, 7.22f); lineTo(3.9f, 16f)
            curveToRelative(1.05f, -3.19f, 4.05f, -5.5f, 7.6f, -5.5f)
            curveToRelative(1.95f, 0f, 3.73f, 0.72f, 5.12f, 1.88f); lineTo(13f, 16f); horizontalLineToRelative(9f)
            verticalLineTo(7f); lineToRelative(-3.6f, 3.6f); close()
        }
    }

    /** Material `grid_on`. */
    val Grid: ImageVector by lazy {
        icon("Grid") {
            moveTo(20f, 2f); horizontalLineTo(4f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(16f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(16f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(4f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
            moveTo(8f, 20f); horizontalLineTo(4f); verticalLineToRelative(-4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(8f, 14f); horizontalLineTo(4f); verticalLineToRelative(-4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(8f, 8f); horizontalLineTo(4f); verticalLineTo(4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(14f, 20f); horizontalLineToRelative(-4f); verticalLineToRelative(-4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(14f, 14f); horizontalLineToRelative(-4f); verticalLineToRelative(-4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(14f, 8f); horizontalLineToRelative(-4f); verticalLineTo(4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(20f, 20f); horizontalLineToRelative(-4f); verticalLineToRelative(-4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(20f, 14f); horizontalLineToRelative(-4f); verticalLineToRelative(-4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
            moveTo(20f, 8f); horizontalLineToRelative(-4f); verticalLineTo(4f); horizontalLineToRelative(4f); verticalLineToRelative(4f); close()
        }
    }

    /** Material `layers`. */
    val Layers: ImageVector by lazy {
        icon("Layers") {
            moveTo(11.99f, 18.54f); lineToRelative(-7.37f, -5.73f); lineTo(3f, 14.07f); lineToRelative(9f, 7f)
            lineToRelative(9f, -7f); lineToRelative(-1.63f, -1.27f); lineToRelative(-7.38f, 5.74f); close()
            moveTo(12f, 16f); lineToRelative(7.36f, -5.73f); lineTo(21f, 9f); lineToRelative(-9f, -7f)
            lineToRelative(-9f, 7f); lineToRelative(1.63f, 1.27f); lineTo(12f, 16f); close()
        }
    }

    /** Material `apps` (tilesets palette). */
    val Tilesets: ImageVector by lazy {
        icon("Tilesets") {
            moveTo(4f, 8f); horizontalLineToRelative(4f); verticalLineTo(4f); horizontalLineTo(4f); verticalLineToRelative(4f); close()
            moveTo(10f, 20f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
            moveTo(4f, 20f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineTo(4f); verticalLineToRelative(4f); close()
            moveTo(4f, 14f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineTo(4f); verticalLineToRelative(4f); close()
            moveTo(10f, 14f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
            moveTo(16f, 4f); verticalLineToRelative(4f); horizontalLineToRelative(4f); verticalLineTo(4f); horizontalLineToRelative(-4f); close()
            moveTo(10f, 8f); horizontalLineToRelative(4f); verticalLineTo(4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
            moveTo(16f, 14f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
            moveTo(16f, 20f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
        }
    }

    /** Material `fit_screen`. */
    val Fit: ImageVector by lazy {
        icon("Fit") {
            moveTo(17f, 4f); horizontalLineToRelative(3f); curveToRelative(1.1f, 0f, 2f, 0.9f, 2f, 2f); verticalLineToRelative(2f)
            horizontalLineToRelative(-2f); verticalLineTo(6f); horizontalLineToRelative(-3f); verticalLineTo(4f); close()
            moveTo(4f, 8f); verticalLineTo(6f); horizontalLineToRelative(3f); verticalLineTo(4f); horizontalLineTo(4f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(2f); horizontalLineToRelative(2f); close()
            moveTo(20f, 16f); verticalLineToRelative(2f); horizontalLineToRelative(-3f); verticalLineToRelative(2f); horizontalLineToRelative(3f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); close()
            moveTo(7f, 18f); horizontalLineTo(4f); verticalLineToRelative(-2f); horizontalLineTo(2f); verticalLineToRelative(2f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(3f); verticalLineToRelative(-2f); close()
            moveTo(18f, 8f); horizontalLineTo(6f); verticalLineToRelative(8f); horizontalLineToRelative(12f); verticalLineTo(8f); close()
        }
    }

    /** Material `map` (minimap). */
    val Minimap: ImageVector by lazy {
        icon("Minimap") {
            moveTo(20.5f, 3f); lineToRelative(-0.16f, 0.03f); lineTo(15f, 5.1f); lineTo(9f, 3f); lineTo(3.36f, 4.9f)
            curveToRelative(-0.21f, 0.07f, -0.36f, 0.25f, -0.36f, 0.48f); verticalLineTo(20.5f)
            curveToRelative(0f, 0.28f, 0.22f, 0.5f, 0.5f, 0.5f); lineToRelative(0.16f, -0.03f); lineTo(9f, 18.9f)
            lineToRelative(6f, 2.1f); lineToRelative(5.64f, -1.9f); curveToRelative(0.21f, -0.07f, 0.36f, -0.25f, 0.36f, -0.48f)
            verticalLineTo(3.5f); curveToRelative(0f, -0.28f, -0.22f, -0.5f, -0.5f, -0.5f); close()
            moveTo(15f, 19f); lineToRelative(-6f, -2.11f); verticalLineTo(5f); lineToRelative(6f, 2.11f); verticalLineTo(19f); close()
        }
    }

    /** Material `menu`. */
    val Menu: ImageVector by lazy {
        icon("Menu") {
            moveTo(3f, 18f); horizontalLineToRelative(18f); verticalLineToRelative(-2f); horizontalLineTo(3f); verticalLineToRelative(2f); close()
            moveTo(3f, 13f); horizontalLineToRelative(18f); verticalLineToRelative(-2f); horizontalLineTo(3f); verticalLineToRelative(2f); close()
            moveTo(3f, 6f); verticalLineToRelative(2f); horizontalLineToRelative(18f); verticalLineTo(6f); horizontalLineTo(3f); close()
        }
    }
}
