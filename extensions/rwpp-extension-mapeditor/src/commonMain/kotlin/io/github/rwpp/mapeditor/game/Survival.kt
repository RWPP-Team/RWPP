/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/game/survival.ts), Apache License 2.0.
 * Wave lines follow MissionEngine / g.java: `+M:SS label [options] - 3 tank, 2 heavyTank` or `![options]`.
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

data class WaveUnit(val count: Int, val unit: String)

/** Mindustry-style declarative wave spawn rule producing scaled unit counts across waves. */
data class WaveSpawnGroup(
    val unit: String = "tank",
    val beginWave: Int = 1,
    val endWave: Int = 15,
    val spacing: Int = 1,
    val baseAmount: Int = 2,
    val scaling: Float = 1f,
    val maxAmount: Int = 40,
) {
    fun spawnedAt(waveNumber: Int): Int {
        if (waveNumber < beginWave || waveNumber > endWave) return 0
        val step = max(1, spacing)
        if ((waveNumber - beginWave) % step != 0) return 0
        val occurrences = (waveNumber - beginWave) / step
        return (baseAmount + (occurrences * scaling).roundToInt()).coerceIn(0, max(1, maxAmount))
    }
}

data class SurvivalWave(
    val relativeSec: Int?,
    val absoluteSec: Int,
    val label: String,
    val options: List<String>,
    val units: List<WaveUnit>,
    val raw: String = "",
    /** i18n key and argument of the parse error, when the line is invalid. */
    val errorKey: String? = null,
    val errorArg: String = "",
)

enum class TimelineKind { WAVE, SPAWN, LINKED }

data class TimelineEvent(
    val kind: TimelineKind,
    val atSec: Double,
    val repeatSec: Double,
    val title: String,
    val unitsText: String,
    val team: String? = null,
    val objectId: Int? = null,
    val layerIndex: Int? = null,
    val waveIndex: Int? = null,
    val activatedBy: String? = null,
    val x: Double? = null,
    val y: Double? = null,
)

data class SurvivalMapInfo(
    val isSurvival: Boolean,
    val classic: Boolean,
    val wavesText: String,
    val waves: List<SurvivalWave>,
    val mapInfo: TmxObject?,
    val triggersIndex: Int,
    val attackPoints: List<TmxObject>,
    val survivalTeams: List<TmxObject>,
)

object Survival {
    val WAVE_OPTIONS = listOf("lockSpawn", "unlockSpawn", "noTimer", "paused", "win")
    private val waveLine = Regex("""^\+([^ ]*)([^\[\-]*)(?:\[(.*?)])?\s*(-.*)?$""")

    private class WaveError(val key: String, val arg: String) : Exception(key)

    /** Parses `delay` / `warmup` / `repeatDelay` to milliseconds (a.java#b). */
    fun parseTimeMs(raw: String?, fallback: Int = 0): Int {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return fallback
        val (num, mult) = when {
            text.endsWith("ms", true) -> text.dropLast(2) to 1.0
            text.endsWith("s", true) -> text.dropLast(1) to 1000.0
            else -> text to 1.0
        }
        val value = num.trim().toDoubleOrNull() ?: return fallback
        return if (value.isFinite()) (value * mult).roundToInt() else fallback
    }

    fun formatTimeMs(ms: Int): String = when {
        ms <= 0 -> ""
        ms % 1000 == 0 -> "${ms / 1000}s"
        else -> "${ms}ms"
    }

    fun formatClock(sec: Double): String {
        val total = max(0, sec.roundToInt())
        val minutes = total / 60
        val rem = total % 60
        return "$minutes:${rem.toString().padStart(2, '0')}"
    }

    fun formatRelativeTime(sec: Int): String {
        val total = max(0, sec)
        if (total < 60) return total.toString()
        val minutes = total / 60
        val rem = total % 60
        return "$minutes:${rem.toString().padStart(2, '0')}"
    }

    fun parseWaveTime(token: String): Int {
        val text = token.trim()
        if (text.isEmpty()) return 0
        val parts = text.split(':')
        return when (parts.size) {
            1 -> parts[0].toIntOrNull() ?: throw WaveError("mapeditor.wave.time", token)
            2 -> {
                val minutes = parts[0].toIntOrNull() ?: throw WaveError("mapeditor.wave.time", token)
                val seconds = parts[1].toIntOrNull() ?: throw WaveError("mapeditor.wave.time", token)
                minutes * 60 + seconds
            }
            else -> throw WaveError("mapeditor.wave.time", token)
        }
    }

    private fun parseOptions(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',').mapNotNull { part ->
            val key = part.substringBefore(':').trim()
            if (key.isEmpty()) return@mapNotNull null
            WAVE_OPTIONS.firstOrNull { it.equals(key, true) } ?: throw WaveError("mapeditor.wave.option", key)
        }
    }

    fun parseWaveUnits(part: String?): List<WaveUnit> {
        if (part == null) return emptyList()
        val text = part.trim().removePrefix("-").trim()
        if (text.isEmpty()) return emptyList()
        return text.split(',').mapNotNull { piece ->
            val item = piece.trim()
            if (item.isEmpty()) return@mapNotNull null
            val space = item.indexOf(' ')
            if (space < 0) throw WaveError("mapeditor.wave.unitFormat", item)
            val count = item.substring(0, space).trim().toIntOrNull()
            val unit = item.substring(space + 1).trim()
            if (count == null || unit.isEmpty()) throw WaveError("mapeditor.wave.unitFormat", item)
            WaveUnit(count, unit)
        }
    }

    fun formatWaveUnits(units: List<WaveUnit>): String = units.joinToString(", ") { "${it.count} ${it.unit}" }

    fun parse(text: String?): List<SurvivalWave> {
        if (text.isNullOrEmpty()) return emptyList()
        val waves = ArrayList<SurvivalWave>()
        var absolute = 0
        for (line in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val raw = line.trim()
            if (raw.isEmpty()) continue
            try {
                when {
                    raw.startsWith("+") -> {
                        val match = waveLine.find(raw) ?: throw WaveError("mapeditor.wave.line", raw)
                        val relative = parseWaveTime(match.groupValues[1])
                        absolute += relative
                        waves += SurvivalWave(
                            relative, absolute, match.groupValues[2].trim(),
                            parseOptions(match.groups[3]?.value), parseWaveUnits(match.groups[4]?.value), raw,
                        )
                    }
                    raw.startsWith("!") -> {
                        var options = raw.substring(1).trim()
                        if (options.startsWith("[") && options.endsWith("]")) options = options.substring(1, options.length - 1)
                        waves += SurvivalWave(null, absolute, "", parseOptions(options), emptyList(), raw)
                    }
                    else -> throw WaveError("mapeditor.wave.prefix", raw)
                }
            } catch (error: WaveError) {
                waves += SurvivalWave(null, absolute, "", emptyList(), emptyList(), raw, error.key, error.arg)
            }
        }
        return waves
    }

    fun serialize(waves: List<SurvivalWave>): String = waves.joinToString("\n") { wave ->
        if (wave.errorKey != null && wave.raw.isNotEmpty()) return@joinToString wave.raw
        if (wave.relativeSec == null) {
            val opt = wave.options.joinToString(",")
            return@joinToString if (opt.isNotEmpty()) "![$opt]" else "!"
        }
        val time = formatRelativeTime(wave.relativeSec)
        val label = if (wave.label.isNotBlank()) " ${wave.label.trim()}" else ""
        val opt = if (wave.options.isNotEmpty()) " [${wave.options.joinToString(",")}]" else ""
        val units = if (wave.units.isNotEmpty()) " - ${formatWaveUnits(wave.units)}" else ""
        "+$time$label$opt$units"
    }

    fun mapInfo(map: TmxMap?): SurvivalMapInfo {
        if (map == null) return SurvivalMapInfo(false, false, "", emptyList(), null, -1, emptyList(), emptyList())
        var triggersIndex = map.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("triggers", true) }
        if (triggersIndex < 0) {
            triggersIndex = map.layers.indexOfFirst { item -> item is TmxObjectGroup && item.objects.any { it.name == "map_info" } }
        }
        if (triggersIndex < 0) return SurvivalMapInfo(false, false, "", emptyList(), null, -1, emptyList(), emptyList())
        val group = map.layers[triggersIndex] as TmxObjectGroup
        val infoObj = group.objects.firstOrNull { it.name == "map_info" }
        val isSurvival = infoObj?.properties?.get("type").equals("survival", true)
        val classic = infoObj?.properties?.get("survivalWavesClassic").equals("true", true)
        val wavesText = infoObj?.properties?.get("survivalWaves").orEmpty()
        val attackPoints = group.objects.filter { it.name.equals("attack_point", true) }
        val teams = group.objects.filter { it.type == "team_info" && it.properties["ai"].equals("survival", true) }
        return SurvivalMapInfo(isSurvival, classic, wavesText, parse(wavesText), infoObj, triggersIndex, attackPoints, teams)
    }

    fun unitAddFirstAtSec(properties: Map<String, String>): Double? {
        if (!properties["activatedBy"].isNullOrBlank() || !properties["whenActivatedIds"].isNullOrBlank()) return null
        val delayMs = parseTimeMs(properties["delay"], 0)
        val warmupMs = parseTimeMs(properties["warmup"], 0)
        val hasDelay = !properties["delay"].isNullOrBlank()
        return if (hasDelay) (delayMs + warmupMs) / 1000.0 else warmupMs / 1000.0
    }

    fun collectTimeline(map: TmxMap?): List<TimelineEvent> {
        if (map == null) return emptyList()
        val info = mapInfo(map)
        val events = ArrayList<TimelineEvent>()
        info.waves.forEachIndexed { index, wave ->
            if (wave.errorKey != null) {
                events += TimelineEvent(TimelineKind.WAVE, wave.absoluteSec.toDouble(), 0.0, "#${index + 1}", wave.raw, waveIndex = index)
            } else {
                val unitsText = formatWaveUnits(wave.units).ifEmpty {
                    if (wave.options.isNotEmpty()) "[${wave.options.joinToString(",")}]" else ""
                }
                events += TimelineEvent(TimelineKind.WAVE, wave.absoluteSec.toDouble(), 0.0, wave.label.ifBlank { "#${index + 1}" }, unitsText, waveIndex = index)
            }
        }
        map.layers.forEachIndexed { layerIndex, item ->
            val group = item as? TmxObjectGroup ?: return@forEachIndexed
            for (obj in group.objects) {
                if (obj.type != "unitAdd") continue
                val unitsText = SpawnUnits.brief(obj.properties["spawnUnits"])
                val team = obj.properties["team"]
                val activatedBy = obj.properties["activatedBy"]?.takeIf { it.isNotBlank() }
                    ?: obj.properties["whenActivatedIds"]?.takeIf { it.isNotBlank() }
                val first = unitAddFirstAtSec(obj.properties)
                val repeatSec = parseTimeMs(obj.properties["repeatDelay"], 0) / 1000.0
                val title = obj.name.ifBlank { "unitAdd #${obj.id}" }
                events += TimelineEvent(
                    kind = if (first == null) TimelineKind.LINKED else TimelineKind.SPAWN,
                    atSec = first ?: 0.0,
                    repeatSec = repeatSec,
                    title = title,
                    unitsText = unitsText,
                    team = team,
                    objectId = obj.id,
                    layerIndex = layerIndex,
                    activatedBy = activatedBy,
                    x = obj.x,
                    y = obj.y,
                )
            }
        }
        events.sortWith(compareBy<TimelineEvent>({ it.kind == TimelineKind.LINKED }, { it.atSec }, { it.objectId ?: 0 }))
        return events
    }

    fun timelineDurationSec(events: List<TimelineEvent>, waves: List<SurvivalWave>): Int {
        var maxSec = 0.0
        for (wave in waves) maxSec = max(maxSec, wave.absoluteSec.toDouble())
        for (event in events) {
            if (event.kind == TimelineKind.LINKED) continue
            maxSec = max(maxSec, event.atSec)
            if (event.repeatSec > 0.0) maxSec = max(maxSec, event.atSec + event.repeatSec * 3.0)
        }
        return if (maxSec <= 0.0) 120 else ceil(maxSec * 1.1 + 30.0).toInt()
    }

    fun defaultWavesText(): String = listOf(
        "+0:30 Prepare",
        "+1:30 Wave 1 - 4 tank, 2 helicopter",
        "+2:00 Wave 2 - 3 heavyTank, 2 helicopter",
        "+2:00 Wave 3 - 2 megaTank, 1 gunShip",
        "+0:30 Victory",
    ).joinToString("\n")

    /** Generates a full [SurvivalWave] sequence from Mindustry-style [WaveSpawnGroup] rules. */
    fun generateFromGroups(
        groups: List<WaveSpawnGroup>,
        totalWaves: Int,
        intervalSec: Int,
        warmupSec: Int = 30,
    ): List<SurvivalWave> {
        val count = totalWaves.coerceIn(1, 200)
        val stepSec = intervalSec.coerceIn(5, 3600)
        val prepSec = warmupSec.coerceIn(0, 3600)
        val result = ArrayList<SurvivalWave>(count + 1)
        var absSec = 0
        if (prepSec > 0) {
            absSec += prepSec
            result += SurvivalWave(prepSec, absSec, "Prepare", emptyList(), emptyList())
        }
        for (waveNum in 1..count) {
            absSec += stepSec
            val merged = LinkedHashMap<String, Int>()
            for (g in groups) {
                val n = g.spawnedAt(waveNum)
                if (n > 0 && g.unit.isNotBlank()) {
                    merged[g.unit] = (merged[g.unit] ?: 0) + n
                }
            }
            val units = merged.entries.map { (unit, n) -> WaveUnit(n, unit) }
            result += SurvivalWave(stepSec, absSec, "Wave $waveNum", emptyList(), units)
        }
        return result
    }

    /** Merges generated wave units into existing waves by wave number, appending extra waves as needed. */
    fun mergeGeneratedWaves(existing: List<SurvivalWave>, generated: List<SurvivalWave>): List<SurvivalWave> {
        val out = existing.toMutableList()
        val timedIndices = out.indices.filter { out[it].relativeSec != null && out[it].units.isNotEmpty() }
        val genTimed = generated.filter { it.relativeSec != null && it.units.isNotEmpty() }
        for ((i, gen) in genTimed.withIndex()) {
            if (i < timedIndices.size) {
                val idx = timedIndices[i]
                val cur = out[idx]
                val merged = LinkedHashMap<String, Int>()
                cur.units.forEach { merged[it.unit] = (merged[it.unit] ?: 0) + it.count }
                gen.units.forEach { merged[it.unit] = (merged[it.unit] ?: 0) + it.count }
                out[idx] = cur.copy(units = merged.entries.map { WaveUnit(it.value, it.key) }, errorKey = null)
            } else {
                val prevAbs = out.lastOrNull()?.absoluteSec ?: 0
                val rel = gen.relativeSec ?: 60
                out += gen.copy(absoluteSec = prevAbs + rel)
            }
        }
        return out
    }
}
