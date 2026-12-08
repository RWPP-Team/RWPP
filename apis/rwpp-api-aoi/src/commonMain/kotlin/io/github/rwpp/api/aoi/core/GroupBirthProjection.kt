/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

/** Follows only authorized native ancestry; a global parent (0) never authorizes its siblings. */
object GroupBirthProjection {
    fun filter(
        births: List<GroupBirth>,
        admitted: Set<Long>,
        authorizedParents: Set<Long> = emptySet(),
    ): List<GroupBirth> {
        val known = (admitted + authorizedParents).toMutableSet().apply { remove(0L) }
        return births.filter { birth ->
            (birth.parentId in known || birth.simulationId in admitted).also { accepted ->
                if (accepted) known.add(birth.simulationId)
            }
        }
    }
}
