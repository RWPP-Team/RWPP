/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.CanvasLike
import io.github.rwpp.api.game.map.NativeMapEdges
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import com.corrodinggames.rts.game.units.Unit as GameUnit

private const val CORRECTION_DURATION_NANOS = 240_000_000L
private const val MAX_CORRECTION_DISTANCE = 192.0
private const val MAX_RENDER_OFFSET = 256.0

/** Value type and decay helper are kept independent from engine time for deterministic checks. */
internal data class RenderOffset(val x: Float, val y: Float)

internal fun decayRenderOffset(offset: RenderOffset, elapsedNanos: Long): RenderOffset {
    val remainingNanos = elapsedNanos.coerceIn(0L, CORRECTION_DURATION_NANOS)
    val scale = (1.0 - remainingNanos.toDouble() / CORRECTION_DURATION_NANOS).toFloat()
    return RenderOffset(offset.x * scale, offset.y * scale)
}

internal fun combineRenderCorrection(correction: RenderOffset, remaining: RenderOffset): RenderOffset? {
    val distance = hypot(correction.x.toDouble(), correction.y.toDouble())
    if (!distance.isFinite() || distance > MAX_CORRECTION_DISTANCE) return null

    val x = remaining.x + correction.x
    val y = remaining.y + correction.y
    val total = hypot(x.toDouble(), y.toDouble())
    if (!total.isFinite() || total == 0.0) return null
    val scale = minOf(1.0, MAX_RENDER_OFFSET / total).toFloat()
    return RenderOffset(x * scale, y * scale)
}

/** Applies presentation-only position corrections while the engine's render lock is held. */
object RenderCorrections {
    private data class TimedOffset(val offset: RenderOffset, val startedAtNanos: Long) {
        fun at(nowNanos: Long): RenderOffset = decayRenderOffset(offset, nowNanos - startedAtNanos)
    }

    private data class OriginalPosition(val unit: GameUnit, val x: Float, val y: Float)

    private val lock = Any()
    private val offsets = IdentityHashMap<GameUnit, TimedOffset>()

    /** Called after authoritative state has replaced the unit's coordinates. */
    @JvmStatic
    fun correct(unit: GameUnit, oldX: Float, oldY: Float) {
        if (oldX == unit.x && oldY == unit.y) return
        val engine = GameEngine.getInstance()
        val renderLock = engine.renderLock
        synchronized(renderLock) {
            val newX = unit.x
            val newY = unit.y
            val correctionX = oldX - newX
            val correctionY = oldY - newY
            val now = System.nanoTime()
            synchronized(lock) {
                val map = engine.map
                val edges = NativeMapEdges.edges
                val crossesMapEdge = map != null &&
                    ((edges.horizontal && abs(correctionX) > map.pixelWidth / 2f) ||
                        (edges.vertical && abs(correctionY) > map.pixelHeight / 2f))
                val next = if (crossesMapEdge) null else {
                    val remaining = offsets[unit]?.at(now) ?: RenderOffset(0f, 0f)
                    combineRenderCorrection(RenderOffset(correctionX, correctionY), remaining)
                }
                if (next == null) offsets.remove(unit) else offsets[unit] = TimedOffset(next, now)
            }
        }
    }

    internal fun hasOffsets() = synchronized(lock) { offsets.isNotEmpty() }

    @JvmStatic
    fun clear() {
        synchronized(lock) {
            offsets.clear()
        }
    }

    /** Called by the drawAll redirect while the native drawAllSynchronized lock is held. */
    @JvmStatic
    fun render(engine: RWGameEngine, canvas: CanvasLike?, delta: Float) {
        synchronized(engine.renderLock) {
            if (synchronized(lock) { offsets.isEmpty() }) {
                engine.drawAll(canvas, delta)
                return
            }
            val now = System.nanoTime()
            val shifted = ArrayList<Pair<GameUnit, RenderOffset>>()
            synchronized(lock) {
                val iterator = offsets.entries.iterator()
                while (iterator.hasNext()) {
                    val (unit, timed) = iterator.next()
                    val remaining = timed.at(now)
                    if (unit.removed || unit.dead || (remaining.x == 0f && remaining.y == 0f) ||
                        !(unit.x + remaining.x).isFinite() || !(unit.y + remaining.y).isFinite()
                    ) {
                        iterator.remove()
                    } else {
                        shifted += unit to remaining
                    }
                }
            }

            withTemporaryRenderOffsets(shifted) {
                engine.drawAll(canvas, delta)
            }
        }
    }

    private inline fun withTemporaryRenderOffsets(shifted: List<Pair<GameUnit, RenderOffset>>, draw: () -> Unit) {
        val originals = ArrayList<OriginalPosition>(shifted.size)
        try {
            shifted.forEach { (unit, offset) ->
                val x = unit.x
                val y = unit.y
                originals += OriginalPosition(unit, x, y)
                unit.x = x + offset.x
                unit.y = y + offset.y
            }
            draw()
        } finally {
            originals.asReversed().forEach { original ->
                original.unit.x = original.x
                original.unit.y = original.y
            }
        }
    }
}
