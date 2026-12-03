package io.github.rwpp.api.aoi.core

import java.io.ByteArrayOutputStream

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
