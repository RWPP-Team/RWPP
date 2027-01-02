/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.graphics.ImageBitmap
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.actions.SpecialActionCategory
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.game.units.custom.actions.ExtraAction
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.game.units.Unit as GameUnit

expect fun hudImageFromPixels(pixels: IntArray, width: Int, height: Int): ImageBitmap
expect fun prepareHudTexture(texture: BitmapOrTexture)

expect fun readHudTexturePixels(
    texture: BitmapOrTexture, left: Int, top: Int,
    sourceWidth: Int, sourceHeight: Int, width: Int, height: Int
): IntArray

/** Immutable native inputs; Compose never reads live actions or changes the game's renderer. */
data class HudIconKey(
    val actionClass: Class<*>, val actionId: String, val typeIdentity: Int,
    val techLevel: Int, val teamColor: Int, val teamSlot: Int, val shownIdentity: Int,
    val iconId: Int, val iconVersion: Int, val left: Int, val top: Int,
    val sourceWidth: Int, val sourceHeight: Int, val overlayId: Int, val overlayVersion: Int,
    val overlayLeft: Int, val overlayTop: Int, val overlayWidth: Int, val overlayHeight: Int,
    val overlayColor: Int, val conversionEmblem: Boolean = false,
)

data class HudIconRequest(
    val key: HudIconKey, val type: UnitTypeInterface?,
    val shown: GameUnit?, val team: Team,
    val icon: BitmapOrTexture?, val overlay: BitmapOrTexture?,
)

fun SpecialAction.hudIconRequest(target: GameUnit): HudIconRequest {
    val shown = getUnitShownInUI(target)
    // Faction selectors often use convertTo and put the emblem on the destination building.
    // Preserve explicit UI references and leave animated units to the native preview renderer.
    val conversion = (this as? ExtraAction)?.config?.takeIf {
        shown == null && it.displayType == SpecialActionCategory.rally &&
            it.unitShownInUI == null && it.guiBuildUnit == null
    }?.convertToUnit?.resolvedType
    val type = shown?.unitTypeInterface ?: unitType ?: conversion
    val explicit = icon ?: type?.buildIcon
    val texture = explicit ?: (conversion as? CustomUnitMetadata)?.takeIf {
        it === type && it.isBuilding && it.total_frames == 1
    }?.image
    val crop = iconRect
    val left = (crop?.left ?: 0).coerceIn(0, ((texture?.width ?: 1) - 1).coerceAtLeast(0))
    val top = (crop?.top ?: 0).coerceIn(0, ((texture?.height ?: 1) - 1).coerceAtLeast(0))
    val width = (crop?.width() ?: texture?.width ?: 0).coerceIn(0, ((texture?.width ?: 0) - left).coerceAtLeast(0))
    val height = (crop?.height() ?: texture?.height ?: 0).coerceIn(0, ((texture?.height ?: 0) - top).coerceAtLeast(0))
    val overlay = getOverlayIcon(target)
    val overlayLeft = (crop?.left ?: 0).coerceIn(0, ((overlay?.width ?: 1) - 1).coerceAtLeast(0))
    val overlayTop = (crop?.top ?: 0).coerceIn(0, ((overlay?.height ?: 1) - 1).coerceAtLeast(0))
    val overlayWidth =
        (crop?.width() ?: overlay?.width ?: 0).coerceIn(0, ((overlay?.width ?: 0) - overlayLeft).coerceAtLeast(0))
    val overlayHeight =
        (crop?.height() ?: overlay?.height ?: 0).coerceIn(0, ((overlay?.height ?: 0) - overlayTop).coerceAtLeast(0))
    val team = target.team
    return HudIconRequest(
        HudIconKey(
            javaClass, actionIdString, System.identityHashCode(type),
            techLevel, team.color, team.getDisplaySlot(), System.identityHashCode(shown),
            texture?.id ?: -1, texture?.version ?: 0, left, top, width, height,
            overlay?.id ?: -1, overlay?.version ?: 0,
            overlayLeft, overlayTop, overlayWidth, overlayHeight, buttonColor,
            conversionEmblem = explicit == null && texture != null && overlay == null,
        ), type, shown, team, texture, overlay
    )
}

/** Native unit icon request used by unit type pickers outside the in-game action bar. */
fun UnitTypeInterface.hudIconRequest(team: Team): HudIconRequest = unitIconRequest(team, buildIcon)

private fun UnitTypeInterface.unitIconRequest(team: Team, texture: BitmapOrTexture?): HudIconRequest {
    val width = texture?.width ?: 0
    val height = texture?.height ?: 0
    return HudIconRequest(
        HudIconKey(
            javaClass, internalName, System.identityHashCode(this),
            1, team.color, team.getDisplaySlot(), 0,
            texture?.id ?: -1, texture?.version ?: 0, 0, 0, width, height,
            -1, 0, 0, 0, 0, 0, overlayColor = 0,
        ),
        this, null, team, texture, null,
    )
}

/** Native drawing is serialized by renderLock, including when an editor pauses drawAll. */
object ActionImages {
    private val lock = Any()
    private val images = LinkedHashMap<HudIconKey, ImageBitmap?>()
    private val inFlight = HashSet<HudIconKey>()
    private val pending = LinkedHashMap<HudIconKey, HudIconRequest>()
    private val visiblePending = LinkedHashMap<HudIconKey, HudIconRequest>()
    private var generation = 0L

    /** Keep Android's HUD icon cache compact (~3.5 MB max) so large mods have ample Java heap. */
    private val maxCachedImages: Int
        get() = if (runCatching { com.corrodinggames.rts.gameFramework.GameEngine.isDesktopVersion() }.getOrDefault(true)) 256 else 96

    private val maxPendingRequests: Int
        get() = if (runCatching { com.corrodinggames.rts.gameFramework.GameEngine.isDesktopVersion() }.getOrDefault(true)) 256 else 128

    @JvmOverloads
    fun load(action: SpecialAction, target: GameUnit, visible: Boolean = false): ImageBitmap? =
        request(action.hudIconRequest(target), visible)

    fun loadUnitType(type: UnitTypeInterface, team: Team, visible: Boolean = false): ImageBitmap? =
        request(type.hudIconRequest(team), visible)

    /** Editor objects always use UnitType.drawUnit, even if the build menu supplies a static icon. */
    fun loadUnitSprite(type: UnitTypeInterface, team: Team): ImageBitmap? {
        return request(type.unitIconRequest(team, null), visible = true)
    }

    fun hasPendingImages(): Boolean = synchronized(lock) {
        visiblePending.isNotEmpty() || pending.isNotEmpty() || inFlight.isNotEmpty()
    }

    fun request(request: HudIconRequest, visible: Boolean = false): ImageBitmap? = synchronized(lock) {
        val key = request.key
        if (images.containsKey(key)) {
            // LRU rather than insertion order: repeatedly displayed icons are the last to leave.
            val image = images.remove(key)
            images[key] = image
            return@synchronized image
        }
        if (request.icon == null && request.type == null && request.overlay == null) return@synchronized null
        if (key !in inFlight) {
            if (visible) {
                pending.remove(key)
                visiblePending.putIfAbsent(key, request)
            } else if (key !in visiblePending) pending.putIfAbsent(key, request)
        }
        val pendingCap = maxPendingRequests
        while (pending.size + visiblePending.size > pendingCap) {
            if (pending.isNotEmpty()) pending.remove(pending.keys.first())
            else visiblePending.remove(visiblePending.keys.first())
        }
        null
    }

    fun renderPending() = renderNextHudIcons()

    internal fun takeRequest(): Pair<HudIconRequest, Long>? = synchronized(lock) {
        val queue = visiblePending.ifEmpty { pending }
        val key = queue.keys.firstOrNull() ?: return null
        inFlight.add(key)
        queue.remove(key)!! to generation
    }

    internal fun publish(key: HudIconKey, requestGeneration: Long, image: ImageBitmap?) = synchronized(lock) {
        if (requestGeneration != generation) return@synchronized
        // Publication follows drawing, flushing and copying. Do not retry failed recipes every frame.
        inFlight.remove(key)
        images[key] = image
        val cacheCap = maxCachedImages
        while (images.size > cacheCap) images.remove(images.keys.first())
    }

    internal fun failed(key: HudIconKey, requestGeneration: Long, failure: Exception) {
        io.github.rwpp.api.logging.logger().warn("Native HUD image failed: $key", failure)
        publish(key, requestGeneration, null)
    }

    fun renderPending(render: (HudIconRequest) -> ImageBitmap) {
        val started = System.nanoTime()
        repeat(4) {
            if (it > 0 && System.nanoTime() - started >= 2_000_000L) return
            val (request, requestGeneration) = takeRequest() ?: return
            try {
                publish(request.key, requestGeneration, render(request))
            } catch (failure: Exception) {
                failed(request.key, requestGeneration, failure)
            }
        }
    }

    fun trimTo(limit: Int) = synchronized(lock) {
        val target = limit.coerceAtLeast(0)
        while (images.size > target) images.remove(images.keys.first())
        if (target == 0) {
            pending.clear()
        }
    }

    fun clear() = synchronized(lock) {
        generation++
        pending.clear(); visiblePending.clear(); images.clear(); inFlight.clear()
    }
}
