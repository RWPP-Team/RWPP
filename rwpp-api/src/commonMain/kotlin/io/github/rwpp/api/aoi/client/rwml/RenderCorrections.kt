package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.CanvasLike
import java.util.Collections
import java.util.IdentityHashMap
import com.corrodinggames.rts.game.units.Unit as GameUnit

private const val CORRECTION_DURATION_NANOS = 200_000_000L
private const val MAX_CORRECTION_DISTANCE = 128.0

/** Value type and decay helper are kept independent from engine time for deterministic checks. */
internal data class RenderOffset(val x: Float, val y: Float)

internal fun decayRenderOffset(offset: RenderOffset, elapsedNanos: Long): RenderOffset {
    val remainingNanos = elapsedNanos.coerceIn(0L, CORRECTION_DURATION_NANOS)
    val scale = (1.0 - remainingNanos.toDouble() / CORRECTION_DURATION_NANOS).toFloat()
    return RenderOffset(offset.x * scale, offset.y * scale)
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
        val renderLock = GameEngine.getInstance().renderLock
        synchronized(renderLock) {
            val newX = unit.x
            val newY = unit.y
            val correctionX = oldX - newX
            val correctionY = oldY - newY
            val now = System.nanoTime()
            synchronized(lock) {
                if (!oldX.isFinite() || !oldY.isFinite() || !newX.isFinite() || !newY.isFinite() ||
                    !correctionX.isFinite() || !correctionY.isFinite() || exceedsLimit(correctionX, correctionY)
                ) {
                    offsets.remove(unit)
                    return
                }

                val remaining = offsets[unit]?.at(now) ?: RenderOffset(0f, 0f)
                val combinedX = remaining.x + correctionX
                val combinedY = remaining.y + correctionY
                if (!combinedX.isFinite() || !combinedY.isFinite() || exceedsLimit(combinedX, combinedY) ||
                    (combinedX == 0f && combinedY == 0f)
                ) {
                    offsets.remove(unit)
                } else {
                    offsets[unit] = TimedOffset(RenderOffset(combinedX, combinedY), now)
                }
            }
        }
    }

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
            val live = Collections.newSetFromMap(IdentityHashMap<GameUnit, Boolean>())
            val shifted = ArrayList<Pair<GameUnit, RenderOffset>>()
            synchronized(lock) {
                for (unit in GameUnit.unitList.filterIsInstance<GameUnit>()) {
                    if (unit.removed) continue
                    live.add(unit)
                    val timed = offsets[unit] ?: continue
                    val remaining = timed.at(now)
                    if (remaining.x == 0f && remaining.y == 0f) {
                        offsets.remove(unit)
                        continue
                    }
                    if (!(unit.x + remaining.x).isFinite() || !(unit.y + remaining.y).isFinite()) {
                        offsets.remove(unit)
                        continue
                    }
                    shifted += unit to remaining
                }
                offsets.keys.removeIf { it !in live }
            }

            withTemporaryRenderOffsets(shifted) {
                engine.drawAll(canvas, delta)
            }
        }
    }

    private fun exceedsLimit(x: Float, y: Float): Boolean = x.toDouble() * x.toDouble() + y.toDouble() * y.toDouble() >
        MAX_CORRECTION_DISTANCE * MAX_CORRECTION_DISTANCE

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
