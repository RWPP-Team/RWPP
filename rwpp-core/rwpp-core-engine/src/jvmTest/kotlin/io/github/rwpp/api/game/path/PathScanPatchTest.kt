/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.path

import com.corrodinggames.rts.gameFramework.path.PathSolver
import com.corrodinggames.rts.gameFramework.path.PathSolverNode
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import sun.misc.Unsafe
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class PathScanPatchTest {
    @Test
    fun vanillaRoomKeepsTheOriginalFallbackBounds() {
        val previous = RwppRoomProtocol.movementOptions
        try {
            RwppRoomProtocol.movementOptions = RwppRoomOptions()
            assertEquals(10, PathScanBounds.limit(10, 5, 1))
            assertEquals(0, PathScanBounds.limit(0, 5, 1))
        } finally {
            RwppRoomProtocol.movementOptions = previous
        }
    }

    @Test
    fun patchesOnlyTheTwoFallbackScansOnce() {
        val target = PathSolver::class.java.name.replace('.', '/')
        val loader = javaClass.classLoader
        val bytes = loader.getResourceAsStream("$target.class")!!.use { it.readBytes() }
        val patch = PathScanPatch()
        val result = patch.transform(target, bytes, loader)
        val node = ClassNode().also { ClassReader(result).accept(it, 0) }
        val calls = node.methods.flatMap { method ->
            method.instructions.toArray().filterIsInstance<MethodInsnNode>()
                .filter { it.owner.endsWith("/PathScanBounds") }.map { method.name }
        }
        assertEquals(List(10) { "solveAStar" }, calls)
        assertSame(result, patch.transform(target, result, loader))
        // Resolve the transformed method so a stale StackMapTable fails this test.
        val defined = object : ClassLoader(loader) {
            fun loadPatched() = defineClass(null, result, 0, result.size)
        }.loadPatched()
        defined.getDeclaredMethod("solveAStar")
    }

    @Test
    fun nearestValidTileAndTieOrderMatchFullGridOnBlockedAndDisconnectedMaps() {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
        val solver = unsafe.allocateInstance(PathSolver::class.java) as PathSolver
        val w = 43
        val h = 19
        val costs = ByteArray(w*h)
        val stamps = IntArray(w*h)
        solver.terrainCost = costs
        solver.unitBlocked = ByteArray(w*h)
        solver.unitInfluence = ByteArray(w*h)
        fun field(name: String, value: Any) =
            PathSolver::class.java.getDeclaredField(name).apply { isAccessible = true }.set(solver, value)
        field("mapHeight", h)
        field("closedStamp", 42)
        field("closedCost", arrayOf(stamps, IntArray(w*h)))
        val random = Random(41)
        val probe = PathSolverNode()
        repeat(500) { trial ->
            val sx = random.nextInt(w)
            val sy = random.nextInt(h)
            val gx = random.nextInt(w)
            val gy = random.nextInt(h)
            for (i in costs.indices) {
                val possible = trial % 5 != 0 && random.nextInt(10) == 0
                costs[i] = if (possible) 0 else -1
                stamps[i] = if (possible) 42 else 41
            }
            if (trial % 2 == 0) {
                costs[sx*h+sy] = 0
                stamps[sx*h+sy] = 43
            }
            fun nearest(left: Int, right: Int, top: Int, bottom: Int, stamped: Boolean): Int {
                var best = -1
                var distance = Float.POSITIVE_INFINITY
                for (x in left until right) for (y in top until bottom) {
                    if (if (stamped) stamps[x*h+y] < 42 else costs[x*h+y].toInt() == -1) continue
                    val d = (x-gx).toFloat() * (x-gx) + (y-gy).toFloat() * (y-gy)
                    if (d < distance) { best = x*h+y; distance = d }
                }
                return best
            }
            for (node in listOf(null, probe)) {
                val radius = PathScanBounds.radius(solver, node, sx, sy, gx, gy)
                val left = PathScanBounds.limit(0, gx, radius)
                val right = PathScanBounds.limit(w, gx, radius)
                val top = PathScanBounds.limit(0, gy, radius)
                val bottom = PathScanBounds.limit(h, gy, radius)
                assertEquals(nearest(0, w, 0, h, node != null), nearest(left, right, top, bottom, node != null))
            }
        }
    }
}
