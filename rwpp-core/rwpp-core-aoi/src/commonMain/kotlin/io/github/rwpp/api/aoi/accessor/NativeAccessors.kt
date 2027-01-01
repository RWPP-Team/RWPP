/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("ktlint:standard:filename", "UNUSED_PARAMETER", "REDUNDANT_NULLABLE")

package io.github.rwpp.api.aoi.accessor

// Direct field access to native members that are private, protected or package-private.
// ASM-Framework generates each accessor as a public synthetic method on the target class, and
// @AddInterface attaches the matching interface to it, so callers cast once and then use an
// ordinary virtual call instead of a reflective Field.get. Every accessor declares its return
// type explicitly: the generated descriptor has to match the native field exactly.

import android.graphics.PointF
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.actions.ActionId
import com.corrodinggames.rts.game.units.af
import com.corrodinggames.rts.game.units.buildings.FactoryBuildQueue
import com.corrodinggames.rts.gameFramework.path.Path
import com.corrodinggames.rts.gameFramework.utility.FastArrayList
import io.github.rwpp.api.game.rules.NativeDiplomacyRules
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

/** Unreachable body: ASM-Framework replaces every annotated method with a real field access. */
internal fun generated(): Nothing = throw UnsupportedOperationException("Replaced by ASM-Framework")

/** Native route state of one unit. */
interface OrderableUnitPathAccess {
    fun roomSetPathCooldown(value: Float)
    fun veilPendingPath(): Path?
    fun veilSetPendingPath(value: Path?)
    fun veilPathNodes(): Array<af>?
    fun veilActivePathCount(): Int
    fun veilSetActivePathCount(value: Int)
    fun veilPathNodeTotal(): Int
    fun veilSetPathNodeTotal(value: Int)
    fun veilPathTruncated(): Boolean
    fun veilSetPathTruncated(value: Boolean)
    fun veilPathRetryCount(): Byte
    fun veilSetPathRetryCount(value: Byte)
    fun mapMoveActive(): Boolean
    fun mapMoveX(): Float
    fun mapMoveY(): Float
    fun setMapMoveX(value: Float)
    fun setMapMoveY(value: Float)
    fun setMapMoveDirect(value: Boolean)
    fun setMapMoveClearance(value: Int)
}

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/OrderableUnitPathAccess"])
object OrderableUnitPathAccessor : OrderableUnitPathAccess {
    @Accessor("pathRequestCooldown")
    override fun roomSetPathCooldown(value: Float) { generated() }

    @Accessor("pendingPath")
    override fun veilPendingPath(): Path? = generated()

    @Accessor("pendingPath")
    override fun veilSetPendingPath(value: Path?) {
        generated()
    }

    @Accessor("pathNodes")
    override fun veilPathNodes(): Array<af>? = generated()

    @Accessor("activePathCount")
    override fun veilActivePathCount(): Int = generated()

    @Accessor("activePathCount")
    override fun veilSetActivePathCount(value: Int) {
        generated()
    }

    @Accessor("pathNodeTotal")
    override fun veilPathNodeTotal(): Int = generated()

    @Accessor("pathNodeTotal")
    override fun veilSetPathNodeTotal(value: Int) {
        generated()
    }

    @Accessor("pathTruncated")
    override fun veilPathTruncated(): Boolean = generated()

    @Accessor("pathTruncated")
    override fun veilSetPathTruncated(value: Boolean) {
        generated()
    }

    @Accessor("pathRetryCount")
    override fun veilPathRetryCount(): Byte = generated()

    @Accessor("pathRetryCount")
    override fun veilSetPathRetryCount(value: Byte) {
        generated()
    }

    @Accessor("hasMoveTarget")
    override fun mapMoveActive(): Boolean = generated()

    @Accessor("moveTargetX")
    override fun mapMoveX(): Float = generated()

    @Accessor("moveTargetY")
    override fun mapMoveY(): Float = generated()

    @Accessor("moveTargetX")
    override fun setMapMoveX(value: Float) { generated() }

    @Accessor("moveTargetY")
    override fun setMapMoveY(value: Float) { generated() }

    @Accessor("directMoveRequested")
    override fun setMapMoveDirect(value: Boolean) { generated() }

    @Accessor("moveTargetClearance")
    override fun setMapMoveClearance(value: Int) { generated() }

    @JvmStatic
    @AsmInject(
        method = "getPlacementError(ZLcom/corrodinggames/rts/game/Team;)Ljava/lang/String;",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun blockTerritoryPlacement(info: CallbackInfo, receiver: Any, immediate: Boolean, player: Any?) {
        val rules = io.github.rwpp.api.game.rules.AreaRestrictions
        val candidate = receiver as OrderableUnit
        val viewer = (player as? Team)?.teamId ?: candidate.team?.teamId ?: return
        if (rules.blocksNativePlacement(candidate, viewer)) info.setReturnValue("{0}")
    }
}

/** Unit scope and rally target carried by one native command. */
interface CommandScopeAccess {
    fun veilUnits(): FastArrayList?
    fun veilUnitIdsPending(): FastArrayList?
    fun veilCachedPaths(): FastArrayList?
    fun veilFactoryRallyPoint(): PointF?
}

@AsmMixin("com/corrodinggames/rts/gameFramework/CommandControllerCommand")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/CommandScopeAccess"])
object CommandScopeAccessor : CommandScopeAccess {
    @Accessor("units")
    override fun veilUnits(): FastArrayList? = generated()

    @Accessor("unitIdsPending")
    override fun veilUnitIdsPending(): FastArrayList? = generated()

    @Accessor("cachedPaths")
    override fun veilCachedPaths(): FastArrayList? = generated()

    @Accessor("factoryRallyPoint")
    override fun veilFactoryRallyPoint(): PointF? = generated()
}

/** Solver ownership of one asynchronous query. The native getNodes resolves the live game engine
 * on every call, so the raw result field is read here instead. */
interface PathAccess {
    fun veilCancelRequested(): Boolean
    fun veilSetCancelRequested(value: Boolean)
    fun veilNodes(): java.util.LinkedList<*>?
}

@AsmMixin("com/corrodinggames/rts/gameFramework/path/Path")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/PathAccess"])
object PathAccessor : PathAccess {
    @Accessor("cancelRequested")
    override fun veilCancelRequested(): Boolean = generated()

    @Accessor("cancelRequested")
    override fun veilSetCancelRequested(value: Boolean) {
        generated()
    }

    @Accessor("nodes")
    override fun veilNodes(): java.util.LinkedList<*>? = generated()
}

// Older desktop loaders can load Path during mixin discovery. Resolve these fields once in
// that case so both authority and prediction can keep the same asynchronous path semantics.
private val rawPathNodes by lazy { Path::class.java.getDeclaredField("nodes").apply { isAccessible = true } }
private val rawPathCancel by lazy { Path::class.java.getDeclaredField("cancelRequested").apply { isAccessible = true } }

internal fun Path.hasSolvedNodes(): Boolean {
    val access = this as? PathAccess
    return if (access != null) access.veilNodes() != null else rawPathNodes.get(this) != null
}

internal fun Path.cancelSolverQuery() {
    val access = this as? PathAccess
    if (access != null) access.veilSetCancelRequested(true) else rawPathCancel.setBoolean(this, true)
}

/** Query queues of the native path engine. Both are raw in native code; the element type is a
 * Kotlin-side view only and does not change the generated descriptor. */
interface PathEngineAccess {
    fun veilActivePaths(): java.util.LinkedList<Path>
    fun veilQueuedPaths(): java.util.LinkedList<Path>
    fun veilQueuedPathsLock(): Any
}

@AsmMixin("com/corrodinggames/rts/gameFramework/path/PathEngine")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/PathEngineAccess"])
object PathEngineAccessor : PathEngineAccess {
    @Accessor("activePaths")
    override fun veilActivePaths(): java.util.LinkedList<Path> = generated()

    @Accessor("queuedPaths")
    override fun veilQueuedPaths(): java.util.LinkedList<Path> = generated()

    @Accessor("queuedPathsLock")
    override fun veilQueuedPathsLock(): Any = generated()
}

/** Backing array of the native unit list, replaced while scoped collision work runs. */
interface UnitListAccess {
    fun veilItems(): Array<Unit>
    fun veilSetItems(value: Array<Unit>)
    fun veilSize(): Int
    fun veilSetSize(value: Int)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/utility/UnitList")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/UnitListAccess"])
object UnitListAccessor : UnitListAccess {
    @Accessor("items")
    override fun veilItems(): Array<Unit> = generated()

    @Accessor("items")
    override fun veilSetItems(value: Array<Unit>) {
        generated()
    }

    @Accessor("size")
    override fun veilSize(): Int = generated()

    @Accessor("size")
    override fun veilSetSize(value: Int) {
        generated()
    }
}

/** Build queue of a factory, used by the continuity fingerprint. */
interface FactoryAccess {
    fun veilBuildQueue(): FactoryBuildQueue?
}

@AsmMixin("com/corrodinggames/rts/game/units/buildings/Factory")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/FactoryAccess"])
object FactoryAccessor : FactoryAccess {
    @Accessor("buildQueue")
    override fun veilBuildQueue(): FactoryBuildQueue? = generated()
}

/** Action carried by a waypoint, used by the continuity fingerprint. */
interface WaypointAccess {
    fun veilActionId(): ActionId?
}

@AsmMixin("com/corrodinggames/rts/game/units/Waypoint")
@AddInterface(interfaces = ["io/github/rwpp/api/aoi/accessor/WaypointAccess"])
object WaypointAccessor : WaypointAccess {
    @Accessor("actionId")
    override fun veilActionId(): ActionId? = generated()

}
