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
