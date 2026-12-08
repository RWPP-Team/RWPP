/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.api.i18n.AoiText
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Reads one file below the game's asset root, or answers null when the file is not there. */
fun interface AssetSource {
    fun read(name: String): ByteArray?
}

/** One file of a map archive, named relative to the asset root. */
class MapAsset(val name: String, val bytes: ByteArray)

/** Reads assets from a directory, which is what a desktop game installation has. */
class DiskAssetSource(root: Path) : AssetSource {
    private val base = root.toAbsolutePath().normalize()

    override fun read(name: String): ByteArray? {
        val path = base.resolve(name).normalize()
        if (!path.startsWith(base) || !Files.isRegularFile(path)) return null
        val size = Files.size(path)
        if (size <= 0 || size > MapArchive.MAX_FILE) return null
        return Files.readAllBytes(path)
    }
}

/**
 * A map together with the tile sets it names, in the form the server hands to a client that lacks it.
 *
 * <p>A client supplies a map from its own assets when it has one. When it does not, the server reads
 * the map and every tile set the map references and sends them as one payload, split into chunks by
 * the transport. Nothing else of the asset tree travels: the tile images come from the client's own
 * installation, which is the part both ends already share.</p>
 */
object MapArchive {
    /** One file of the archive; a map of this size is far beyond anything the game loads. */
    const val MAX_FILE = 8 * 1024 * 1024

    /** The whole archive, which bounds what a single request can cost the server. */
    const val MAX_TOTAL = 16 * 1024 * 1024

    /** A map references only a handful of tile sets; the bound keeps the archive parseable. */
    const val MAX_FILES = 64

    /** Payload bytes per message, so one chunk and its header stay below the plaintext ceiling. */
    const val CHUNK = 48_000

    /** The most chunks a full archive can need. */
    const val MAX_PARTS = (MAX_TOTAL + CHUNK - 1) / CHUNK

    private const val MAGIC = 0x4d415031
    private const val VERSION = 1

    /** A tile set reference, which the game looks up by name rather than by relative path. */
    private val tilesetReference = Regex("<tileset\\b[^>]*?\\bsource\\s*=\\s*\"([^\"]+)\"")

    /** @return the map and every tile set it references, read through [source] */
    fun read(source: AssetSource, map: String): List<MapAsset> {
        requireAssetName(map)
        val main = source.read(map) ?: error(AoiText.text("veil.maparchive.7e081382", map))
        require(main.isNotEmpty() && main.size <= MAX_FILE) { AoiText.text("veil.maparchive.54506bdc") }
        val files = ArrayList<MapAsset>()
        files += MapAsset(map, main)
        val text = String(main, Charsets.UTF_8)
        for (match in tilesetReference.findAll(text)) {
            val reference = match.groupValues[1]
            val candidates = tilesetCandidates(reference)
            if (candidates.any { candidate -> files.any { it.name == candidate } }) continue
            val resolved = candidates.firstNotNullOfOrNull { candidate ->
                source.read(candidate)?.let { candidate to it }
            } ?: error(AoiText.text("veil.maparchive.e4b40b4a", reference))
            val (name, bytes) = resolved
            require(bytes.isNotEmpty() && bytes.size <= MAX_FILE) { AoiText.text("veil.maparchive.54506bdc") }
            files += MapAsset(name, bytes)
            require(files.size <= MAX_FILES) { AoiText.text("veil.maparchive.54506bdc") }
        }
        require(files.sumOf { it.bytes.size } <= MAX_TOTAL) { AoiText.text("veil.maparchive.54506bdc") }
        return files
    }

    /**
     * @return the asset names a tile set reference may denote, in the order the game tries them
     *
     * <p>A reference is not a path relative to the map. The game opens `tilesets/` followed by the
     * reference and, when that name does not exist, retries with only its last three, its last two,
     * and its last path component (see `Map.openAssetWithFallback`). Official maps write
     * `source="terrain/Long Grass.tsx"`, which the first attempt resolves. Maps exported by Tiled
     * itself write `../../tilesets/...`, which the last attempt resolves, because the reference is
     * not rooted where the map lives.</p>
     */
    fun tilesetCandidates(reference: String): List<String> {
        val normal = reference.replace('\\', '/').trim()
        require(normal.isNotEmpty() && !normal.startsWith('/') && ':' !in normal && '\u0000' !in normal) {
            AoiText.text("veil.maparchive.54506bdc")
        }
        val parts = normal.split('/').filter { it.isNotEmpty() }
        val names = LinkedHashSet<String>()
        for (count in listOf(parts.size, 3, 2, 1)) {
            if (count !in 1..parts.size) continue
            collapse(listOf("tilesets") + parts.subList(parts.size - count, parts.size))?.let { names += it }
        }
        require(names.isNotEmpty()) { AoiText.text("veil.maparchive.54506bdc") }
        return names.toList()
    }

    /** @return the joined segments, or null when they try to climb above where they start */
    private fun collapse(segments: List<String>): String? {
        val result = ArrayList<String>()
        for (segment in segments) {
            when (segment) {
                "", "." -> Unit

                ".." -> {
                    if (result.isEmpty()) return null
                    result.removeAt(result.lastIndex)
                }

                else -> result += segment
            }
        }
        return result.takeIf { it.size > 1 }?.joinToString("/")
    }

    fun encode(files: List<MapAsset>): ByteArray {
        require(files.size in 1..MAX_FILES) { AoiText.text("veil.maparchive.54506bdc") }
        require(files.sumOf { it.bytes.size } <= MAX_TOTAL) { AoiText.text("veil.maparchive.54506bdc") }
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(MAGIC)
            out.writeByte(VERSION)
            out.writeShort(files.size)
            for (file in files) {
                requireAssetName(file.name)
                require(file.bytes.isNotEmpty() && file.bytes.size <= MAX_FILE) {
                    AoiText.text("veil.maparchive.54506bdc")
                }
                out.writeUTF(file.name)
                out.writeInt(file.bytes.size)
                out.write(file.bytes)
            }
        }
        return buffer.toByteArray()
    }

    fun decode(payload: ByteArray): List<MapAsset> {
        require(payload.size > 7) { AoiText.text("veil.maparchive.3c871d26") }
        DataInputStream(ByteArrayInputStream(payload)).use { input ->
            require(input.readInt() == MAGIC && input.readUnsignedByte() == VERSION) {
                AoiText.text("veil.maparchive.54506bdc")
            }
            val count = input.readUnsignedShort()
            require(count in 1..MAX_FILES) { AoiText.text("veil.maparchive.54506bdc") }
            var total = 0
            val files = ArrayList<MapAsset>(count)
            repeat(count) {
                val name = input.readUTF()
                requireAssetName(name)
                val length = input.readInt()
                require(length in 1..MAX_FILE && length <= input.available()) {
                    AoiText.text("veil.maparchive.3c871d26")
                }
                total += length
                require(total <= MAX_TOTAL) { AoiText.text("veil.maparchive.54506bdc") }
                files += MapAsset(name, ByteArray(length).also(input::readFully))
            }
            require(input.available() == 0) { AoiText.text("veil.maparchive.3c871d26") }
            return files
        }
    }

    /**
     * Writes an archive into [root] and checks the map against the digest the room announced.
     *
     * <p>A file is written beside its destination first and then moved, so an interrupted transfer
     * leaves either the previous file or none, never half of one.</p>
     *
     * @return the map file below [root]
     */
    fun install(payload: ByteArray, root: Path, map: String, hash: String): Path {
        val files = decode(payload)
        val main = files.firstOrNull { it.name == map } ?: error(AoiText.text("veil.maparchive.e4b40b4a", map))
        require(digest(main.bytes) == hash) { AoiText.text("veil.roomsettings.033800c7", map) }
        val base = root.toAbsolutePath().normalize()
        Files.createDirectories(base)
        for (file in files) {
            val target = base.resolve(file.name).normalize()
            require(target.startsWith(base)) { AoiText.text("veil.maparchive.54506bdc") }
            Files.createDirectories(target.parent)
            val temporary = target.resolveSibling("${target.fileName}.part")
            Files.write(temporary, file.bytes)
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
        }
        return base.resolve(map)
    }

    /** @return the archive's digest in the form the room settings carry */
    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun requireAssetName(name: String) {
        require(
            name.length in 1..512 && (name.startsWith("maps/") || name.startsWith("tilesets/")) &&
                '\\' !in name && ':' !in name && '\u0000' !in name &&
                name.split('/').none { it == ".." || it == "." || it.isEmpty() },
        ) { AoiText.text("veil.maparchive.54506bdc") }
    }
}
