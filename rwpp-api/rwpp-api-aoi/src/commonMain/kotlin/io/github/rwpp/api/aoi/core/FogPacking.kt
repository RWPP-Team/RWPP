/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.aoi.core

import java.io.ByteArrayOutputStream

/** Return null when sending the original slice costs fewer or equal bytes. */
fun interface FogCompressor {
    fun compress(cells: ByteArray, offset: Int, length: Int): ByteArray?
}

/** Independent RLE blocks; decoding is bounded by the already validated cell count. */
object FogPacking {
    fun pack(cells: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var at = 0
        while (at < cells.size) {
            var end = at + 1
            while (end < cells.size && end - at < 65535 && cells[end] == cells[at]) end++
            val length = end - at
            out.write(length ushr 8)
            out.write(length and 255)
            out.write(cells[at].toInt())
            at = end
        }
        return out.toByteArray()
    }
    fun unpack(bytes: ByteArray, size: Int): ByteArray {
        require(size in 1..48_000 && bytes.size % 3 == 0)
        val cells = ByteArray(size)
        var at = 0
        for (i in bytes.indices step 3) {
            val count = ((bytes[i].toInt() and 255) shl 8) or (bytes[i + 1].toInt() and 255)
            require(count > 0 && bytes[i + 2] in 0..10 && at + count <= size)
            cells.fill(bytes[i + 2], at, at + count)
            at += count
        }
        require(at == size)
        return cells
    }
}
