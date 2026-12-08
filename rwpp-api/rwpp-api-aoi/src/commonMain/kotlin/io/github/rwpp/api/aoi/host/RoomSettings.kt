/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.host

import io.github.rwpp.api.aoi.api.i18n.AoiText
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** Immutable native room settings negotiated by the server during public joining. */
data class RoomSettings(
    val map: String,
    val mapHash: String,
    val players: Int = 10,
    val port: Int = 5123,
    val tickHz: Int = 60,
    val unitCap: Int = 200,
    val startingCredits: Int = 4000,
    val startingUnits: Int = 1,
    val seed: Int = 1,
    val allies: List<Int> = List(players) { it % 2 },
    val updateHz: Int = 15,
    val bandwidthKiB: Int = 128,
    val predictionMillis: Int = 250,
    val localSimulation: Boolean = true,
    val clientFogDisabled: Boolean = false,
    val aiDifficulty: Int = 0,
    /** Native multiplayer income choices exposed by the original battleroom UI. */
    val incomeMultiplier: Float = 1.0f,
    val noNukes: Boolean = false,
    val sharedControl: Boolean = false,
    /** 0 = no fog, 1 = basic fog, 2 = line of sight. */
    val fogMode: Int = 2,
    val revealedMap: Boolean = false,
) {
    init {
        require(
            map.length in 1..512 && map.startsWith("maps/") && '\\' !in map && ':' !in map &&
                map.split('/').none { it == ".." || it.isEmpty() },
        ) { AoiText.text("veil.roomsettings.b4e0fa2e") }
        require(mapHash.matches(Regex("[0-9a-f]{64}"))) { AoiText.text("veil.roomsettings.7c05e481") }
        require(players in 2..100 && port in 1..65535 && tickHz in 20..120)
        require(unitCap in 50..5000 && startingCredits in NATIVE_STARTING_CREDITS && startingUnits in 1..4 && seed > 0)
        require(allies.size == players && allies.all { it in 0 until players })
        require(aiDifficulty in -2..3)
        require(incomeMultiplier in NATIVE_INCOME_MULTIPLIERS)
        require(fogMode in 0..2)
        require(updateHz in 1..tickHz && bandwidthKiB in 16..4096 && predictionMillis in 50..500)
    }
    val maxVisibleEntities: Int get() = (players * unitCap + 4096).coerceAtMost(100_000)
    fun sameSimulation(other: RoomSettings): Boolean = copy(clientFogDisabled = other.clientFogDisabled) == other
    fun mapFile(assets: Path): Path {
        val root = assets.toAbsolutePath().normalize()
        val source = root.resolve(map).normalize()
        require(source.startsWith(root) && Files.isRegularFile(source)) {
            AoiText.text("veil.roomsettings.00f01357", map)
        }
        require(hash(source) == mapHash) { AoiText.text("veil.roomsettings.033800c7", map) }
        return source
    }
    companion object {
        val NATIVE_STARTING_CREDITS = listOf(4000, 0, 1000, 2000, 5000, 10000, 50000, 100000, 200000)
        val NATIVE_INCOME_MULTIPLIERS = listOf(1.0f, 1.5f, 2.0f, 2.5f)

        fun hash(path: Path): String {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { input ->
                val bytes = ByteArray(8192)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    digest.update(bytes, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
