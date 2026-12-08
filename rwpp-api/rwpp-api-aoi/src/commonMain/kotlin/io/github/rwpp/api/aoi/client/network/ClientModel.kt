/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.client.network

import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.aoi.core.ReplicaFog
import io.github.rwpp.api.aoi.core.ReplicaPlayer
import io.github.rwpp.api.aoi.core.ReplicaUnit

/** Immutable, complete authoritative projection. No partial frame is exposed to a game thread. */
data class ClientSnapshot(
    val generation: Long,
    val tick: Long,
    val entities: Map<Int, ReplicaUnit>,
    val player: ReplicaPlayer? = null,
    val fog: ReplicaFog? = null,
    val entityTicks: Map<Int, Long> = emptyMap(),
    /** True when the server explicitly cleared the local fog grid; null fog alone is not a clear. */
    val fogCleared: Boolean = false,
)

/** A reliable simulation frame and the membership/baseline committed before its wire marker. */
data class GroupDelivery(
    val frame: io.github.rwpp.api.aoi.core.GroupTick,
    val snapshot: ClientSnapshot,
    val checkpoint: io.github.rwpp.api.aoi.core.NativeStateFrame? = null,
    val playerId: Int = -1,
    val reset: Boolean = false,
    /** A complete projection was assembled after this reset marker and before this group frame. */
    val completeProjection: Boolean = false,
)

data class CommandIntent @JvmOverloads constructor(
    val kind: CommandKind,
    val unitHandles: List<Int>,
    val x: Float = 0f,
    val y: Float = 0f,
    val targetHandle: Int? = null,
    val actionId: String? = null,
    val queued: Boolean = false,
    val cancel: Boolean = false,
    val attackMode: Int? = null,
    val finishNonBuild: Boolean = false,
    val cancelDuplicate: Boolean = false,
)
data class CommandSubmission(val sequence: Long, val executeTick: Long)
