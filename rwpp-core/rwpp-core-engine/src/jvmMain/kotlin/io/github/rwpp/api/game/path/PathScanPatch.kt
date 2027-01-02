/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.path

import com.corrodinggames.rts.gameFramework.path.PathSolver
import com.corrodinggames.rts.gameFramework.path.PathSolverNode
import io.github.rwml.api.ClassFilePatch
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.tree.*
import kotlin.math.abs

/** The start, when eligible in an RWPP exclusive room, bounds the distance to the nearest candidate.
 * An inclusive square preserves both the winner and the original order of ties. */
internal object PathScanBounds {
    @JvmStatic
    fun radius(solver: PathSolver, probe: PathSolverNode?, sx: Int, sy: Int, gx: Int, gy: Int): Int {
        if (!RwppRoomProtocol.movementOptions.exclusive) return 65535
        val qualifies = if (probe == null) solver.getTileCost(sx, sy) != -1
        else probe.set(sx.toShort(), sy.toShort()).isStampCurrent(solver, 0)
        // The game's grid coordinates are shorts. Cover even opposite signed extremes.
        return if (qualifies) abs(sx - gx) + abs(sy - gy) else 65535
    }

    @JvmStatic
    fun limit(original: Int, goal: Int, radius: Int): Int =
        if (!RwppRoomProtocol.movementOptions.exclusive) original
        else if (original == 0) maxOf(0, goal - radius) else minOf(original, goal + radius + 1)
}

/** JVM game bytecode only. Leave unrecognized or already modified searches alone. */
class PathScanPatch : ClassFilePatch {
    override fun transform(internalName: String, classfileBuffer: ByteArray, loader: ClassLoader?): ByteArray {
        val path = "com/corrodinggames/rts/gameFramework/path/"
        if (internalName != path + "PathSolver") return classfileBuffer
        val reader = ClassReader(classfileBuffer)
        val type = ClassNode().also { reader.accept(it, ClassReader.EXPAND_FRAMES) }
        if (type.name != internalName) return classfileBuffer
        val search = type.methods.singleOrNull { it.name == "solveAStar" && it.desc == "()Ljava/util/LinkedList;" }
            ?: return classfileBuffer
        val code = search.instructions.toArray().filter { it.opcode >= 0 }
        fun slot(i: Int, op: Int, index: Int) = (code.getOrNull(i) as? VarInsnNode)?.let {
            it.opcode == op && it.`var` == index
        } == true
        val pathStore = code.indices.singleOrNull { slot(it, ASTORE, 1) } ?: return classfileBuffer
        val request = code.getOrNull(pathStore - 1) as? FieldInsnNode ?: return classfileBuffer
        if (request.owner != internalName || request.name != "currentPath" || request.desc != "L${path}Path;")
            return classfileBuffer

        fun match(i: Int, stamped: Boolean): Boolean {
            val x = if (stamped) 33 else 23
            val goal = if (stamped) 11 else 16
            if (code[i].opcode != ICONST_0 || i + 30 >= code.size ||
                !slot(i+1, ISTORE, x) || !slot(i+2, ILOAD, x) || !slot(i+3, ILOAD, 7) ||
                code[i+4].opcode != IF_ICMPGE || code[i+5].opcode != ICONST_0 ||
                !slot(i+6, ISTORE, x+1) || !slot(i+7, ILOAD, x+1) || !slot(i+8, ILOAD, 6) ||
                code[i+9].opcode != IF_ICMPGE || !slot(i+10, ALOAD, if (stamped) 32 else 0) ||
                !slot(i+11, ILOAD, x) || !slot(i+12, ILOAD, x+1)) return false
            val test = code[i+13] as? MethodInsnNode ?: return false
            if (stamped) {
                if (test.owner != path + "PathSolverNode" || test.name != "set" ||
                    !slot(i+15, ALOAD, 32) || !slot(i+16, ALOAD, 0) || code[i+17].opcode != ICONST_0 ||
                    (code[i+18] as? MethodInsnNode)?.name != "isStampCurrent" || code[i+19].opcode != IFEQ) return false
            } else if (test.owner != internalName || test.name != "getTileCost" ||
                code[i+14].opcode != ICONST_M1 || code[i+15].opcode != IF_ICMPEQ) return false
            val d = i + if (stamped) 20 else 16
            val distance = code[d+8] as? MethodInsnNode ?: return false
            return distance.owner == "com/corrodinggames/rts/gameFramework/CommonUtils" &&
                distance.name == "distanceSquared" && distance.desc == "(FFFF)F" &&
                slot(d, ILOAD, x) && slot(d+2, ILOAD, x+1) && slot(d+4, ILOAD, goal) && slot(d+6, ILOAD, goal+1)
        }

        val terrain = code.indices.singleOrNull { match(it, false) } ?: return classfileBuffer
        val visited = code.indices.singleOrNull { match(it, true) } ?: return classfileBuffer
        val helper = "io/github/rwpp/api/game/path/PathScanBounds"
        val radiusSlot = search.maxLocals
        for (loop in listOf(terrain, visited)) {
            val goal = if (loop == visited) 11 else 16
            val exit = (code[loop+4] as JumpInsnNode).label
            // Keep the radius live only inside this loop. Extend the existing stack
            // maps without asking ASM to resolve game classes during class loading.
            var insn: AbstractInsnNode? = code[loop]
            while (insn !== exit) {
                if (insn == null) return classfileBuffer
                if (insn is FrameNode) {
                    val locals = insn.local
                    val slots = locals.size + locals.count { it == LONG || it == DOUBLE }
                    repeat(radiusSlot - slots) { locals.add(TOP) }
                    locals.add(INTEGER)
                }
                insn = insn.next
            }
            search.instructions.insertBefore(code[loop], InsnList().apply {
                add(VarInsnNode(ALOAD, 0))
                if (loop == visited) add(VarInsnNode(ALOAD, 32)) else add(InsnNode(ACONST_NULL))
                for (axis in listOf("startX", "startY")) {
                    add(VarInsnNode(ALOAD, 1))
                    add(FieldInsnNode(GETFIELD, path + "Path", axis, "S"))
                }
                add(VarInsnNode(ILOAD, goal))
                add(VarInsnNode(ILOAD, goal+1))
                add(MethodInsnNode(INVOKESTATIC, helper, "radius", "(L${path}PathSolver;L${path}PathSolverNode;IIII)I", false))
                add(VarInsnNode(ISTORE, radiusSlot))
            })
            for (offset in listOf(0, 3, 5, 8)) {
                search.instructions.insert(code[loop+offset], InsnList().apply {
                    add(VarInsnNode(ILOAD, if (offset < 5) goal else goal+1))
                    add(VarInsnNode(ILOAD, radiusSlot))
                    add(MethodInsnNode(INVOKESTATIC, helper, "limit", "(III)I", false))
                })
            }
        }
        val writer = ClassWriter(reader, ClassWriter.COMPUTE_MAXS)
        type.accept(writer)
        return writer.toByteArray()
    }
}
