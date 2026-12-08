package io.github.rwpp.diplomacy

import kotlin.math.max
import kotlin.math.min

internal data class TerritoryClaim(
    val owner: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    fun intersects(left: Float, top: Float, right: Float, bottom: Float): Boolean =
        max(this.left, left) < min(this.right, right) &&
            max(this.top, top) < min(this.bottom, bottom)

    fun blocksMovement(fromX: Float, fromY: Float, toX: Float, toY: Float): Boolean {
        if (fromX > left && fromX < right && fromY > top && fromY < bottom) {
            val west = fromX.toDouble() - left
            val north = fromY.toDouble() - top
            val east = right.toDouble() - fromX
            val south = bottom.toDouble() - fromY
            val depth = min(min(west, east), min(north, south))

            // If every nearest edge recedes at the start, even a step ending outside goes deeper.
            val neverDeepens = (west == depth && toX <= fromX) || (east == depth && toX >= fromX) ||
                (north == depth && toY <= fromY) || (south == depth && toY >= fromY)
            val endDepth = min(
                min(toX.toDouble() - left, right.toDouble() - toX),
                min(toY.toDouble() - top, bottom.toDouble() - toY),
            )
            return !neverDeepens || endDepth >= depth
        }

        // Clip the segment against both open axis intervals. A single point of contact is not entry.
        var enter = 0.0
        var leave = 1.0
        val dx = toX.toDouble() - fromX
        if (dx == 0.0) {
            if (fromX <= left || fromX >= right) return false
        } else {
            val tLeft = (left.toDouble() - fromX) / dx
            val tRight = (right.toDouble() - fromX) / dx
            enter = max(enter, min(tLeft, tRight))
            leave = min(leave, max(tLeft, tRight))
        }
        val dy = toY.toDouble() - fromY
        if (dy == 0.0) {
            if (fromY <= top || fromY >= bottom) return false
        } else {
            val tTop = (top.toDouble() - fromY) / dy
            val tBottom = (bottom.toDouble() - fromY) / dy
            enter = max(enter, min(tTop, tBottom))
            leave = min(leave, max(tTop, tBottom))
        }
        return enter < leave
    }
}

internal class DiplomacyTerritory(val claims: List<TerritoryClaim>) {
    fun intersects(left: Float, top: Float, right: Float, bottom: Float, blocksOwner: (Int) -> Boolean): Boolean =
        claims.any { it.intersects(left, top, right, bottom) && blocksOwner(it.owner) }

    fun claimsIntersecting(left: Float, top: Float, right: Float, bottom: Float): List<TerritoryClaim> =
        claims.filter { it.intersects(left, top, right, bottom) }

    fun blocksMovement(fromX: Float, fromY: Float, toX: Float, toY: Float, blocksOwner: (Int) -> Boolean): Boolean =
        (fromX != toX || fromY != toY) && claims.any {
            max(fromX, toX) > it.left && min(fromX, toX) < it.right &&
                max(fromY, toY) > it.top && min(fromY, toY) < it.bottom &&
                blocksOwner(it.owner) && it.blocksMovement(fromX, fromY, toX, toY)
        }
}
