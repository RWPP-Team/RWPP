/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.minimap

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.gameFramework.CommonUtils
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.gui.MinimapHandler
import com.corrodinggames.rts.gameFramework.gui.MinimapHandlerNotificationType
import com.corrodinggames.rts.game.units.actions.MapPingType
import io.github.rwpp.game.nativeaccess.NativeMinimapAnimationAccess
import io.github.rwpp.game.nativeaccess.NativeMinimapNotificationAccess
import io.github.rwpp.logic.hud.NativeHudVisibility
import kotlin.math.roundToInt

internal data class MinimapNativeAlert(
    val x: Float,
    val y: Float,
    val type: MinimapHandlerNotificationType,
    val scaleX: Float,
    val scaleY: Float,
)

internal data class MinimapProjectileMarker(val x: Float, val y: Float, val radiusFraction: Float, val color: Int)

internal const val MINIMAP_PING_LIFE = 470f
internal const val MINIMAP_PING_ALPHA = 0.8f
internal const val MINIMAP_PING_WOBBLE_AMPLITUDE = 2f
internal const val MINIMAP_PING_WOBBLE_PERIOD = 60f
internal const val MINIMAP_PING_Y_OFFSET = 2f
/** effects2 strip (index 9) carries the ping icon at frame 6 and type markers at 7 + ordinal. */
internal const val MINIMAP_PING_STRIP = 9
/** Native minimap pings spawn on effect draw layer 4. */
internal const val MINIMAP_PING_DRAW_LAYER = 4
internal const val MINIMAP_PING_ICON_FRAME = 6
internal const val MINIMAP_PING_MARKER_FRAME_BASE = 7
/** Only used if the native minimap has not initialized its real sidebar width yet. */
internal const val MINIMAP_PING_FALLBACK_MINIMAP_WIDTH = 120f

/** World coordinates survive in the snapshot; Compose projects them onto its own minimap size. */
internal data class MinimapPing(
    val x: Float,
    val y: Float,
    val type: MapPingType,
    /** Team color for the icon tint; -1 matches the native default white paint. */
    val color: Int,
    val life: Float = MINIMAP_PING_LIFE,
    val lifeMax: Float = MINIMAP_PING_LIFE,
)

/** Native EffectObject.update deactivates below zero, so a life of exactly zero still draws. */
internal fun advanceMinimapPings(pings: MutableList<MinimapPing>, delta: Float) {
    val iterator = pings.listIterator()
    while (iterator.hasNext()) {
        val ping = iterator.next()
        val life = ping.life - delta
        if (life < 0f) iterator.remove() else iterator.set(ping.copy(life = life))
    }
}

/**
 * Native paint alpha comes from the effect fields alone (fadeOut * 0.8); LightingColorFilter
 * tints RGB only and ignores the team tint's alpha channel, so a translucent team color
 * (Team.getColor id -3 returns argb(185, 90, 90, 90)) does not dim the sprite any further.
 */
internal fun minimapPingOpacity(life: Float, lifeMax: Float): Float {
    val fade = if (lifeMax > 0f) (life / lifeMax).coerceIn(0f, 1f) else 0f
    return (fade * MINIMAP_PING_ALPHA).coerceIn(0f, 1f)
}

/** Map pings reach the Aero minimap only when the native HUD is hidden and the setting allows it. */
internal fun mapPingCaptureAllowed(hidden: Boolean, showMapPingsOnMinimap: Boolean): Boolean =
    hidden && showMapPingsOnMinimap

/** True for the native minimap ping sprites: layer 4, the effects2 strip, icon frame 6 or a marker frame. */
internal fun isNativeMinimapPingEffect(drawLayer: Int, stripIndex: Int, frameIndex: Int): Boolean {
    if (drawLayer != MINIMAP_PING_DRAW_LAYER || stripIndex != MINIMAP_PING_STRIP) return false
    return frameIndex == MINIMAP_PING_ICON_FRAME ||
            frameIndex in MINIMAP_PING_MARKER_FRAME_BASE until MINIMAP_PING_MARKER_FRAME_BASE + MapPingType.entries.size
}

/**
 * Deactivates native layer-4 pings that were spawned before the native HUD was hidden. Their
 * coordinates are bound to the native minimap's pixel grid, which the Aero HUD no longer renders,
 * yet the native effect pass keeps drawing them for up to MINIMAP_PING_LIFE ticks after the switch.
 */
internal fun deactivateNativeMinimapPings() {
    val pool = EffectEngine.pool ?: return
    for (effect in pool) {
        if (effect?.active != true) continue
        if (isNativeMinimapPingEffect(effect.drawLayer.toInt(), effect.stripIndex, effect.frameIndex)) {
            effect.deactivate()
        }
    }
}

/** Native pings wobble vertically, matching EffectObject's draw-time sine over 60 frames. */
internal fun minimapPingWobble(life: Float, lifeMax: Float): Float =
    if (MINIMAP_PING_WOBBLE_PERIOD <= 0f) 0f
    else CommonUtils.sin((lifeMax - life) / MINIMAP_PING_WOBBLE_PERIOD * 360f) * MINIMAP_PING_WOBBLE_AMPLITUDE

internal data class MinimapNativeSnapshot(
    val alerts: List<MinimapNativeAlert> = emptyList(),
    val projectileMarkers: List<MinimapProjectileMarker> = emptyList(),
    val notificationPulseAngle: Float = 0f,
    val borderFlashColor: Int? = null,
    val pings: List<MinimapPing> = emptyList(),
    /** Native MinimapHandler width from the latest capture, so all pings scale consistently. */
    val nativeMinimapWidth: Float = MINIMAP_PING_FALLBACK_MINIMAP_WIDTH,
)

internal data class MinimapNotificationFade(val scaleX: Float, val scaleY: Float)

/** Keeps the render-only animation updates identical to MinimapHandler.render(delta). */
internal fun advanceNativeMinimapAngle(angle: Float, delta: Float, speed: Float): Float {
    var next = angle + speed * delta
    if (next > 180f) next -= 180f
    return next
}

/** Native notifications first shrink horizontally, then vertically once scaleX reaches zero. */
internal fun advanceNativeMinimapNotification(
    scaleX: Float,
    scaleY: Float,
    delta: Float,
): MinimapNotificationFade {
    val nextX = CommonUtils.applyDeadzone(scaleX, 0.04f * delta)
    val nextY = if (nextX == 0f) CommonUtils.applyDeadzone(scaleY, 0.005f * delta) else scaleY
    return MinimapNotificationFade(nextX, nextY)
}

internal fun minimapAlertDrawScale(type: MinimapHandlerNotificationType, scaleX: Float): Float =
    scaleX.coerceIn(if (type == MinimapHandlerNotificationType.unit) 0.03f else 0.05f, 1f)

/** Alert border colors follow the native minimap pulse; unit hits also flash red per the requested Aero behavior. */
internal fun minimapBorderFlashColor(
    types: Iterable<MinimapHandlerNotificationType>,
    nukeActive: Boolean,
    angle: Float,
): Int? {
    val hasDamage = types.any { it != MinimapHandlerNotificationType.message }
    val hasMessage = types.any { it == MinimapHandlerNotificationType.message }
    if (!nukeActive && !hasDamage && !hasMessage) return null
    val pulse = CommonUtils.sin(angle)
    return when {
        nukeActive -> android.graphics.Color.argb(255, 0, (pulse * 230f).toInt(), 0)
        hasDamage -> android.graphics.Color.argb(255, (pulse * 230f).toInt(), 0, 0)
        else -> android.graphics.Color.argb(255, 12, (pulse * 220f).toInt(), (pulse * 220f).toInt())
    }
}

internal fun minimapAlertColor(type: MinimapHandlerNotificationType, angle: Float): Int {
    if (type == MinimapHandlerNotificationType.message) return android.graphics.Color.argb(200, 12, 227, 219)
    val alphaAndRed = (50f + CommonUtils.sin(angle) * 190f).toInt()
    return android.graphics.Color.argb(alphaAndRed, alphaAndRed, 0, 0)
}

/** Nuke circles keep the owning team's color and pulse on the native minimap render angle. */
internal fun minimapNukeMarkerColor(teamColor: Int, angle: Float): Int {
    val alpha = (102f + CommonUtils.sin(angle) * 153f).roundToInt().coerceIn(102, 255)
    return (teamColor and 0x00ffffff) or (alpha shl 24)
}

/** Called only after the native minimap render is cancelled; advances native render-only state once per frame.
 *  Ping life itself advances on the game update path via [advancePings]. */
internal object AeroMinimapSignals {
    private const val MAX_MINIMAP_PINGS = 32
    private val emptySnapshot = MinimapNativeSnapshot()

    @Volatile
    private var latest = emptySnapshot
    private var owner: MinimapHandler? = null
    private val pings = ArrayList<MinimapPing>()

    /** Called on the game thread from the native map-ping command; stores world coordinates. */
    @Synchronized
    fun capturePing(x: Float, y: Float, color: Int, type: MapPingType, minimap: MinimapHandler? = null) {
        if (!NativeHudVisibility.hidden) return
        if (!x.isFinite() || !y.isFinite()) return
        // A ping can arrive before the first cancelled render; claiming the owner here keeps it.
        if (minimap != null && owner !== minimap) {
            latest = emptySnapshot
            owner = minimap
            pings.clear()
        }
        if (pings.size >= MAX_MINIMAP_PINGS) pings.removeAt(0)
        pings.add(MinimapPing(x, y, type, color))
        val nativeMinimapWidth = minimap?.width?.takeIf { it.isFinite() && it > 0f }
            ?: latest.nativeMinimapWidth
        // Refresh immediately so a ping spawned before the first cancelled render still draws.
        latest = latest.copy(pings = pings.toList(), nativeMinimapWidth = nativeMinimapWidth)
    }

    /**
     * Advances ping life on the game update path (EffectEngine.updateEffects), matching the native
     * EffectObject.update cadence: pause, replay speed and camera pans no longer freeze the fade.
     */
    @Synchronized
    fun advancePings(delta: Float) {
        if (pings.isEmpty() && latest.pings.isEmpty()) return
        advanceMinimapPings(pings, delta)
        latest = latest.copy(pings = pings.toList())
    }

    @Synchronized
    fun capture(minimap: MinimapHandler, delta: Float) {
        if (owner !== minimap) {
            latest = emptySnapshot
            owner = minimap
            pings.clear()
        }
        val nativeMinimapWidth = minimap.width.takeIf { it.isFinite() && it > 0f }
            ?: MINIMAP_PING_FALLBACK_MINIMAP_WIDTH

        val animation = minimap as NativeMinimapAnimationAccess
        val notifications = minimap.damageNotifications
        // render(F) is cancelled at HEAD, so its two render-only angles advance here exactly once.
        val nextPulseAngle = advanceNativeMinimapAngle(animation.rwppNotificationPulseAngle(), delta, 6f)
        animation.rwppNotificationPulseAngle(nextPulseAngle)
        val projectiles = Projectile.allProjectiles
        if (notifications.isEmpty() && projectiles.isEmpty()) {
            latest = if (pings.isEmpty()) {
                emptySnapshot
            } else MinimapNativeSnapshot(pings = pings.toList(), nativeMinimapWidth = nativeMinimapWidth)
            return
        }
        val notificationTypes = ArrayList<MinimapHandlerNotificationType>(notifications.size)
        val alerts = ArrayList<MinimapNativeAlert>(notifications.size)
        val iterator = notifications.iterator()

        while (iterator.hasNext()) {
            val access = iterator.next() as? NativeMinimapNotificationAccess ?: continue
            val type = access.rwppSignalType()
            val scaleX = access.rwppSignalScaleX()
            val scaleY = access.rwppSignalScaleY()
            notificationTypes += type
            // Snapshot pre-decay values, matching the native renderer's draw-then-decay order.
            alerts += MinimapNativeAlert(
                access.rwppSignalX().toFloat(), access.rwppSignalY().toFloat(), type, scaleX, scaleY
            )

            val faded = advanceNativeMinimapNotification(scaleX, scaleY, delta)
            access.rwppSignalScaleX(faded.scaleX)
            if (faded.scaleX == 0f) {
                access.rwppSignalScaleY(faded.scaleY)
                if (faded.scaleY == 0f) iterator.remove()
            }
        }

        val projectileMarkers = ArrayList<MinimapProjectileMarker>()
        var nukeActive = false
        val projectileItems = projectiles.items()
        val nativeMinimapSize = minOf(minimap.width, minimap.height).takeIf { it > 0f } ?: 120f
        for (index in projectiles.indices) {
            val projectile = projectileItems[index] as? Projectile ?: continue
            if (projectile.nukeWeapon) nukeActive = true
            val interceptedNuke = projectile.interceptTargetProjectile?.nukeWeapon == true
            if ((projectile.nukeWeapon || interceptedNuke) && projectile.sourceUnit != null) {
                val radius = if (projectile.nukeWeapon) 4f else 2f
                projectileMarkers += MinimapProjectileMarker(
                    projectile.x,
                    projectile.y,
                    radius / nativeMinimapSize,
                    projectile.sourceUnit.team.teamColorPaint.color
                )
            }
        }

        val currentBorderColor = if (notificationTypes.isNotEmpty() || nukeActive) {
            val nextBorderAngle = advanceNativeMinimapAngle(animation.rwppBorderFlashAngle(), delta, 5f)
            animation.rwppBorderFlashAngle(nextBorderAngle)
            minimapBorderFlashColor(notificationTypes, nukeActive, nextBorderAngle)
        } else null
        latest = if (alerts.isEmpty() && projectileMarkers.isEmpty() && currentBorderColor == null && pings.isEmpty()) {
            emptySnapshot
        } else {
            MinimapNativeSnapshot(
                alerts, projectileMarkers, nextPulseAngle, currentBorderColor, pings.toList(), nativeMinimapWidth,
            )
        }
    }

    @Synchronized
    fun snapshot(): MinimapNativeSnapshot = latest

    @Synchronized
    fun clear() {
        owner = null
        latest = emptySnapshot
        pings.clear()
    }
}

