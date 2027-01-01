package io.github.rwpp.api.mixin.event

import com.corrodinggames.rts.game.units.land.Tank
import com.corrodinggames.rts.gameFramework.utility.FastArrayList
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import kotlin.test.Test
import kotlin.test.assertSame
import sun.misc.Unsafe

class TriggerMoveDeterminismTest {
    @Test
    fun vanillaRetainsTriggerOrderAndExclusiveUsesStableIds() {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
        fun tank(id: Long) = (unsafe.allocateInstance(Tank::class.java) as Tank).also { it.id = id }
        val first = tank(9)
        val second = tank(2)
        val third = tank(2)
        val units = FastArrayList().apply { add(first); add(second); add(third) }
        val command = object : NativeTriggerCommandAccess {
            override fun rwppTriggerUnits() = units
        }
        val previous = RwppRoomProtocol.movementOptions
        try {
            RwppRoomProtocol.movementOptions = RwppRoomOptions()
            TriggerMoveDeterminismMixin.orderTriggerUnits(command)
            assertSame(first, units.items()[0])
            assertSame(second, units.items()[1])
            assertSame(third, units.items()[2])
            RwppRoomProtocol.movementOptions = RwppRoomOptions(exclusive = true)
            TriggerMoveDeterminismMixin.orderTriggerUnits(command)
            assertSame(second, units.items()[0])
            assertSame(third, units.items()[1])
            assertSame(first, units.items()[2])
        } finally {
            RwppRoomProtocol.movementOptions = previous
        }
    }
}
