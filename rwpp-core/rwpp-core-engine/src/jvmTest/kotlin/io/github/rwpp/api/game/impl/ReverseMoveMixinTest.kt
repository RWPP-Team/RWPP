/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.game.units.Waypoint
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.actions.ActionId
import com.corrodinggames.rts.game.units.land.Tank
import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import io.github.rwpp.api.mixin.game.ConnectedMapUnitMixin
import io.github.rwpp.api.mixin.game.OrderableUnitReverseMoveMixin
import io.github.rwpp.api.mixin.game.WaypointActionIdAccessorMixin
import io.github.rwpp.api.mixin.game.WaypointReverseMoveMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import sun.misc.Unsafe
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReverseMoveMixinTest {
    @Test
    fun mixinSignaturesAvoidReEntrantTargetClassLoadingAndRuntimeCallbacksUseObjects() {
        val forbidden = setOf(
            "com.corrodinggames.rts.game.units.OrderableUnit",
            "com.corrodinggames.rts.game.units.Waypoint",
            "com.corrodinggames.rts.game.units.af",
        )
        for (mixin in listOf(
            WaypointActionIdAccessorMixin::class.java,
            WaypointReverseMoveMixin::class.java,
            OrderableUnitReverseMoveMixin::class.java,
        )) {
            for (method in mixin.declaredMethods) {
                val referenced = method.parameterTypes.map { it.name } + method.returnType.name
                assertTrue(
                    referenced.none { it in forbidden },
                    "${mixin.simpleName}.${method.name} must not expose target classes in its JVM descriptor: $referenced",
                )
            }
        }
        // Runtime callback mixins must be concrete Kotlin objects (not abstract classes) to prevent InstantiationError.
        for (callbackMixin in listOf(WaypointReverseMoveMixin::class.java, OrderableUnitReverseMoveMixin::class.java)) {
            assertFalse(Modifier.isAbstract(callbackMixin.modifiers), "${callbackMixin.simpleName} must not be abstract")
            assertTrue(callbackMixin.getDeclaredField("INSTANCE").get(null) != null, "${callbackMixin.simpleName} must be an object")
        }
        val apiMixins = io.github.rwpp.api.ApiMixins.classes()
        assertTrue(WaypointActionIdAccessorMixin::class.java in apiMixins)
        assertTrue(WaypointReverseMoveMixin::class.java in apiMixins)
        assertTrue(OrderableUnitReverseMoveMixin::class.java in apiMixins)
    }

    @Test
    fun waypointAndOrderableUnitReverseMoveMixinsTransformAndComposeCleanly() {
        val loader = javaClass.classLoader
        AsmRegistry.clear()
        try {
            AsmRegistry.register(WaypointActionIdAccessorMixin::class.java)
            AsmRegistry.register(WaypointReverseMoveMixin::class.java)
            val wpTarget = "com/corrodinggames/rts/game/units/Waypoint"
            val wpBytes = loader.getResourceAsStream("$wpTarget.class")!!.use { it.readBytes() }
            val wpNode = ClassNode().also {
                ClassReader(AsmProcessor().transform(wpTarget, wpBytes, loader)).accept(it, 0)
            }
            assertTrue(
                wpNode.interfaces.contains("io/github/rwpp/api/game/impl/NativeWaypointActionIdAccess"),
                "Waypoint must implement NativeWaypointActionIdAccess",
            )
            val getter = wpNode.methods.single { it.name == "rwppWaypointActionId" }
            val setter = wpNode.methods.single { it.name == "rwppSetWaypointActionId" }
            assertTrue(
                getter.instructions.toArray().filterIsInstance<FieldInsnNode>().any { it.name == "actionId" },
                "Accessor getter must read Waypoint.actionId",
            )
            assertTrue(
                setter.instructions.toArray().filterIsInstance<FieldInsnNode>().any { it.name == "actionId" },
                "Accessor setter must write Waypoint.actionId",
            )
            val matchesCalls = wpNode.methods.single { it.name == "matches" }
                .instructions.toArray().filterIsInstance<MethodInsnNode>()
            assertTrue(
                matchesCalls.any {
                    it.owner == "io/github/rwpp/api/mixin/game/WaypointReverseMoveMixin" &&
                        it.name == "distinguishReverseMoveWaypoints"
                },
                "Waypoint.matches must invoke distinguishReverseMoveWaypoints",
            )
        } finally {
            AsmRegistry.clear()
        }

        AsmRegistry.clear()
        try {
            AsmRegistry.register(ConnectedMapUnitMixin::class.java)
            AsmRegistry.register(OrderableUnitReverseMoveMixin::class.java)
            val unitTarget = "com/corrodinggames/rts/game/units/OrderableUnit"
            val unitBytes = loader.getResourceAsStream("$unitTarget.class")!!.use { it.readBytes() }
            val unitNode = ClassNode().also {
                ClassReader(AsmProcessor().transform(unitTarget, unitBytes, loader)).accept(it, 0)
            }
            val throttleMethod = unitNode.methods.single { it.name == "updateMoveThrottle" }
            val calls = throttleMethod.instructions.toArray().filterIsInstance<MethodInsnNode>()
            assertTrue(
                calls.any {
                    it.owner == "io/github/rwpp/api/mixin/game/OrderableUnitReverseMoveMixin" &&
                        it.name == "beginThrottleStep"
                },
                "updateMoveThrottle must invoke beginThrottleStep at HEAD",
            )
            assertTrue(
                calls.any {
                    it.owner == "io/github/rwpp/api/mixin/game/OrderableUnitReverseMoveMixin" &&
                        it.name == "endThrottleStep"
                },
                "updateMoveThrottle must invoke endThrottleStep at RETURN",
            )
            assertTrue(
                calls.any {
                    it.owner == "io/github/rwpp/api/mixin/game/OrderableUnitReverseMoveMixin" &&
                        it.name == "steerReverseMove"
                },
                "updateMoveThrottle must wrap turnBodyTowards with steerReverseMove",
            )
            val queueFollowMethod = unitNode.methods.single { it.name == "updateQueueFollow" }
            val queueCalls = queueFollowMethod.instructions.toArray().filterIsInstance<MethodInsnNode>()
            assertTrue(
                queueCalls.any {
                    it.owner == "io/github/rwpp/api/mixin/game/OrderableUnitReverseMoveMixin" &&
                        it.name == "beginQueueFollowStep"
                },
                "updateQueueFollow must invoke beginQueueFollowStep at HEAD",
            )
            assertTrue(
                queueCalls.any {
                    it.owner == "io/github/rwpp/api/mixin/game/OrderableUnitReverseMoveMixin" &&
                        it.name == "endQueueFollowStep"
                },
                "updateQueueFollow must invoke endQueueFollowStep at RETURN",
            )
            assertTrue(
                queueCalls.any {
                    it.owner == "io/github/rwpp/api/mixin/game/OrderableUnitReverseMoveMixin" &&
                        it.name == "alignReverseQueueFollow"
                },
                "updateQueueFollow must wrap turnBodyTowardsPoint with alignReverseQueueFollow",
            )
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun nativeWaypointWireFormatCopyAndResetPreserveReverseMoveMarker() {
        val actionIdField = Waypoint::class.java.getDeclaredField("actionId").apply { isAccessible = true }
        val original = Waypoint().apply {
            setMoveTo(180f, 320f)
            actionIdField.set(this, ReverseMoveProtocol.WAYPOINT_MARKER)
        }

        val out = OutputNetStream()
        original.write(out)
        val decoded = Waypoint()
        decoded.read(InputNetStream(out.toByteArray()))
        assertEquals(WaypointType.move, decoded.type)
        assertEquals(180f, decoded.targetX, 0.01f)
        assertEquals(320f, decoded.targetY, 0.01f)
        assertSame(ReverseMoveProtocol.WAYPOINT_MARKER, actionIdField.get(decoded) as ActionId?)

        val copied = Waypoint()
        copied.copyFrom(decoded)
        assertSame(ReverseMoveProtocol.WAYPOINT_MARKER, actionIdField.get(copied) as ActionId?)

        copied.resetToMove()
        assertNull(actionIdField.get(copied))
    }

    @Test
    fun forcedReverseSteeringAlignsRearToTargetAtAnyAngleAndRespectsEligibility() {
        val tank = allocateTank(reversePct = 0.60f, ignoresBody = false, turnSpeed = 10f)
        assertTrue(ReverseMoveProtocol.canUnitForcedReverse(tank))

        // Target directly behind (180° when nose faces 0°): immediately reversing with zero angle error.
        tank.angle = 0f
        tank.reversing = false
        val rearErr = ReverseMoveProtocol.turnBodyForForcedReverse(tank, 1f, 180f)
        assertTrue(tank.reversing)
        assertEquals(0f, rearErr, 0.05f)
        assertEquals(0f, tank.angle, 0.05f)
        assertEquals(180f, tank.moveHeading, 0.05f)

        // Target directly ahead (0° when nose faces 0°): must STILL stay reversing and rotate nose toward 180°.
        tank.angle = 0f
        tank.reversing = false
        val frontErr = ReverseMoveProtocol.turnBodyForForcedReverse(tank, 1f, 0f)
        assertTrue(tank.reversing)
        assertTrue(kotlin.math.abs(frontErr) > 170f, "Nose aligned with target should report ~180° rear error")
        assertTrue(kotlin.math.abs(tank.angle) >= 9.9f, "Tank must rotate toward 180° to point its rear at target")
        assertEquals(0f, tank.moveHeading, 0.05f)

        // Target 90° to the right (nose at 0° -> rear should align to +90°, so nose turns toward -90°).
        tank.angle = 0f
        tank.reversing = false
        val sideErr = ReverseMoveProtocol.turnBodyForForcedReverse(tank, 1f, 90f)
        assertTrue(tank.reversing)
        assertEquals(-90f, sideErr, 0.1f)
        assertEquals(-10f, tank.angle, 0.1f)
        assertEquals(90f, tank.moveHeading, 0.05f)

        // Non-reversible and body-ignoring units must not be forced into reverse (prevents stalling).
        assertFalse(ReverseMoveProtocol.canUnitForcedReverse(allocateTank(reversePct = 0f, ignoresBody = false)))
        assertFalse(ReverseMoveProtocol.canUnitForcedReverse(allocateTank(reversePct = 0.8f, ignoresBody = true)))
    }

    private fun allocateTank(reversePct: Float, ignoresBody: Boolean, turnSpeed: Float = 5f): TestReverseTank {
        val unit = unsafe.allocateInstance(TestReverseTank::class.java) as TestReverseTank
        unit.testReversePct = reversePct
        unit.testIgnoresBody = ignoresBody
        unit.testTurnSpeed = turnSpeed
        val turretsField: Field = NativeUnit::class.java.getDeclaredField("turrets").apply { isAccessible = true }
        val turretArray = ReflectArray.newInstance(turretsField.type.componentType, 4)
        repeat(4) { ReflectArray.set(turretArray, it, unsafe.allocateInstance(turretsField.type.componentType)) }
        turretsField.set(unit, turretArray)
        return unit
    }

    private class TestReverseTank private constructor() : Tank(true) {
        var testReversePct = 0.6f
        var testIgnoresBody = false
        var testTurnSpeed = 5f

        override fun getUnitTypeInterface(): com.corrodinggames.rts.game.units.UnitTypeInterface =
            com.corrodinggames.rts.game.units.UnitType.tank
        override fun getReverseSpeedPercentage(): Float = testReversePct
        override fun isMoveIgnoringBody(): Boolean = testIgnoresBody
        override fun getTurnSpeed(): Float = testTurnSpeed
        override fun getTurnAcceleration(): Float = 0f
    }

    private companion object {
        val unsafe: Unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
    }
}
