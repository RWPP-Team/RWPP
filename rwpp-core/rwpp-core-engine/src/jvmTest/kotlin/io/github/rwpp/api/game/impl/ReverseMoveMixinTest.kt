/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Waypoint
import io.github.rwpp.api.mixin.game.ReverseSteeringScope
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.Redirect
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
    @AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
    object ForwardingSteeringMod {
        @JvmStatic
        @Redirect(
            method = "updateMoveThrottle(FLcom/corrodinggames/rts/game/units/MoveDirective;Lcom/corrodinggames/rts/game/units/Waypoint;Z)V",
            target = "com/corrodinggames/rts/game/units/OrderableUnit.turnBodyTowards(FFZZ)F",
            require = 1,
        )
        fun turn(self: Any, delta: Float, angle: Float, switch: Boolean, allow: Boolean): Float =
            (self as OrderableUnit).turnBodyTowards(delta, angle, switch, allow)

        @JvmStatic
        @Redirect(
            method = "updateQueueFollow(FLcom/corrodinggames/rts/game/units/af;Lcom/corrodinggames/rts/game/units/MoveDirective;Lcom/corrodinggames/rts/game/units/Waypoint;)V",
            target = "com/corrodinggames/rts/game/units/OrderableUnit.turnBodyTowardsPoint(FF)F",
            require = 1,
        )
        fun point(self: Any, delta: Float, angle: Float): Float =
            (self as OrderableUnit).turnBodyTowardsPoint(delta, angle)
    }

    @Test
    fun steeringCoexistsWithThirdPartyRedirectsInEitherRegistrationOrder() {
        val loader = javaClass.classLoader
        val target = "com/corrodinggames/rts/game/units/OrderableUnit"
        val bytes = loader.getResourceAsStream("$target.class")!!.use { it.readBytes() }
        val handlers = listOf(ForwardingSteeringMod::class.java, OrderableUnitReverseMoveMixin::class.java)
        for (order in listOf(handlers, handlers.reversed())) {
            AsmRegistry.clear()
            try {
                order.forEach { AsmRegistry.register(it) }
                val node = ClassNode().also { ClassReader(AsmProcessor().transform(target, bytes, loader)).accept(it, 0) }
                for ((caller, hook) in listOf("updateMoveThrottle" to "turn", "updateQueueFollow" to "point")) {
                    val calls = node.methods.single { it.name == caller }.instructions.toArray().filterIsInstance<MethodInsnNode>()
                    assertEquals(1, calls.count { it.owner == handlers.first().name.replace('.', '/') && it.name == hook })
                    assertTrue(calls.any { it.owner == handlers.last().name.replace('.', '/') })
                }
            } finally {
                AsmRegistry.clear()
            }
        }
    }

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
            fun calls(method: String) = unitNode.methods.single { it.name == method }
                .instructions.toArray().filterIsInstance<MethodInsnNode>()
            for ((method, scope, turn) in listOf(
                Triple("updateMoveThrottle", "Throttle", "turnBodyTowards"),
                Triple("updateQueueFollow", "Follow", "turnBodyTowardsPoint"),
            )) {
                val calls = calls(method)
                assertEquals(1, calls.count { it.owner == unitTarget && it.name == turn })
                assertEquals(1, calls.count { it.name == "begin$scope" })
                assertTrue(calls.any { it.name == "end$scope" })
                assertFalse(calls.any { it.name == "call" || it.name == "valueOf" })
            }
            assertEquals(1, calls("turnBodyTowards").count { it.name == "steerReverseMove" })
            assertEquals(1, calls("turnBodyTowardsPoint").count { it.name == "turnBodyTowards" })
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
    fun ordinarySteeringKeepsNativeTurnAndFollowSemantics() {
        val wp = Waypoint().apply { setMoveTo(120f, 90f) }
        for (angle in listOf(-179f, -45f, 0f, 110f, 180f)) {
            for (canSwitch in listOf(false, true)) for (allow in listOf(false, true)) {
                val reference = allocateTank(0.6f, false)
                val actual = allocateTank(0.6f, false)
                val expected = reference.turnBodyTowards(1f, angle, canSwitch, allow)
                val callback = CallbackInfo(null, true)
                OrderableUnitReverseMoveMixin.beginThrottle(actual, 0.5f, null, wp)
                OrderableUnitReverseMoveMixin.steerReverseMove(callback, actual, 1f, angle)
                assertFalse(callback.isCancelled())
                val result = ForwardingSteeringMod.turn(actual, 1f, angle, canSwitch, allow)
                OrderableUnitReverseMoveMixin.endThrottle()
                assertEquals(expected.toRawBits(), result.toRawBits())
                assertEquals(reference.angle.toRawBits(), actual.angle.toRawBits())
                assertEquals(reference.reversing, actual.reversing)
                val follow = reference.turnBodyTowardsPoint(1f, angle)
                OrderableUnitReverseMoveMixin.beginFollow(actual, 0.5f, null, null, null)
                OrderableUnitReverseMoveMixin.steerReverseMove(callback, actual, 1f, angle)
                assertFalse(callback.isCancelled())
                val aligned = ForwardingSteeringMod.point(actual, 1f, angle)
                OrderableUnitReverseMoveMixin.endFollow()
                assertEquals(follow.toRawBits(), aligned.toRawBits())
                assertEquals(reference.angle.toRawBits(), actual.angle.toRawBits())
                assertEquals(reference.reversing, actual.reversing)
            }
        }
    }

    @Test
    fun nestedTurnsConsumeOnlyTheirOwnMarkerAndClearSkippedTurns() {
        val scope = ReverseSteeringScope()
        val outer = Any()
        val inner = Any()
        scope.enter(outer, true)
        scope.enter(outer, false)
        assertFalse(scope.consume(outer))
        scope.enter(inner, true)
        assertFalse(scope.consume(outer))
        assertTrue(scope.consume(inner))
        assertFalse(scope.consume(inner))
        scope.leave()
        scope.leave()
        assertTrue(scope.consume(outer))
        assertFalse(scope.consume(outer))
        scope.leave()
        scope.enter(inner, true)
        scope.leave()
        assertFalse(scope.consume(inner))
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
