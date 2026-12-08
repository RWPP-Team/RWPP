/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.aoi.core

/** Complete per-player fog updates only; cells are laid out x * height + y. */
class FogAssembler {
    private var first: FogPart? = null
    private var next = 0
    private var size = 0
    private var data = byteArrayOf()
    var tick = -1L
        private set

    fun accept(part: FogPart): ReplicaFog? {
        require(part.tick >= 0 && part.team >= 0 && part.count in 1..21 && part.index in 0 until part.count)
        require(part.width > 0 && part.height > 0 && part.width.toLong() * part.height <= 1_000_000)
        require(part.cells.isNotEmpty() && part.cells.size <= 48_000 && part.cells.all { it in 0..10 })
        if (part.index == 0) {
            require(first == null && part.tick >= tick)
            first = part
            next = 0
            size = 0
            data = ByteArray(part.width * part.height)
        }
        val header = requireNotNull(first)
        require(
            part.index == next && part.tick == header.tick && part.team == header.team &&
                part.width == header.width && part.height == header.height && part.count == header.count &&
                size + part.cells.size <= data.size,
        )
        part.cells.copyInto(data, size)
        size += part.cells.size
        next++
        if (next == part.count) {
            require(size == data.size)
            tick = part.tick
            first = null
            return ReplicaFog(part.team, part.width, part.height, data)
        }
        return null
    }
}
