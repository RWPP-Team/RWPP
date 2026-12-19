/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api.mixin.game

import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.gameFramework.utility.FastArrayList
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.Redirect
import kim.der.relaycn.asm.api.annotation.WrapMethod
import kim.der.relaycn.asm.api.annotation.WrapOperation

@AsmMixin("com/corrodinggames/rts/game/units/Unit")
object NativeInitialTurretAllocationMixin {
    @WrapOperation(
        method = "<init>(Z)V",
        at = At(InjectionPoint.INVOKE, target = "com/corrodinggames/rts/game/units/Unit.initTurret()V"),
        require = 1,
        allow = 1,
    )
    fun initializeBuiltInTurrets(unit: Any, original: Operation<Unit>) {
        // CustomUnit.applyMetadata initializes the final turret array after loading its definition.
        if (unit.javaClass != CustomUnit::class.java) original.call(unit)
    }
}

/** Reuses the temporary list used by the native produceUnits outcome. Nested actions get their own list. */
internal class SpawnedUnitScratch {
    private var active: FastArrayList? = null
    private var cached: FastArrayList? = null

    internal inline fun <T> use(block: () -> T): T {
        val parent = active
        active = null
        try {
            return block()
        } finally {
            val used = active
            active = parent
            if (used != null && used.items().size <= 64) {
                used.clear()
                cached = used
            }
        }
    }

    fun obtain(): FastArrayList {
        val list = cached ?: FastArrayList()
        cached = null
        active = list
        return list
    }
}

private const val PRODUCE_UNITS = "com/corrodinggames/rts/game/units/custom/actions/outcomes/ProduceUnits"
private const val APPLY_PRODUCTION = "apply(Lcom/corrodinggames/rts/game/units/custom/CustomUnit;" +
    "Lcom/corrodinggames/rts/game/units/actions/SpecialAction;Landroid/graphics/PointF;" +
    "Lcom/corrodinggames/rts/game/units/Unit;I)Z"

@AsmMixin(PRODUCE_UNITS)
object NativeProduceUnitsScratchMixin {
    private val scratch = ThreadLocal.withInitial(::SpawnedUnitScratch)

    @WrapMethod(method = APPLY_PRODUCTION, require = 1)
    fun scopedProduce(unit: Any, action: Any?, point: Any?, target: Any?, depth: Int, original: Operation<Boolean>): Boolean =
        scratch.get().use { original.call(unit, action, point, target, depth) }

    internal fun obtain(): FastArrayList = scratch.get().obtain()
}

// Replace the constructor before the scope mixin moves the native body into its wrapper.
@AsmMixin(PRODUCE_UNITS, priority = 1100)
object NativeProduceUnitsAllocationMixin {
    @JvmStatic
    @Redirect(
        method = APPLY_PRODUCTION,
        target = "com/corrodinggames/rts/gameFramework/utility/FastArrayList",
        at = At(InjectionPoint.NEW, target = "com/corrodinggames/rts/gameFramework/utility/FastArrayList"),
        require = 1,
        allow = 1,
    )
    fun obtainSpawnList(): FastArrayList = NativeProduceUnitsScratchMixin.obtain()
}
