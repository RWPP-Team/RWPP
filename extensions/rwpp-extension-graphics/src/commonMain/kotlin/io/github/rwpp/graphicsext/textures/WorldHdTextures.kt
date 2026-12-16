/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.textures

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.R
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.TeamColorMode
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.map.MetaMapTileSet
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.gameFramework.render.UniquePaint
import io.github.rwpp.api.extension.WorldTextureOverrideHook
import io.github.rwpp.graphicsext.lighting.WorldGraphicsEnhancements
import io.github.rwpp.graphicsext.lighting.enableCrispMipmapsForTexture
import io.github.rwpp.graphicsext.lighting.enableNativePaintFilteringViaHost
import io.github.rwpp.graphicsext.lighting.isPaintAlreadySmooth
import io.github.rwpp.graphicsext.lighting.loadHdTextureFromResource
import io.github.rwpp.graphicsext.lighting.withFilteredPaintViaHost
import kotlin.math.roundToInt

/**
 * High-definition vanilla sprite replacement registry owned by `io.github.rwpp.graphics`.
 *
 * Supports:
 * - Vanilla `R.drawable.*` sprites (effects, projectiles, props, units, buildings).
 * - Team-colored variant arrays (`Team.getTeamColorVariants`) via lazy HD team coloring.
 * - Normalized `assets/...` paths for built-in custom INI units and tilesets.
 *
 * Invariants:
 * - Vanilla [BitmapOrTexture] & `ImageStrip` logical dimensions are NEVER mutated.
 * - Draw-time replacement scales source rects to HD pixel coordinates while keeping destination
 *   rects at exact vanilla world dimensions.
 * - O(1) volatile array lookup on [BitmapOrTexture.id] ensures non-HD draws pay ~2ns.
 */
internal object WorldHdTextures : WorldTextureOverrideHook {
    internal data class HdSpriteSpec(
        val drawableId: Int = 0,
        val assetPath: String? = null,
        val key: String,
        val resourcePath: String,
        val expectedVanillaWidth: Int,
        val expectedVanillaHeight: Int,
        val expectedHdWidth: Int,
        val expectedHdHeight: Int,
        val teamColorable: Boolean = false,
        val isTileset: Boolean = false,
    )

    internal class HdTextureEntry(
        val spec: HdSpriteSpec,
        val vanilla: BitmapOrTexture,
        val baseEntry: HdTextureEntry? = null,
        val teamMode: TeamColorMode? = null,
        val teamSlot: Int = -1,
    ) {
        @Volatile
        var hdTexture: BitmapOrTexture? = null

        @Volatile
        var loadFailed: Boolean = false

        @Volatile
        var hdTeamVariantsPureGreen: Array<BitmapOrTexture>? = null

        @Volatile
        var hdTeamVariantsHueAdd: Array<BitmapOrTexture>? = null

        @Volatile
        var hdTeamVariantsHueShift: Array<BitmapOrTexture>? = null

        var scaleX: Float = 1f
        var scaleY: Float = 1f
        val fullHdSrc: Rect = Rect()
    }

    private const val MAX_DIRECT_ID = 65536

    internal val specs: List<HdSpriteSpec> = listOf(
        HdSpriteSpec(
            drawableId = R.drawable.blood_mark,
            key = "blood_mark",
            resourcePath = "rwpp/hd_sprites/blood_mark.png",
            expectedVanillaWidth = 200,
            expectedVanillaHeight = 40,
            expectedHdWidth = 800,
            expectedHdHeight = 160,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.builder_charge,
            key = "builder_charge",
            resourcePath = "rwpp/hd_sprites/builder_charge.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 12,
            expectedHdWidth = 120,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.builder_decharge,
            key = "builder_decharge",
            resourcePath = "rwpp/hd_sprites/builder_decharge.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 12,
            expectedHdWidth = 120,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.crystal,
            key = "crystal",
            resourcePath = "rwpp/hd_sprites/crystal.png",
            expectedVanillaWidth = 37,
            expectedVanillaHeight = 56,
            expectedHdWidth = 148,
            expectedHdHeight = 224,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.dust,
            key = "dust",
            resourcePath = "rwpp/hd_sprites/dust.png",
            expectedVanillaWidth = 80,
            expectedVanillaHeight = 25,
            expectedHdWidth = 320,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.effects,
            key = "effects",
            resourcePath = "rwpp/hd_sprites/effects.png",
            expectedVanillaWidth = 408,
            expectedVanillaHeight = 54,
            expectedHdWidth = 1632,
            expectedHdHeight = 216,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.effects2,
            key = "effects2",
            resourcePath = "rwpp/hd_sprites/effects2.png",
            expectedVanillaWidth = 528,
            expectedVanillaHeight = 32,
            expectedHdWidth = 2112,
            expectedHdHeight = 128,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.effects3,
            key = "effects3",
            resourcePath = "rwpp/hd_sprites/effects3.png",
            expectedVanillaWidth = 155,
            expectedVanillaHeight = 35,
            expectedHdWidth = 620,
            expectedHdHeight = 140,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.experimental_hovertank_shield,
            key = "experimental_hovertank_shield",
            resourcePath = "rwpp/hd_sprites/experimental_hovertank_shield.png",
            expectedVanillaWidth = 70,
            expectedVanillaHeight = 92,
            expectedHdWidth = 280,
            expectedHdHeight = 368,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.experimental_tank,
            key = "experimental_tank",
            resourcePath = "rwpp/hd_sprites/experimental_tank.png",
            expectedVanillaWidth = 124,
            expectedVanillaHeight = 86,
            expectedHdWidth = 496,
            expectedHdHeight = 344,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.experimental_tank_dead,
            key = "experimental_tank_dead",
            resourcePath = "rwpp/hd_sprites/experimental_tank_dead.png",
            expectedVanillaWidth = 62,
            expectedVanillaHeight = 86,
            expectedHdWidth = 248,
            expectedHdHeight = 344,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.experimental_tank_turret,
            key = "experimental_tank_turret",
            resourcePath = "rwpp/hd_sprites/experimental_tank_turret.png",
            expectedVanillaWidth = 13,
            expectedVanillaHeight = 42,
            expectedHdWidth = 52,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.explode_big,
            key = "explode_big",
            resourcePath = "rwpp/hd_sprites/explode_big.png",
            expectedVanillaWidth = 562,
            expectedVanillaHeight = 49,
            expectedHdWidth = 2248,
            expectedHdHeight = 196,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.explode_big2,
            key = "explode_big2",
            resourcePath = "rwpp/hd_sprites/explode_big2.png",
            expectedVanillaWidth = 562,
            expectedVanillaHeight = 49,
            expectedHdWidth = 2248,
            expectedHdHeight = 196,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.explode_bits,
            key = "explode_bits",
            resourcePath = "rwpp/hd_sprites/explode_bits.png",
            expectedVanillaWidth = 200,
            expectedVanillaHeight = 20,
            expectedHdWidth = 1000,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.explode_bits_bug,
            key = "explode_bits_bug",
            resourcePath = "rwpp/hd_sprites/explode_bits_bug.png",
            expectedVanillaWidth = 140,
            expectedVanillaHeight = 20,
            expectedHdWidth = 700,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.fire,
            key = "fire",
            resourcePath = "rwpp/hd_sprites/fire.png",
            expectedVanillaWidth = 80,
            expectedVanillaHeight = 20,
            expectedHdWidth = 400,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.flame,
            key = "flame",
            resourcePath = "rwpp/hd_sprites/flame.png",
            expectedVanillaWidth = 100,
            expectedVanillaHeight = 25,
            expectedHdWidth = 400,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.flame_large,
            key = "flame_large",
            resourcePath = "rwpp/hd_sprites/flame_large.png",
            expectedVanillaWidth = 80,
            expectedVanillaHeight = 25,
            expectedHdWidth = 320,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.heavy_tank,
            key = "heavy_tank",
            resourcePath = "rwpp/hd_sprites/heavy_tank.png",
            expectedVanillaWidth = 66,
            expectedVanillaHeight = 36,
            expectedHdWidth = 264,
            expectedHdHeight = 144,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.heavy_tank_dead,
            key = "heavy_tank_dead",
            resourcePath = "rwpp/hd_sprites/heavy_tank_dead.png",
            expectedVanillaWidth = 22,
            expectedVanillaHeight = 36,
            expectedHdWidth = 88,
            expectedHdHeight = 144,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.heavy_tank_turret,
            key = "heavy_tank_turret",
            resourcePath = "rwpp/hd_sprites/heavy_tank_turret.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 42,
            expectedHdWidth = 64,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.helicopter,
            key = "helicopter",
            resourcePath = "rwpp/hd_sprites/helicopter.png",
            expectedVanillaWidth = 26,
            expectedVanillaHeight = 46,
            expectedHdWidth = 104,
            expectedHdHeight = 184,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.helicopter_blades,
            key = "helicopter_blades",
            resourcePath = "rwpp/hd_sprites/helicopter_blades.png",
            expectedVanillaWidth = 46,
            expectedVanillaHeight = 20,
            expectedHdWidth = 230,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.helicopter_dead,
            key = "helicopter_dead",
            resourcePath = "rwpp/hd_sprites/helicopter_dead.png",
            expectedVanillaWidth = 26,
            expectedVanillaHeight = 46,
            expectedHdWidth = 104,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.hover_tank,
            key = "hover_tank",
            resourcePath = "rwpp/hd_sprites/hover_tank.png",
            expectedVanillaWidth = 17,
            expectedVanillaHeight = 24,
            expectedHdWidth = 85,
            expectedHdHeight = 120,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.hover_tank_dead,
            key = "hover_tank_dead",
            resourcePath = "rwpp/hd_sprites/hover_tank_dead.png",
            expectedVanillaWidth = 17,
            expectedVanillaHeight = 24,
            expectedHdWidth = 85,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.laser_tank_charge,
            key = "laser_tank_charge",
            resourcePath = "rwpp/hd_sprites/laser_tank_charge.png",
            expectedVanillaWidth = 15,
            expectedVanillaHeight = 15,
            expectedHdWidth = 120,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.lava_bubble,
            key = "lava_bubble",
            resourcePath = "rwpp/hd_sprites/lava_bubble.png",
            expectedVanillaWidth = 353,
            expectedVanillaHeight = 32,
            expectedHdWidth = 1412,
            expectedHdHeight = 128,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.light_50,
            key = "light_50",
            resourcePath = "rwpp/hd_sprites/light_50.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 50,
            expectedHdWidth = 200,
            expectedHdHeight = 200,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.lighting_charge,
            key = "lighting_charge",
            resourcePath = "rwpp/hd_sprites/lighting_charge.png",
            expectedVanillaWidth = 15,
            expectedVanillaHeight = 15,
            expectedHdWidth = 120,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.palm_leaves,
            key = "palm_leaves",
            resourcePath = "rwpp/hd_sprites/palm_leaves.png",
            expectedVanillaWidth = 34,
            expectedVanillaHeight = 12,
            expectedHdWidth = 340,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.palm_tree,
            key = "palm_tree",
            resourcePath = "rwpp/hd_sprites/palm_tree.png",
            expectedVanillaWidth = 141,
            expectedVanillaHeight = 43,
            expectedHdWidth = 564,
            expectedHdHeight = 172,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.plasma_shot,
            key = "plasma_shot",
            resourcePath = "rwpp/hd_sprites/plasma_shot.png",
            expectedVanillaWidth = 100,
            expectedVanillaHeight = 25,
            expectedHdWidth = 400,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.projectiles,
            key = "projectiles",
            resourcePath = "rwpp/hd_sprites/projectiles.png",
            expectedVanillaWidth = 240,
            expectedVanillaHeight = 20,
            expectedHdWidth = 1200,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.projectiles2,
            key = "projectiles2",
            resourcePath = "rwpp/hd_sprites/projectiles2.png",
            expectedVanillaWidth = 240,
            expectedVanillaHeight = 20,
            expectedHdWidth = 1200,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.projectiles_large,
            key = "projectiles_large",
            resourcePath = "rwpp/hd_sprites/projectiles_large.png",
            expectedVanillaWidth = 240,
            expectedVanillaHeight = 60,
            expectedHdWidth = 960,
            expectedHdHeight = 240,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.scorch_mark,
            key = "scorch_mark",
            resourcePath = "rwpp/hd_sprites/scorch_mark.png",
            expectedVanillaWidth = 200,
            expectedVanillaHeight = 40,
            expectedHdWidth = 800,
            expectedHdHeight = 160,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.scorch_mark_nuke,
            key = "scorch_mark_nuke",
            resourcePath = "rwpp/hd_sprites/scorch_mark_nuke.png",
            expectedVanillaWidth = 180,
            expectedVanillaHeight = 160,
            expectedHdWidth = 720,
            expectedHdHeight = 640,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.shield_mid,
            key = "shield_mid",
            resourcePath = "rwpp/hd_sprites/shield_mid.png",
            expectedVanillaWidth = 92,
            expectedVanillaHeight = 92,
            expectedHdWidth = 368,
            expectedHdHeight = 368,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.shockwave,
            key = "shockwave",
            resourcePath = "rwpp/hd_sprites/shockwave.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 50,
            expectedHdWidth = 200,
            expectedHdHeight = 200,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.shockwave2,
            key = "shockwave2",
            resourcePath = "rwpp/hd_sprites/shockwave2.png",
            expectedVanillaWidth = 56,
            expectedVanillaHeight = 56,
            expectedHdWidth = 224,
            expectedHdHeight = 224,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.shockwave_large,
            key = "shockwave_large",
            resourcePath = "rwpp/hd_sprites/shockwave_large.png",
            expectedVanillaWidth = 104,
            expectedVanillaHeight = 104,
            expectedHdWidth = 416,
            expectedHdHeight = 416,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.small_trees,
            key = "small_trees",
            resourcePath = "rwpp/hd_sprites/small_trees.png",
            expectedVanillaWidth = 141,
            expectedVanillaHeight = 43,
            expectedHdWidth = 564,
            expectedHdHeight = 172,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.smoke_black,
            key = "smoke_black",
            resourcePath = "rwpp/hd_sprites/smoke_black.png",
            expectedVanillaWidth = 100,
            expectedVanillaHeight = 40,
            expectedHdWidth = 400,
            expectedHdHeight = 160,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.smoke_black_small,
            key = "smoke_black_small",
            resourcePath = "rwpp/hd_sprites/smoke_black_small.png",
            expectedVanillaWidth = 70,
            expectedVanillaHeight = 28,
            expectedHdWidth = 280,
            expectedHdHeight = 112,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.smoke_white,
            key = "smoke_white",
            resourcePath = "rwpp/hd_sprites/smoke_white.png",
            expectedVanillaWidth = 100,
            expectedVanillaHeight = 40,
            expectedHdWidth = 400,
            expectedHdHeight = 160,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.tank2,
            key = "tank2",
            resourcePath = "rwpp/hd_sprites/tank2.png",
            expectedVanillaWidth = 48,
            expectedVanillaHeight = 30,
            expectedHdWidth = 192,
            expectedHdHeight = 120,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.tank2_dead,
            key = "tank2_dead",
            resourcePath = "rwpp/hd_sprites/tank2_dead.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 30,
            expectedHdWidth = 64,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.tank2_turret,
            key = "tank2_turret",
            resourcePath = "rwpp/hd_sprites/tank2_turret.png",
            expectedVanillaWidth = 10,
            expectedVanillaHeight = 40,
            expectedHdWidth = 40,
            expectedHdHeight = 160,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.trees,
            key = "trees",
            resourcePath = "rwpp/hd_sprites/trees.png",
            expectedVanillaWidth = 90,
            expectedVanillaHeight = 151,
            expectedHdWidth = 360,
            expectedHdHeight = 604,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.trees_snow,
            key = "trees_snow",
            resourcePath = "rwpp/hd_sprites/trees_snow.png",
            expectedVanillaWidth = 90,
            expectedVanillaHeight = 151,
            expectedHdWidth = 360,
            expectedHdHeight = 604,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.turret_base,
            key = "turret_base",
            resourcePath = "rwpp/hd_sprites/turret_base.png",
            expectedVanillaWidth = 35,
            expectedVanillaHeight = 44,
            expectedHdWidth = 140,
            expectedHdHeight = 176,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.turret_base_dead,
            key = "turret_base_dead",
            resourcePath = "rwpp/hd_sprites/turret_base_dead.png",
            expectedVanillaWidth = 35,
            expectedVanillaHeight = 42,
            expectedHdWidth = 140,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.turret_top,
            key = "turret_top",
            resourcePath = "rwpp/hd_sprites/turret_top.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 46,
            expectedHdWidth = 48,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.turret_top_l2,
            key = "turret_top_l2",
            resourcePath = "rwpp/hd_sprites/turret_top_l2.png",
            expectedVanillaWidth = 14,
            expectedVanillaHeight = 46,
            expectedHdWidth = 56,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.turret_top_l3,
            key = "turret_top_l3",
            resourcePath = "rwpp/hd_sprites/turret_top_l3.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 46,
            expectedHdWidth = 64,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/experimental_tank/experimental_tank.png",
            key = "v115_experimental_tank",
            resourcePath = "rwpp/hd_sprites/v115_experimental_tank_3f.png",
            expectedVanillaWidth = 186,
            expectedVanillaHeight = 86,
            expectedHdWidth = 744,
            expectedHdHeight = 344,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/experimental_tank/experimental_tank_barrel.png",
            key = "v115_experimental_tank_barrel",
            resourcePath = "rwpp/hd_sprites/experimental_tank_turret.png",
            expectedVanillaWidth = 13,
            expectedVanillaHeight = 42,
            expectedHdWidth = 52,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_base.png",
            key = "v115_turret_base",
            resourcePath = "rwpp/hd_sprites/v115_turret_base.png",
            expectedVanillaWidth = 35,
            expectedVanillaHeight = 32,
            expectedHdWidth = 140,
            expectedHdHeight = 128,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_base2.png",
            key = "v115_turret_base2",
            resourcePath = "rwpp/hd_sprites/v115_turret_base2.png",
            expectedVanillaWidth = 43,
            expectedVanillaHeight = 36,
            expectedHdWidth = 172,
            expectedHdHeight = 144,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_base2B.png",
            key = "v115_turret_base2B",
            resourcePath = "rwpp/hd_sprites/v115_turret_base2B.png",
            expectedVanillaWidth = 46,
            expectedVanillaHeight = 38,
            expectedHdWidth = 184,
            expectedHdHeight = 152,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/tank.png",
            key = "v115_tank",
            resourcePath = "rwpp/hd_sprites/tank2.png",
            expectedVanillaWidth = 48,
            expectedVanillaHeight = 30,
            expectedHdWidth = 192,
            expectedHdHeight = 120,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/test_tank/tank.png",
            key = "v115_test_tank",
            resourcePath = "rwpp/hd_sprites/tank2.png",
            expectedVanillaWidth = 48,
            expectedVanillaHeight = 30,
            expectedHdWidth = 192,
            expectedHdHeight = 120,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/experimental_tank/experimental_tank_dead.png",
            key = "ast_experimental_tank_experimental_tank_dead",
            resourcePath = "rwpp/hd_sprites/experimental_tank_dead.png",
            expectedVanillaWidth = 62,
            expectedVanillaHeight = 86,
            expectedHdWidth = 248,
            expectedHdHeight = 344,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/experimental_tank/experimental_tank_turret.png",
            key = "ast_experimental_tank_experimental_tank_turret",
            resourcePath = "rwpp/hd_sprites/v115_experimental_tank_turret_drum.png",
            expectedVanillaWidth = 13,
            expectedVanillaHeight = 42,
            expectedHdWidth = 52,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/experimental_tank/experimental_tank_barrel.png",
            key = "ast_experimental_tank_experimental_tank_barrel",
            resourcePath = "rwpp/hd_sprites/v115_experimental_tank_barrel.png",
            expectedVanillaWidth = 13,
            expectedVanillaHeight = 42,
            expectedHdWidth = 52,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/helicopter/helicopter.png",
            key = "ast_helicopter_helicopter",
            resourcePath = "rwpp/hd_sprites/helicopter.png",
            expectedVanillaWidth = 26,
            expectedVanillaHeight = 46,
            expectedHdWidth = 104,
            expectedHdHeight = 184,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/helicopter/helicopter_blades.png",
            key = "ast_helicopter_helicopter_blades",
            resourcePath = "rwpp/hd_sprites/helicopter_blades.png",
            expectedVanillaWidth = 46,
            expectedVanillaHeight = 20,
            expectedHdWidth = 230,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/helicopter/helicopter_dead.png",
            key = "ast_helicopter_helicopter_dead",
            resourcePath = "rwpp/hd_sprites/helicopter_dead.png",
            expectedVanillaWidth = 26,
            expectedVanillaHeight = 46,
            expectedHdWidth = 104,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/laser_tank/laser_tank_charge.png",
            key = "ast_laser_tank_laser_tank_charge",
            resourcePath = "rwpp/hd_sprites/laser_tank_charge.png",
            expectedVanillaWidth = 15,
            expectedVanillaHeight = 15,
            expectedHdWidth = 120,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/resource_deposits/crystal.png",
            key = "ast_resource_deposits_crystal",
            resourcePath = "rwpp/hd_sprites/crystal.png",
            expectedVanillaWidth = 37,
            expectedVanillaHeight = 56,
            expectedHdWidth = 148,
            expectedHdHeight = 224,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/shared/experimental_tank_turret.png",
            key = "ast_shared_experimental_tank_turret",
            resourcePath = "rwpp/hd_sprites/experimental_tank_turret.png",
            expectedVanillaWidth = 13,
            expectedVanillaHeight = 42,
            expectedHdWidth = 52,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/shared/light_50.png",
            key = "ast_shared_light_50",
            resourcePath = "rwpp/hd_sprites/light_50.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 50,
            expectedHdWidth = 200,
            expectedHdHeight = 200,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/shared/lighting_charge.png",
            key = "ast_shared_lighting_charge",
            resourcePath = "rwpp/hd_sprites/lighting_charge.png",
            expectedVanillaWidth = 15,
            expectedVanillaHeight = 15,
            expectedHdWidth = 120,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/tank_dead.png",
            key = "ast_tanks_tank_dead",
            resourcePath = "rwpp/hd_sprites/tank2_dead.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 30,
            expectedHdWidth = 64,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/tank_turret.png",
            key = "ast_tanks_tank_turret",
            resourcePath = "rwpp/hd_sprites/tank2_turret.png",
            expectedVanillaWidth = 10,
            expectedVanillaHeight = 40,
            expectedHdWidth = 40,
            expectedHdHeight = 160,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/test_tank/tank_dead.png",
            key = "ast_test_tank_tank_dead",
            resourcePath = "rwpp/hd_sprites/tank2_dead.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 30,
            expectedHdWidth = 64,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/test_tank/tank_turret.png",
            key = "ast_test_tank_tank_turret",
            resourcePath = "rwpp/hd_sprites/tank2_turret.png",
            expectedVanillaWidth = 10,
            expectedVanillaHeight = 40,
            expectedHdWidth = 40,
            expectedHdHeight = 160,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_base_dead.png",
            key = "ast_turrets_turret_base_dead",
            resourcePath = "rwpp/hd_sprites/turret_base_dead.png",
            expectedVanillaWidth = 35,
            expectedVanillaHeight = 42,
            expectedHdWidth = 140,
            expectedHdHeight = 168,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top.png",
            key = "ast_turrets_turret_top",
            resourcePath = "rwpp/hd_sprites/turret_top.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 46,
            expectedHdWidth = 48,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top_l2.png",
            key = "ast_turrets_turret_top_l2",
            resourcePath = "rwpp/hd_sprites/turret_top_l2.png",
            expectedVanillaWidth = 14,
            expectedVanillaHeight = 46,
            expectedHdWidth = 56,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top_l3.png",
            key = "ast_turrets_turret_top_l3",
            resourcePath = "rwpp/hd_sprites/turret_top_l3.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 46,
            expectedHdWidth = 64,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.mammoth_tank,
            key = "mammoth_tank",
            resourcePath = "rwpp/hd_sprites/mammoth_tank.png",
            expectedVanillaWidth = 60,
            expectedVanillaHeight = 41,
            expectedHdWidth = 240,
            expectedHdHeight = 164,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.mammoth_tank_dead,
            key = "mammoth_tank_dead",
            resourcePath = "rwpp/hd_sprites/mammoth_tank_dead.png",
            expectedVanillaWidth = 30,
            expectedVanillaHeight = 41,
            expectedHdWidth = 120,
            expectedHdHeight = 164,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.mammoth_tank_turret,
            key = "mammoth_tank_turret",
            resourcePath = "rwpp/hd_sprites/mammoth_tank_turret.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 44,
            expectedHdWidth = 48,
            expectedHdHeight = 176,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.laser_tank_base,
            key = "laser_tank_base",
            resourcePath = "rwpp/hd_sprites/laser_tank_base.png",
            expectedVanillaWidth = 24,
            expectedVanillaHeight = 32,
            expectedHdWidth = 96,
            expectedHdHeight = 128,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.laser_tank_dead,
            key = "laser_tank_dead",
            resourcePath = "rwpp/hd_sprites/laser_tank_dead.png",
            expectedVanillaWidth = 24,
            expectedVanillaHeight = 32,
            expectedHdWidth = 96,
            expectedHdHeight = 128,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.laser_tank_turrent,
            key = "laser_tank_turrent",
            resourcePath = "rwpp/hd_sprites/laser_tank_turrent.png",
            expectedVanillaWidth = 10,
            expectedVanillaHeight = 38,
            expectedHdWidth = 40,
            expectedHdHeight = 152,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.artillery1,
            key = "artillery1",
            resourcePath = "rwpp/hd_sprites/artillery1.png",
            expectedVanillaWidth = 19,
            expectedVanillaHeight = 44,
            expectedHdWidth = 76,
            expectedHdHeight = 176,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.artillery1_dead,
            key = "artillery1_dead",
            resourcePath = "rwpp/hd_sprites/artillery1_dead.png",
            expectedVanillaWidth = 20,
            expectedVanillaHeight = 44,
            expectedHdWidth = 80,
            expectedHdHeight = 176,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.artillery2,
            key = "artillery2",
            resourcePath = "rwpp/hd_sprites/artillery2.png",
            expectedVanillaWidth = 28,
            expectedVanillaHeight = 50,
            expectedHdWidth = 112,
            expectedHdHeight = 200,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.mega_tank,
            key = "mega_tank",
            resourcePath = "rwpp/hd_sprites/mega_tank.png",
            expectedVanillaWidth = 20,
            expectedVanillaHeight = 29,
            expectedHdWidth = 80,
            expectedHdHeight = 116,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.mega_tank_dead,
            key = "mega_tank_dead",
            resourcePath = "rwpp/hd_sprites/mega_tank_dead.png",
            expectedVanillaWidth = 20,
            expectedVanillaHeight = 29,
            expectedHdWidth = 80,
            expectedHdHeight = 116,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.mega_tank_turret,
            key = "mega_tank_turret",
            resourcePath = "rwpp/hd_sprites/mega_tank_turret.png",
            expectedVanillaWidth = 14,
            expectedVanillaHeight = 25,
            expectedHdWidth = 56,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.builder,
            key = "builder",
            resourcePath = "rwpp/hd_sprites/builder.png",
            expectedVanillaWidth = 20,
            expectedVanillaHeight = 20,
            expectedHdWidth = 100,
            expectedHdHeight = 100,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.builder_dead,
            key = "builder_dead",
            resourcePath = "rwpp/hd_sprites/builder_dead.png",
            expectedVanillaWidth = 20,
            expectedVanillaHeight = 20,
            expectedHdWidth = 100,
            expectedHdHeight = 100,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.heavy_hover_tank,
            key = "heavy_hover_tank",
            resourcePath = "rwpp/hd_sprites/heavy_hover_tank.png",
            expectedVanillaWidth = 24,
            expectedVanillaHeight = 36,
            expectedHdWidth = 96,
            expectedHdHeight = 144,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.heavy_hover_tank_dead,
            key = "heavy_hover_tank_dead",
            resourcePath = "rwpp/hd_sprites/heavy_hover_tank_dead.png",
            expectedVanillaWidth = 24,
            expectedVanillaHeight = 36,
            expectedHdWidth = 96,
            expectedHdHeight = 144,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.experimental_hovertank,
            key = "experimental_hovertank",
            resourcePath = "rwpp/hd_sprites/experimental_hovertank.png",
            expectedVanillaWidth = 53,
            expectedVanillaHeight = 77,
            expectedHdWidth = 212,
            expectedHdHeight = 308,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.experimental_hovertank_dead,
            key = "experimental_hovertank_dead",
            resourcePath = "rwpp/hd_sprites/experimental_hovertank_dead.png",
            expectedVanillaWidth = 53,
            expectedVanillaHeight = 77,
            expectedHdWidth = 212,
            expectedHdHeight = 308,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.experimental_hovertank_turret,
            key = "experimental_hovertank_turret",
            resourcePath = "rwpp/hd_sprites/experimental_hovertank_turret.png",
            expectedVanillaWidth = 21,
            expectedVanillaHeight = 57,
            expectedHdWidth = 84,
            expectedHdHeight = 228,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.hovercraft,
            key = "hovercraft",
            resourcePath = "rwpp/hd_sprites/hovercraft.png",
            expectedVanillaWidth = 20,
            expectedVanillaHeight = 32,
            expectedHdWidth = 80,
            expectedHdHeight = 128,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.hovercraft_dead,
            key = "hovercraft_dead",
            resourcePath = "rwpp/hd_sprites/hovercraft_dead.png",
            expectedVanillaWidth = 20,
            expectedVanillaHeight = 32,
            expectedHdWidth = 80,
            expectedHdHeight = 128,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/mammoth_tank/mammoth_tank.png",
            key = "v115_mammoth_tank",
            resourcePath = "rwpp/hd_sprites/v115_mammoth_tank_3f.png",
            expectedVanillaWidth = 90,
            expectedVanillaHeight = 41,
            expectedHdWidth = 360,
            expectedHdHeight = 164,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/mammoth_tank/mammoth_tank_dead.png",
            key = "v115_mammoth_tank_dead",
            resourcePath = "rwpp/hd_sprites/v115_mammoth_tank_dead.png",
            expectedVanillaWidth = 32,
            expectedVanillaHeight = 43,
            expectedHdWidth = 128,
            expectedHdHeight = 172,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/mammoth_tank/mammoth_tank_turret.png",
            key = "ast_mammoth_tank_mammoth_tank_turret",
            resourcePath = "rwpp/hd_sprites/mammoth_tank_turret.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 44,
            expectedHdWidth = 48,
            expectedHdHeight = 176,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/shared/mammoth_tank_turret.png",
            key = "ast_shared_mammoth_tank_turret",
            resourcePath = "rwpp/hd_sprites/mammoth_tank_turret.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 44,
            expectedHdWidth = 48,
            expectedHdHeight = 176,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/mammoth_tank/mammoth_tank_coil.png",
            key = "v115_mammoth_tank_coil",
            resourcePath = "rwpp/hd_sprites/v115_mammoth_tank_coil.png",
            expectedVanillaWidth = 12,
            expectedVanillaHeight = 44,
            expectedHdWidth = 48,
            expectedHdHeight = 176,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/laser_tank/laser_tank.png",
            key = "v115_laser_tank",
            resourcePath = "rwpp/hd_sprites/v115_laser_tank_3f.png",
            expectedVanillaWidth = 72,
            expectedVanillaHeight = 29,
            expectedHdWidth = 288,
            expectedHdHeight = 116,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/laser_tank/laser_tank_dead.png",
            key = "v115_laser_tank_dead",
            resourcePath = "rwpp/hd_sprites/v115_laser_tank_dead.png",
            expectedVanillaWidth = 24,
            expectedVanillaHeight = 29,
            expectedHdWidth = 96,
            expectedHdHeight = 116,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/laser_tank/laser_tank_turret.png",
            key = "v115_laser_tank_turret",
            resourcePath = "rwpp/hd_sprites/v115_laser_tank_turret.png",
            expectedVanillaWidth = 10,
            expectedVanillaHeight = 36,
            expectedHdWidth = 40,
            expectedHdHeight = 144,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/laser_tank/laser_tank_barrel.png",
            key = "v115_laser_tank_barrel",
            resourcePath = "rwpp/hd_sprites/v115_laser_tank_barrel.png",
            expectedVanillaWidth = 10,
            expectedVanillaHeight = 36,
            expectedHdWidth = 40,
            expectedHdHeight = 144,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/artillery.png",
            key = "v115_artillery",
            resourcePath = "rwpp/hd_sprites/v115_artillery_3f.png",
            expectedVanillaWidth = 72,
            expectedVanillaHeight = 47,
            expectedHdWidth = 288,
            expectedHdHeight = 188,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/artillery_dead.png",
            key = "v115_artillery_dead",
            resourcePath = "rwpp/hd_sprites/v115_artillery_dead.png",
            expectedVanillaWidth = 24,
            expectedVanillaHeight = 47,
            expectedHdWidth = 96,
            expectedHdHeight = 188,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/heavy_artillery.png",
            key = "v115_heavy_artillery",
            resourcePath = "rwpp/hd_sprites/v115_heavy_artillery_2f.png",
            expectedVanillaWidth = 58,
            expectedVanillaHeight = 38,
            expectedHdWidth = 232,
            expectedHdHeight = 152,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/heavy_artillery_dead.png",
            key = "v115_heavy_artillery_dead",
            resourcePath = "rwpp/hd_sprites/v115_heavy_artillery_dead.png",
            expectedVanillaWidth = 29,
            expectedVanillaHeight = 38,
            expectedHdWidth = 116,
            expectedHdHeight = 152,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/tanks/heavy_artillery_turret.png",
            key = "v115_heavy_artillery_turret",
            resourcePath = "rwpp/hd_sprites/v115_heavy_artillery_turret.png",
            expectedVanillaWidth = 13,
            expectedVanillaHeight = 65,
            expectedHdWidth = 52,
            expectedHdHeight = 260,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/combat_engineer/base.png",
            key = "v115_combat_engineer",
            resourcePath = "rwpp/hd_sprites/v115_combat_engineer.png",
            expectedVanillaWidth = 45,
            expectedVanillaHeight = 49,
            expectedHdWidth = 180,
            expectedHdHeight = 196,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/combat_engineer/base_dead.png",
            key = "v115_combat_engineer_dead",
            resourcePath = "rwpp/hd_sprites/v115_combat_engineer_dead.png",
            expectedVanillaWidth = 45,
            expectedVanillaHeight = 49,
            expectedHdWidth = 180,
            expectedHdHeight = 196,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.anti_air_top,
            key = "anti_air_top",
            resourcePath = "rwpp/hd_sprites/anti_air_top.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 26,
            expectedHdWidth = 64,
            expectedHdHeight = 104,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.anti_air_top_l2,
            key = "anti_air_top_l2",
            resourcePath = "rwpp/hd_sprites/anti_air_top_l2.png",
            expectedVanillaWidth = 25,
            expectedVanillaHeight = 24,
            expectedHdWidth = 125,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.anti_air_top_flakgun,
            key = "anti_air_top_flakgun",
            resourcePath = "rwpp/hd_sprites/anti_air_top_flakgun.png",
            expectedVanillaWidth = 17,
            expectedVanillaHeight = 54,
            expectedHdWidth = 68,
            expectedHdHeight = 216,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.turret_top_artillery,
            key = "turret_top_artillery",
            resourcePath = "rwpp/hd_sprites/turret_top_artillery.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 54,
            expectedHdWidth = 64,
            expectedHdHeight = 216,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.turret_top_flame,
            key = "turret_top_flame",
            resourcePath = "rwpp/hd_sprites/turret_top_flame.png",
            expectedVanillaWidth = 14,
            expectedVanillaHeight = 46,
            expectedHdWidth = 56,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.laser_defence,
            key = "laser_defence",
            resourcePath = "rwpp/hd_sprites/laser_defence.png",
            expectedVanillaWidth = 72,
            expectedVanillaHeight = 57,
            expectedHdWidth = 288,
            expectedHdHeight = 228,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.laser_defence_t2,
            key = "laser_defence_t2",
            resourcePath = "rwpp/hd_sprites/laser_defence_t2.png",
            expectedVanillaWidth = 72,
            expectedVanillaHeight = 57,
            expectedHdWidth = 288,
            expectedHdHeight = 228,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.laser_defence_dead,
            key = "laser_defence_dead",
            resourcePath = "rwpp/hd_sprites/laser_defence_dead.png",
            expectedVanillaWidth = 36,
            expectedVanillaHeight = 57,
            expectedHdWidth = 144,
            expectedHdHeight = 228,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.repair_bay,
            key = "repair_bay",
            resourcePath = "rwpp/hd_sprites/repair_bay.png",
            expectedVanillaWidth = 62,
            expectedVanillaHeight = 76,
            expectedHdWidth = 248,
            expectedHdHeight = 304,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.repair_bay_dead,
            key = "repair_bay_dead",
            resourcePath = "rwpp/hd_sprites/repair_bay_dead.png",
            expectedVanillaWidth = 60,
            expectedVanillaHeight = 76,
            expectedHdWidth = 240,
            expectedHdHeight = 304,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.wall_b,
            key = "wall_b",
            resourcePath = "rwpp/hd_sprites/wall_b.png",
            expectedVanillaWidth = 37,
            expectedVanillaHeight = 46,
            expectedHdWidth = 148,
            expectedHdHeight = 184,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.wall_h,
            key = "wall_h",
            resourcePath = "rwpp/hd_sprites/wall_h.png",
            expectedVanillaWidth = 112,
            expectedVanillaHeight = 42,
            expectedHdWidth = 448,
            expectedHdHeight = 168,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.wall_v,
            key = "wall_v",
            resourcePath = "rwpp/hd_sprites/wall_v.png",
            expectedVanillaWidth = 37,
            expectedVanillaHeight = 105,
            expectedHdWidth = 148,
            expectedHdHeight = 420,
            teamColorable = true,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/anti_air_top.png",
            key = "ast_turrets_anti_air_top",
            resourcePath = "rwpp/hd_sprites/anti_air_top.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 26,
            expectedHdWidth = 64,
            expectedHdHeight = 104,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/anti_air_top_l2.png",
            key = "ast_turrets_anti_air_top_l2",
            resourcePath = "rwpp/hd_sprites/anti_air_top_l2.png",
            expectedVanillaWidth = 25,
            expectedVanillaHeight = 24,
            expectedHdWidth = 125,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/anti_air_top_l3.png",
            key = "v115_anti_air_top_l3",
            resourcePath = "rwpp/hd_sprites/v115_anti_air_top_l3.png",
            expectedVanillaWidth = 25,
            expectedVanillaHeight = 24,
            expectedHdWidth = 125,
            expectedHdHeight = 120,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/anti_air_top_flakgun.png",
            key = "v115_anti_air_top_flakgun",
            resourcePath = "rwpp/hd_sprites/v115_anti_air_top_flakgun.png",
            expectedVanillaWidth = 29,
            expectedVanillaHeight = 32,
            expectedHdWidth = 116,
            expectedHdHeight = 128,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top_artillery.png",
            key = "ast_turrets_turret_top_artillery",
            resourcePath = "rwpp/hd_sprites/turret_top_artillery.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 54,
            expectedHdWidth = 64,
            expectedHdHeight = 216,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/experimental_carrier/turret_top_artillery.png",
            key = "ast_experimental_carrier_turret_top_artillery",
            resourcePath = "rwpp/hd_sprites/turret_top_artillery.png",
            expectedVanillaWidth = 16,
            expectedVanillaHeight = 54,
            expectedHdWidth = 64,
            expectedHdHeight = 216,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top_artillery_l2.png",
            key = "v115_turret_top_artillery_l2",
            resourcePath = "rwpp/hd_sprites/v115_turret_top_artillery_l2.png",
            expectedVanillaWidth = 19,
            expectedVanillaHeight = 39,
            expectedHdWidth = 76,
            expectedHdHeight = 156,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top_flame.png",
            key = "ast_turrets_turret_top_flame",
            resourcePath = "rwpp/hd_sprites/turret_top_flame.png",
            expectedVanillaWidth = 14,
            expectedVanillaHeight = 46,
            expectedHdWidth = 56,
            expectedHdHeight = 184,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top_lightning.png",
            key = "v115_turret_top_lightning",
            resourcePath = "rwpp/hd_sprites/v115_turret_top_lightning.png",
            expectedVanillaWidth = 22,
            expectedVanillaHeight = 31,
            expectedHdWidth = 88,
            expectedHdHeight = 124,
        ),
        HdSpriteSpec(
            assetPath = "assets/units/turrets/turret_top_lightning_l2.png",
            key = "v115_turret_top_lightning_l2",
            resourcePath = "rwpp/hd_sprites/v115_turret_top_lightning_l2.png",
            expectedVanillaWidth = 26,
            expectedVanillaHeight = 28,
            expectedHdWidth = 104,
            expectedHdHeight = 112,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.base,
            key = "base",
            resourcePath = "rwpp/hd_sprites/base.png",
            expectedVanillaWidth = 212,
            expectedVanillaHeight = 68,
            expectedHdWidth = 848,
            expectedHdHeight = 272,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.base_back,
            key = "base_back",
            resourcePath = "rwpp/hd_sprites/base_back.png",
            expectedVanillaWidth = 53,
            expectedVanillaHeight = 68,
            expectedHdWidth = 212,
            expectedHdHeight = 272,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.base_no_front,
            key = "base_no_front",
            resourcePath = "rwpp/hd_sprites/base_no_front.png",
            expectedVanillaWidth = 212,
            expectedVanillaHeight = 68,
            expectedHdWidth = 848,
            expectedHdHeight = 272,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.base_dead,
            key = "base_dead",
            resourcePath = "rwpp/hd_sprites/base_dead.png",
            expectedVanillaWidth = 53,
            expectedVanillaHeight = 74,
            expectedHdWidth = 212,
            expectedHdHeight = 296,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.land_factory,
            key = "land_factory",
            resourcePath = "rwpp/hd_sprites/land_factory.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 64,
            expectedHdWidth = 200,
            expectedHdHeight = 256,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.land_factory_back,
            key = "land_factory_back",
            resourcePath = "rwpp/hd_sprites/land_factory_back.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 74,
            expectedHdWidth = 200,
            expectedHdHeight = 296,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.land_factory_front,
            key = "land_factory_front",
            resourcePath = "rwpp/hd_sprites/land_factory_front.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 74,
            expectedHdWidth = 200,
            expectedHdHeight = 296,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.land_factory_front_t2,
            key = "land_factory_front_t2",
            resourcePath = "rwpp/hd_sprites/land_factory_front_t2.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 74,
            expectedHdWidth = 200,
            expectedHdHeight = 296,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.land_factory_dead,
            key = "land_factory_dead",
            resourcePath = "rwpp/hd_sprites/land_factory_dead.png",
            expectedVanillaWidth = 50,
            expectedVanillaHeight = 69,
            expectedHdWidth = 200,
            expectedHdHeight = 276,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.air_factory,
            key = "air_factory",
            resourcePath = "rwpp/hd_sprites/air_factory.png",
            expectedVanillaWidth = 200,
            expectedVanillaHeight = 63,
            expectedHdWidth = 800,
            expectedHdHeight = 252,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.air_factory_t2,
            key = "air_factory_t2",
            resourcePath = "rwpp/hd_sprites/air_factory_t2.png",
            expectedVanillaWidth = 200,
            expectedVanillaHeight = 63,
            expectedHdWidth = 800,
            expectedHdHeight = 252,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.air_factory_dead,
            key = "air_factory_dead",
            resourcePath = "rwpp/hd_sprites/air_factory_dead.png",
            expectedVanillaWidth = 40,
            expectedVanillaHeight = 61,
            expectedHdWidth = 160,
            expectedHdHeight = 244,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.air_factory_t2_dead,
            key = "air_factory_t2_dead",
            resourcePath = "rwpp/hd_sprites/air_factory_t2_dead.png",
            expectedVanillaWidth = 40,
            expectedVanillaHeight = 61,
            expectedHdWidth = 160,
            expectedHdHeight = 244,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.sea_factory,
            key = "sea_factory",
            resourcePath = "rwpp/hd_sprites/sea_factory.png",
            expectedVanillaWidth = 90,
            expectedVanillaHeight = 99,
            expectedHdWidth = 360,
            expectedHdHeight = 396,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.sea_factory_t2,
            key = "sea_factory_t2",
            resourcePath = "rwpp/hd_sprites/sea_factory_t2.png",
            expectedVanillaWidth = 90,
            expectedVanillaHeight = 99,
            expectedHdWidth = 360,
            expectedHdHeight = 396,
            teamColorable = true,
        ),
        HdSpriteSpec(
            drawableId = R.drawable.sea_factory_dead,
            key = "sea_factory_dead",
            resourcePath = "rwpp/hd_sprites/sea_factory_dead.png",
            expectedVanillaWidth = 90,
            expectedVanillaHeight = 99,
            expectedHdWidth = 360,
            expectedHdHeight = 396,
        ),
    ) + WorldHdUnitWave3b4Specs.specs + WorldHdTilesetSpecs.specs

    private val hasBundledTilesets: Boolean = WorldHdTilesetSpecs.specs.isNotEmpty()

    private val specsByDrawableId: Map<Int, HdSpriteSpec> =
        specs.filter { it.drawableId != 0 }.associateBy { it.drawableId }

    private val specsByAssetPath: Map<String, HdSpriteSpec> =
        specs.mapNotNull { spec -> spec.assetPath?.let { normalizeAssetPath(it) to spec } }.toMap()

    @Volatile
    private var metaFullOpaque: BitmapOrTexture? = null

    @Volatile
    private var metaFullAlpha: BitmapOrTexture? = null

    @Volatile
    private var metaHalfOpaque: BitmapOrTexture? = null

    @Volatile
    private var metaHalfAlpha: BitmapOrTexture? = null

    @Volatile
    private var metaFullTileSize: Int = 20

    @Volatile
    private var metaHalfTileSize: Int = 10

    private val scratchMetaRect = ThreadLocal.withInitial { Rect() }

    @Volatile
    private var entriesById: Array<HdTextureEntry?> = arrayOfNulls(512)

    @Volatile
    private var overflowEntries: Map<Int, HdTextureEntry> = emptyMap()

    @Volatile
    private var flameEntry: HdTextureEntry? = null

    @Volatile
    private var laserChargeEntry: HdTextureEntry? = null

    @Volatile
    private var lightningChargeEntry: HdTextureEntry? = null

    private val registryLock = Any()

    private val scratchSrcRect = ThreadLocal.withInitial { Rect() }
    private val scratchDstRectF = ThreadLocal.withInitial { RectF() }

    private val smoothDefaultPaint: UniquePaint by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        UniquePaint().apply {
            setColor(-1)
            setAntiAlias(true)
            setFilterBitmap(true)
            enableNativePaintFilteringViaHost(this)
            lockDown()
        }
    }

    internal var enabledOverride: Boolean? = null
    internal var terrainEnabledOverride: Boolean? = null
    internal var resourceLoaderOverride: ((GraphicsEngine?, String) -> BitmapOrTexture?)? = null
    private val pendingTerrainRefresh = java.util.concurrent.atomic.AtomicBoolean(false)

    internal fun isEnabled(): Boolean =
        enabledOverride ?: WorldGraphicsEnhancements.isHdRedrawnTexturesEnabled()

    internal fun isHdFiringActive(): Boolean {
        if (!isEnabled()) return false
        val entry = flameEntry ?: return false
        return !entry.loadFailed
    }

    internal fun isHdChargeOrbsActive(): Boolean {
        if (!isEnabled()) return false
        val laser = laserChargeEntry
        val lightning = lightningChargeEntry
        return (laser != null && !laser.loadFailed) || (lightning != null && !lightning.loadFailed)
    }

    internal fun isHdTilesetsActive(): Boolean =
        isEnabled() &&
            (terrainEnabledOverride ?: WorldGraphicsEnhancements.isHdTerrainTilesetsEnabled()) &&
            hasBundledTilesets

    internal fun requestMapTerrainRefresh() {
        pendingTerrainRefresh.set(true)
    }

    /**
     * Drained on the GL / render thread right before `Map.drawMap`, safely re-packing the active
     * map's `MetaMapTileSet` atlases and invalidating `MapLayerBuffer` so toggling between HD
     * terrain and original vanilla terrain takes effect immediately with zero restart.
     */
    internal fun consumePendingTerrainRefresh(map: NativeMap) {
        if (!pendingTerrainRefresh.compareAndSet(true, false)) return
        if (!map.mapLoaded) return
        val full = NativeMap.metaTileSetFull
        val half = NativeMap.metaTileSetHalf
        NativeMap.acquireMapLock()
        try {
            if (full != null && half != null) {
                val unique = map.uniqueTiles
                if (unique != null) {
                    val opaque = ArrayList<com.corrodinggames.rts.game.map.MapTile>()
                    val alpha = ArrayList<com.corrodinggames.rts.game.map.MapTile>()
                    for (tile in unique) {
                        if (tile == null || tile.tileSet == null) continue
                        val idx = tile.metaTileIndex
                        if (idx in 0 until 500) opaque.add(tile)
                        else if (idx >= 500) alpha.add(tile)
                    }
                    opaque.sortBy { it.metaTileIndex }
                    alpha.sortBy { it.metaTileIndex }
                    full.resetAtlas()
                    half.resetAtlas()
                    var repacked = 0
                    for (tile in opaque) {
                        val nextFull = full.packTile(tile.tileSet, tile.tileIndex)
                        if (nextFull >= 0) half.packTile(tile.tileSet, tile.tileIndex)
                        tile.metaTileIndex = nextFull
                        repacked++
                    }
                    for (tile in alpha) {
                        val nextFull = full.packTile(tile.tileSet, tile.tileIndex)
                        if (nextFull >= 0) half.packTile(tile.tileSet, tile.tileIndex)
                        tile.metaTileIndex = nextFull
                        repacked++
                    }
                    full.flushAtlas()
                    half.flushAtlas()
                    GameEngine.log(
                        "RWPP terrain tilesets switched live: hd=${isHdTilesetsActive()} (repacked=$repacked tiles)",
                    )
                }
            }
            NativeMap.mapLayerBuffer?.let { buffer ->
                buffer.recenterBuffers()
                buffer.invalidateAll()
            }
        } catch (err: Throwable) {
            runCatching {
                GameEngine.logWarning("RWPP live terrain refresh failed: ${err.message}")
            }
        } finally {
            NativeMap.releaseMapLock()
        }
    }

    internal fun onTilesetBitmapLoaded(imageName: String, texture: BitmapOrTexture?) {
        if (texture == null || imageName.isBlank() || imageName.startsWith("[EMBED]")) return
        val normalized = normalizeAssetPath("assets/tilesets/bitmaps/$imageName")
        val spec = specsByAssetPath[normalized] ?: return
        registerWithSpec(spec, texture)
    }

    internal fun upgradeMapMetaTileAtlases() {
        if (!hasBundledTilesets) return
        val fullScale = 2.0f
        val halfScale = 1.0f
        runCatching {
            val prevFull = NativeMap.metaTileSetFull
            val prevHalf = NativeMap.metaTileSetHalf
            val nextFull = MetaMapTileSet(fullScale, false).apply { createAtlas() }
            val nextHalf = MetaMapTileSet(halfScale, false).apply { createAtlas() }
            NativeMap.metaTileSetFull = nextFull
            NativeMap.metaTileSetHalf = nextHalf
            metaFullOpaque = nextFull.getAtlasForIndex(0)
            metaFullAlpha = nextFull.getAtlasForIndex(500)
            metaHalfOpaque = nextHalf.getAtlasForIndex(0)
            metaHalfAlpha = nextHalf.getAtlasForIndex(500)
            metaFullTileSize = nextFull.getTileRect(0).width().coerceAtLeast(20)
            metaHalfTileSize = nextHalf.getTileRect(0).width().coerceAtLeast(10)
            prevFull?.getAtlasForIndex(0)?.disposeBitmap()
            prevFull?.getAtlasForIndex(500)?.disposeBitmap()
            prevHalf?.getAtlasForIndex(0)?.disposeBitmap()
            prevHalf?.getAtlasForIndex(500)?.disposeBitmap()
            GameEngine.log(
                "RWPP HD terrain meta-atlas ready: full=${fullScale}x (${metaFullTileSize}px/tile), " +
                    "half=${halfScale}x (${metaHalfTileSize}px/tile)",
            )
        }.onFailure { err ->
            runCatching {
                GameEngine.logWarning("RWPP HD terrain meta-atlas upgrade skipped: ${err.message}")
            }
        }
    }

    internal fun resolveHdTerrainBufferScale(vanillaScale: Float): Float {
        if (!isHdTilesetsActive()) return vanillaScale
        val engine = GameEngine.getInstance() ?: return vanillaScale
        return resolveHdTerrainBufferScaleForZoom(
            zoom = engine.zoomScale,
            vanillaScale = vanillaScale,
            isDesktop = GameEngine.isDesktopVersion(),
            hdTilesetsActive = true,
        )
    }

    /**
     * Quantizes HD terrain cache buffer scale cleanly above 1.0x (strictly `<= zoom`) so smooth
     * mouse-wheel zooming does not repeatedly trigger `MapLayerBuffer.recenterBuffers()` every 0.1x
     * step while still delivering native 1.5x/2.0x HD terrain detail when zoomed in.
     */
    internal fun resolveHdTerrainBufferScaleForZoom(
        zoom: Float,
        vanillaScale: Float,
        isDesktop: Boolean,
        hdTilesetsActive: Boolean,
    ): Float {
        if (!hdTilesetsActive || !zoom.isFinite() || zoom <= 0f || zoom < 1.0f) return vanillaScale
        return when {
            isDesktop && zoom >= 2.0f -> 2.0f
            zoom >= 1.5f -> 1.5f
            else -> 1.0f
        }
    }

    private fun resolveMetaAtlasAndRect(
        texture: BitmapOrTexture,
        source: Rect,
        destWidth: Float,
    ): Pair<BitmapOrTexture, Rect>? {
        val isFullOpaque = texture === metaFullOpaque
        val isFullAlpha = !isFullOpaque && texture === metaFullAlpha
        if (isFullOpaque || isFullAlpha) {
            val halfTile = metaHalfTileSize
            val fullTile = metaFullTileSize
            // When zoomed out (dest <= 14px), sample the 1x (20px) half-atlas for clean anti-aliasing;
            // at 1.0x..2.0x zoom (20..40px), sample the 2x (40px) full-atlas directly.
            if (destWidth <= 14.5f && fullTile > halfTile && halfTile >= 20) {
                val halfAtlas = if (isFullOpaque) metaHalfOpaque else metaHalfAlpha
                if (halfAtlas != null) {
                    val fullStride = fullTile + 2
                    val halfStride = halfTile + 2
                    val col = ((source.left - 1) / fullStride).coerceIn(0, 19)
                    val row = ((source.top - 1) / fullStride).coerceIn(0, 19)
                    val left = col * halfStride + 1
                    val top = row * halfStride + 1
                    val mapped = scratchMetaRect.get()!!.apply {
                        set(left, top, left + halfTile, top + halfTile)
                    }
                    return halfAtlas to mapped
                }
            }
            return texture to source
        }
        if (texture === metaHalfOpaque || texture === metaHalfAlpha) {
            return texture to source
        }
        return null
    }

    override fun onVanillaDrawableLoaded(resId: Int, texture: BitmapOrTexture) {
        registerVanillaDrawable(resId, texture)
    }

    override fun onAssetTextureLoaded(path: String, texture: BitmapOrTexture) {
        val spec = specsByAssetPath[normalizeAssetPath(path)] ?: return
        registerWithSpec(spec, texture)
    }

    override fun onTeamColorVariantsCreated(
        source: BitmapOrTexture,
        mode: TeamColorMode,
        variants: Array<BitmapOrTexture>,
    ) {
        val base = lookupEntry(source) ?: return
        if (base.baseEntry != null) return
        val applyTeamColor = base.spec.teamColorable
        synchronized(registryLock) {
            for (slot in variants.indices) {
                val variant = variants[slot]
                // Team slot 0 (or disabled mode) reuses the source texture itself; never overwrite baseEntry!
                if (variant === source || variant === base.vanilla) continue
                if (variant.width != base.vanilla.width || variant.height != base.vanilla.height) continue
                putEntryLocked(
                    HdTextureEntry(
                        spec = base.spec,
                        vanilla = variant,
                        baseEntry = base,
                        teamMode = if (applyTeamColor) mode else null,
                        teamSlot = if (applyTeamColor) slot else -1,
                    )
                )
            }
        }
    }

    internal fun registerVanillaDrawable(resId: Int, vanilla: BitmapOrTexture?) {
        if (vanilla == null) return
        val spec = specsByDrawableId[resId] ?: return
        val entry = registerWithSpec(spec, vanilla) ?: return
        synchronized(registryLock) {
            when (resId) {
                R.drawable.flame -> flameEntry = entry
                R.drawable.laser_tank_charge -> laserChargeEntry = entry
                R.drawable.lighting_charge -> lightningChargeEntry = entry
            }
        }
    }

    private fun registerWithSpec(spec: HdSpriteSpec, vanilla: BitmapOrTexture): HdTextureEntry? {
        if (vanilla.width != spec.expectedVanillaWidth || vanilla.height != spec.expectedVanillaHeight) {
            return null
        }
        val entry = HdTextureEntry(spec, vanilla)
        synchronized(registryLock) {
            putEntryLocked(entry)
        }
        return entry
    }

    private fun putEntryLocked(entry: HdTextureEntry) {
        val id = entry.vanilla.id
        if (id in 0 until MAX_DIRECT_ID) {
            var table = entriesById
            if (id >= table.size) {
                var nextSize = table.size.coerceAtLeast(512)
                while (nextSize <= id) nextSize = (nextSize * 2).coerceAtMost(MAX_DIRECT_ID)
                table = table.copyOf(nextSize)
                entriesById = table
            }
            table[id] = entry
        } else {
            overflowEntries = overflowEntries + (id to entry)
        }
    }

    private fun lookupEntry(texture: BitmapOrTexture): HdTextureEntry? {
        val id = texture.id
        val table = entriesById
        val entry = if (id >= 0 && id < table.size) {
            table[id]
        } else {
            val overflow = overflowEntries
            if (overflow.isEmpty()) null else overflow[id]
        } ?: return null
        return if (entry.vanilla === texture) entry else null
    }

    internal fun lookupSpriteBasename(texture: BitmapOrTexture): String? {
        val entry = lookupEntry(texture) ?: return null
        val path = entry.spec.resourcePath
        val slash = path.lastIndexOf('/')
        val file = if (slash >= 0) path.substring(slash + 1) else path
        return if (file.endsWith(".png")) file.substring(0, file.length - 4) else file
    }

    internal fun resolveForDraw(texture: BitmapOrTexture, graphics: GraphicsEngine?): HdTextureEntry? {
        val entry = lookupEntry(texture) ?: return null
        if (!isEnabled()) return null
        if (entry.spec.isTileset && !isHdTilesetsActive()) return null
        if (entry.hdTexture != null) return entry
        if (entry.loadFailed) return null
        return loadEntryTexture(entry, graphics)
    }

    private fun loadEntryTexture(entry: HdTextureEntry, graphics: GraphicsEngine?): HdTextureEntry? {
        val base = entry.baseEntry
        if (base != null && base !== entry) {
            val loadedBase = if (base.hdTexture != null) {
                base
            } else if (base.loadFailed) {
                null
            } else {
                loadEntryTexture(base, graphics)
            } ?: run {
                entry.loadFailed = true
                return null
            }
            val hdBase = loadedBase.hdTexture ?: run {
                entry.loadFailed = true
                return null
            }
            synchronized(entry) {
                if (entry.hdTexture != null) return entry
                if (entry.loadFailed) return null
                val variant = if (entry.teamMode != null && entry.teamSlot >= 0) {
                    val variants = getOrCreateHdTeamVariants(loadedBase, hdBase, entry.teamMode, graphics)
                    variants?.getOrNull(entry.teamSlot)
                } else {
                    // Non-team-colorable CustomUnit sprites (e.g. crystal, neutral props, steel turrets)
                    // still receive per-team wrapper variants from CustomUnitMetadataLoader; share hdBase directly.
                    hdBase
                }
                if (variant == null || variant.width <= 0 || variant.height <= 0) {
                    entry.loadFailed = true
                    return null
                }
                if (entry.vanilla.hasTransparency || hdBase.hasTransparency) {
                    variant.hasTransparency = true
                }
                entry.scaleX = variant.width.toFloat() / entry.vanilla.width.toFloat()
                entry.scaleY = variant.height.toFloat() / entry.vanilla.height.toFloat()
                entry.fullHdSrc.set(0, 0, variant.width, variant.height)
                entry.hdTexture = variant
                return entry
            }
        }

        synchronized(entry) {
            if (entry.hdTexture != null) return entry
            if (entry.loadFailed) return null
            val loaded = runCatching {
                val loader = resourceLoaderOverride
                if (loader != null) {
                    loader(graphics, entry.spec.resourcePath)
                } else {
                    loadHdTextureFromResource(graphics, entry.spec.resourcePath)
                }
            }.onFailure { err ->
                runCatching {
                    GameEngine.logWarning("RWPP HD sprite load failed for ${entry.spec.key}: ${err.message}")
                }
            }.getOrNull()

            if (loaded == null || loaded.width <= 0 || loaded.height <= 0) {
                entry.loadFailed = true
                runCatching {
                    GameEngine.logWarning("RWPP HD sprite unavailable for ${entry.spec.key}, falling back to vanilla")
                }
                return null
            }
            if (entry.vanilla.hasTransparency) {
                loaded.hasTransparency = true
            }

            entry.scaleX = loaded.width.toFloat() / entry.vanilla.width.toFloat()
            entry.scaleY = loaded.height.toFloat() / entry.vanilla.height.toFloat()
            entry.fullHdSrc.set(0, 0, loaded.width, loaded.height)
            entry.hdTexture = loaded
            runCatching {
                GameEngine.log(
                    "RWPP HD sprite active: ${entry.spec.key} " +
                        "(${entry.vanilla.width}x${entry.vanilla.height} -> ${loaded.width}x${loaded.height})"
                )
            }
            return entry
        }
    }

    private fun getOrCreateHdTeamVariants(
        baseEntry: HdTextureEntry,
        hdBase: BitmapOrTexture,
        mode: TeamColorMode,
        graphics: GraphicsEngine?,
    ): Array<BitmapOrTexture>? {
        val existing = when (mode) {
            TeamColorMode.pureGreen -> baseEntry.hdTeamVariantsPureGreen
            TeamColorMode.hueAdd -> baseEntry.hdTeamVariantsHueAdd
            TeamColorMode.hueShift -> baseEntry.hdTeamVariantsHueShift
            else -> baseEntry.hdTeamVariantsPureGreen
        }
        if (existing != null) return existing
        synchronized(baseEntry) {
            val recheck = when (mode) {
                TeamColorMode.pureGreen -> baseEntry.hdTeamVariantsPureGreen
                TeamColorMode.hueAdd -> baseEntry.hdTeamVariantsHueAdd
                TeamColorMode.hueShift -> baseEntry.hdTeamVariantsHueShift
                else -> baseEntry.hdTeamVariantsPureGreen
            }
            if (recheck != null) return recheck
            val created = runCatching {
                // Use lazy GPU team-color shaders on desktop (zero 9x CPU copies & zero mid-FBO GL uploads!)
                // and lazy per-team allocation on Android (avoids eagerly allocating 9 full HD bitmaps in heap).
                val useLazy = runCatching { GameEngine.canUseTeamShaders() || !GameEngine.isDesktopVersion() }
                    .getOrDefault(true)
                val variants = Team.getTeamColorVariants(hdBase, mode, useLazy)
                // When desktop teamShaders are disabled, Team.createTeamColorVariantsEager allocates
                // fresh per-team GL textures; upload crisp sharpened mipmaps onto every variant so
                // ALL teams stay razor-sharp when zoomed out!
                if (!useLazy && variants != null) {
                    for (slot in 1 until variants.size) {
                        val v = variants[slot]
                        if (v !== hdBase) {
                            enableCrispMipmapsForTexture(graphics, v, maxMipLevel = 4, preserveSilhouette = true)
                        }
                    }
                }
                variants
            }.getOrNull() ?: return null
            when (mode) {
                TeamColorMode.pureGreen -> baseEntry.hdTeamVariantsPureGreen = created
                TeamColorMode.hueAdd -> baseEntry.hdTeamVariantsHueAdd = created
                TeamColorMode.hueShift -> baseEntry.hdTeamVariantsHueShift = created
                else -> baseEntry.hdTeamVariantsPureGreen = created
            }
            return created
        }
    }

    internal fun scaleSourceRect(entry: HdTextureEntry, source: Rect): Rect {
        val hd = entry.hdTexture ?: return source
        val left = (source.left * entry.scaleX).roundToInt().coerceIn(0, hd.width)
        val top = (source.top * entry.scaleY).roundToInt().coerceIn(0, hd.height)
        val right = (source.right * entry.scaleX).roundToInt().coerceIn(left, hd.width)
        val bottom = (source.bottom * entry.scaleY).roundToInt().coerceIn(top, hd.height)
        return scratchSrcRect.get()!!.apply { set(left, top, right, bottom) }
    }

    internal fun centeredDestRectF(entry: HdTextureEntry, cx: Float, cy: Float): RectF {
        val hw = entry.vanilla.halfWidthFloat
        val hh = entry.vanilla.halfHeightFloat
        return scratchDstRectF.get()!!.apply { set(cx - hw, cy - hh, cx + hw, cy + hh) }
    }

    internal fun topLeftDestRectF(entry: HdTextureEntry, x: Float, y: Float): RectF =
        scratchDstRectF.get()!!.apply { set(x, y, x + entry.vanilla.width, y + entry.vanilla.height) }

    internal fun withSmoothHdPaint(original: Paint?, block: (Paint) -> Unit) {
        if (original == null) {
            block(smoothDefaultPaint)
            return
        }
        if ((original is UniquePaint && original.shader != null) || isPaintAlreadySmooth(original)) {
            block(original)
            return
        }
        withFilteredPaintViaHost(original, configure = { copy ->
            copy.setAntiAlias(true)
            copy.setFilterBitmap(true)
            enableNativePaintFilteringViaHost(copy)
        }, block = block)
    }

    override fun drawRotated(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        angle: Float,
        paint: Paint?,
    ): Boolean {
        val entry = resolveForDraw(texture, graphics) ?: return false
        val hdTexture = entry.hdTexture ?: return false
        withSmoothHdPaint(paint) { smoothPaint ->
            graphics.save()
            try {
                graphics.rotate(angle + 90f, x, y)
                graphics.drawImage(hdTexture, entry.fullHdSrc, centeredDestRectF(entry, x, y), smoothPaint)
            } finally {
                graphics.restore()
            }
        }
        return true
    }

    override fun drawTopLeft(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint?,
    ): Boolean {
        val entry = resolveForDraw(texture, graphics) ?: return false
        val hdTexture = entry.hdTexture ?: return false
        withSmoothHdPaint(paint) { smoothPaint ->
            graphics.drawImage(hdTexture, entry.fullHdSrc, topLeftDestRectF(entry, x, y), smoothPaint)
        }
        return true
    }

    override fun drawCentered(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint?,
    ): Boolean {
        val entry = resolveForDraw(texture, graphics) ?: return false
        val hdTexture = entry.hdTexture ?: return false
        withSmoothHdPaint(paint) { smoothPaint ->
            graphics.drawImage(hdTexture, entry.fullHdSrc, centeredDestRectF(entry, x, y), smoothPaint)
        }
        return true
    }

    override fun drawRect(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ): Boolean {
        val entry = resolveForDraw(texture, graphics)
        if (entry != null) {
            val hdTexture = entry.hdTexture ?: return false
            withSmoothHdPaint(paint) { smoothPaint ->
                graphics.drawImage(hdTexture, scaleSourceRect(entry, source), destination, smoothPaint)
            }
            return true
        }
        if (isHdTilesetsActive()) {
            val resolved = resolveMetaAtlasAndRect(texture, source, destination.width().toFloat())
            if (resolved != null) {
                withSmoothHdPaint(paint) { smoothPaint ->
                    graphics.drawImage(resolved.first, resolved.second, destination, smoothPaint)
                }
                return true
            }
        }
        return false
    }

    override fun drawRectF(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        source: Rect,
        destination: RectF,
        paint: Paint?,
    ): Boolean {
        val entry = resolveForDraw(texture, graphics)
        if (entry != null) {
            val hdTexture = entry.hdTexture ?: return false
            withSmoothHdPaint(paint) { smoothPaint ->
                graphics.drawImage(hdTexture, scaleSourceRect(entry, source), destination, smoothPaint)
            }
            return true
        }
        if (isHdTilesetsActive()) {
            val resolved = resolveMetaAtlasAndRect(texture, source, destination.width())
            if (resolved != null) {
                withSmoothHdPaint(paint) { smoothPaint ->
                    graphics.drawImage(resolved.first, resolved.second, destination, smoothPaint)
                }
                return true
            }
        }
        return false
    }

    override fun drawSoftware(
        graphics: GraphicsEngine,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ): Boolean {
        val entry = resolveForDraw(texture, graphics)
        if (entry != null) {
            val hdTexture = entry.hdTexture ?: return false
            if (texture.hasTransparency && !hdTexture.hasTransparency) {
                hdTexture.hasTransparency = true
            }
            withSmoothHdPaint(paint) { smoothPaint ->
                graphics.drawImageSoftware(hdTexture, scaleSourceRect(entry, source), destination, smoothPaint)
            }
            return true
        }
        if (isHdTilesetsActive()) {
            val resolved = resolveMetaAtlasAndRect(texture, source, destination.width().toFloat())
            if (resolved != null) {
                withSmoothHdPaint(paint) { smoothPaint ->
                    graphics.drawImageSoftware(resolved.first, resolved.second, destination, smoothPaint)
                }
                return true
            }
        }
        return false
    }

    internal fun normalizeAssetPath(raw: String): String {
        val cleaned = raw.replace('\\', '/').replace("//", "/").trimStart('/').lowercase()
        val unitIdx = cleaned.indexOf("assets/units/")
        if (unitIdx >= 0) return cleaned.substring(unitIdx)
        val tileIdx = cleaned.indexOf("assets/tilesets/")
        if (tileIdx >= 0) return cleaned.substring(tileIdx)
        if (cleaned.startsWith("units/")) return "assets/$cleaned"
        if (cleaned.startsWith("tilesets/")) return "assets/$cleaned"
        return cleaned
    }

    override fun onMemoryPressure(aggressive: Boolean) {
        // Release decoded HD bitmaps and per-team variant caches on Android (or aggressive trim)
        // so large mods and OS low-memory signals reclaim memory immediately; entries lazily reload on next draw.
        val isAndroid = runCatching { !GameEngine.isDesktopVersion() }.getOrDefault(false)
        if (!isAndroid && !aggressive) return
        synchronized(registryLock) {
            for (entry in entriesById) {
                if (entry != null) clearLoadedHdResources(entry)
            }
            for (entry in overflowEntries.values) {
                clearLoadedHdResources(entry)
            }
            metaFullOpaque = null
            metaFullAlpha = null
            metaHalfOpaque = null
            metaHalfAlpha = null
        }
        io.github.rwpp.graphicsext.lighting.WorldTurretHeatRenderer.onMemoryPressure(aggressive)
    }

    private fun clearLoadedHdResources(entry: HdTextureEntry) {
        synchronized(entry) {
            entry.hdTexture = null
            entry.hdTeamVariantsPureGreen = null
            entry.hdTeamVariantsHueAdd = null
            entry.hdTeamVariantsHueShift = null
            entry.loadFailed = false
        }
    }

    internal fun resetForTesting() {
        synchronized(registryLock) {
            entriesById = arrayOfNulls(512)
            overflowEntries = emptyMap()
            flameEntry = null
            laserChargeEntry = null
            lightningChargeEntry = null
            metaFullOpaque = null
            metaFullAlpha = null
            metaHalfOpaque = null
            metaHalfAlpha = null
            metaFullTileSize = 20
            metaHalfTileSize = 10
            enabledOverride = null
            terrainEnabledOverride = null
            pendingTerrainRefresh.set(false)
            resourceLoaderOverride = null
        }
    }
}
