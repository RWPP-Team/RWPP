/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.gameFramework.utility.FastArrayList
import io.github.rwpp.api.mixin.game.NativeInitialTurretAllocationMixin
import io.github.rwpp.api.mixin.game.NativeProduceUnitsAllocationMixin
import io.github.rwpp.api.mixin.game.NativeProduceUnitsScratchMixin
import io.github.rwpp.api.mixin.game.SpawnedUnitScratch
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NativeUnitAllocationMixinTest {
    @Test
    fun pooledSpawnListIsReentrantAndReleasesReferencesOnFailure() {
        val scratch = SpawnedUnitScratch()
        lateinit var outer: FastArrayList
        assertFailsWith<IllegalStateException> {
            scratch.use {
                outer = scratch.obtain().apply { add(Any()) }
                scratch.use {
                    val inner = scratch.obtain()
                    assertNotSame(outer, inner)
                    inner.add(Any())
                }
                assertEquals(1, outer.size)
                error("outcome failed")
            }
        }
        scratch.use {
            assertSame(outer, scratch.obtain())
            assertTrue(outer.isEmpty())
            repeat(128) { outer.add(Any()) }
        }
        scratch.use { assertNotSame(outer, scratch.obtain()) }
    }

    @Test
    fun nativeConstructorAndProduceOutcomeContainAllocationHooks() {
        assertCallbackAt(
            "com/corrodinggames/rts/game/units/Unit",
            "<init>",
            "initializeBuiltInTurrets",
            NativeInitialTurretAllocationMixin::class.java,
        )
        assertCallbackAt(
            "com/corrodinggames/rts/game/units/custom/actions/outcomes/ProduceUnits",
            "\$asm\$wrapMethod\$original\$apply",
            "obtainSpawnList",
            NativeProduceUnitsScratchMixin::class.java,
            NativeProduceUnitsAllocationMixin::class.java,
        )
    }

    private fun assertCallbackAt(target: String, methodPrefix: String, callback: String, vararg mixins: Class<*>) {
        AsmRegistry.clear()
        try {
            mixins.forEach(AsmRegistry::register)
            val loader = javaClass.classLoader
            val bytes = loader.getResourceAsStream("$target.class")!!.use { it.readBytes() }
            val node = ClassNode().also { ClassReader(AsmProcessor().transform(target, bytes, loader)).accept(it, 0) }
            val calls = node.methods.filter { it.name.startsWith(methodPrefix) }
                .flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
            assertEquals(1, calls.count { it.name == callback })
        } finally {
            AsmRegistry.clear()
        }
    }
}
