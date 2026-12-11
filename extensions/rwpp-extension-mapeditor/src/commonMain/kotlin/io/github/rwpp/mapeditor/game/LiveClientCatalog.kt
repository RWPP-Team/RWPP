/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.game

import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.sandbox.SandboxEditors
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.hud.IUserInterface
import org.koin.mp.KoinPlatformTools

/** One unit type available to place on the map (built-in or active custom mod unit). */
data class ClientUnitEntry(
    val internalName: String,
    val displayName: String,
    val category: String,
    val isCustom: Boolean,
    val isBuilding: Boolean,
    val price: Int = 0,
    val maxHp: Float? = null,
    val maxShield: Float? = null,
    val armour: Float? = null,
    val moveSpeed: Float? = null,
    val maxAttackRange: Float? = null,
    val sightRange: Int? = null,
    val attachmentSlots: Int = 0,
    val techLevel: Int = 1,
    val description: String = "",
)

/** Official Rusted Warfare team color swatch for quick team chips. */
data class TeamSwatch(val value: String, val shortLabel: String, val colorArgb: Long)

val CLIENT_TEAM_SWATCHES: List<TeamSwatch> = listOf(
    TeamSwatch("0", "0", 0xFF00D65A),
    TeamSwatch("1", "1", 0xFFE83A3A),
    TeamSwatch("2", "2", 0xFF3385FF),
    TeamSwatch("3", "3", 0xFFF2D03B),
    TeamSwatch("4", "4", 0xFF32D4E0),
    TeamSwatch("5", "5", 0xFFB85CFF),
    TeamSwatch("6", "6", 0xFFFF8C2B),
    TeamSwatch("7", "7", 0xFFFF6EB4),
    TeamSwatch("8", "8", 0xFFDDE3EC),
    TeamSwatch("9", "9", 0xFF6B7785),
    TeamSwatch("-1", "N", 0xFF8C96A0),
    TeamSwatch("none", "-", 0xFF565E68),
)

val LIVE_UNIT_CATEGORIES = listOf("all", "custom", "building", "land", "sea", "air", "experimental", "other")

/**
 * Loads the real live unit catalog from the running RWPP client (built-in + active MOD custom
 * units with real localized names, prices, and stats), falling back cleanly to [BUILTIN_UNITS]
 * when invoked outside a live game engine (e.g. unit tests).
 */
object LiveClientCatalog {
    fun resolveGame(): Game? = runCatching {
        KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<Game>()
    }.getOrNull()

    fun resolveUi(): IUserInterface? = runCatching {
        KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<IUserInterface>()
    }.getOrNull()

    suspend fun loadUnits(): List<ClientUnitEntry> {
        val builtinByName = BUILTIN_UNITS.associateBy { it.name.lowercase() }
        val result = LinkedHashMap<String, ClientUnitEntry>()

        // 1. Query SandboxEditor first when registered (authoritative loaded built-in + mod list).
        val sandboxTypes = runCatching { SandboxEditors.current?.listUnitTypes() }.getOrNull().orEmpty()
        val liveTypesByName = collectRawUnitTypes()

        for (info in sandboxTypes) {
            val key = info.internalName.lowercase()
            val raw = liveTypesByName[key]
            val builtin = builtinByName[key]
            val category = when {
                info.isCustom -> "custom"
                builtin != null -> builtin.category
                info.isBuilding -> "building"
                else -> "other"
            }
            result[key] = buildEntry(
                internalName = info.internalName,
                displayName = info.displayName.ifBlank { localizedFallback(info.internalName) },
                category = category,
                isCustom = info.isCustom,
                isBuilding = info.isBuilding,
                price = info.price,
                raw = raw,
            )
        }

        // 2. Merge any live raw types not yet listed (e.g. before sandbox runtime registers).
        for ((key, raw) in liveTypesByName) {
            if (key in result) continue
            val name = runCatching { raw.internalName.trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
            if (name.equals("editorOrBuilder", true) || name.equals("dummyNonUnitWithTeam", true)) continue
            val isCustom = raw is CustomUnitMetadata
            val builtin = builtinByName[key]
            val isBuilding = runCatching { raw.isBuilding }.getOrDefault(false)
            val category = when {
                isCustom -> "custom"
                builtin != null -> builtin.category
                isBuilding -> "building"
                else -> "other"
            }
            val display = runCatching { raw.displayName?.trim() }.getOrNull().orEmpty().ifBlank { localizedFallback(name) }
            val price = runCatching { raw.priceValue }.getOrDefault(0)
            result[key] = buildEntry(name, display, category, isCustom, isBuilding, price, raw)
        }

        // 3. Always include curated built-ins as fallback (tests or pre-boot).
        for (unit in BUILTIN_UNITS) {
            val key = unit.name.lowercase()
            if (key !in result) {
                result[key] = ClientUnitEntry(
                    internalName = unit.name,
                    displayName = localizedFallback(unit.name),
                    category = unit.category,
                    isCustom = false,
                    isBuilding = unit.category == "building",
                )
            }
        }

        return result.values.sortedWith(
            compareBy<ClientUnitEntry>({ !it.isCustom }, { LIVE_UNIT_CATEGORIES.indexOf(it.category).let { i -> if (i < 0) 99 else i } }, { it.displayName.lowercase() }),
        )
    }

    private fun buildEntry(
        internalName: String,
        displayName: String,
        category: String,
        isCustom: Boolean,
        isBuilding: Boolean,
        price: Int,
        raw: UnitTypeInterface?,
    ): ClientUnitEntry {
        val meta = raw as? CustomUnitMetadata
        val dyn = meta?.let { runCatching { it.dynamicMetadata }.getOrNull() }
        return ClientUnitEntry(
            internalName = internalName,
            displayName = displayName,
            category = category,
            isCustom = isCustom,
            isBuilding = isBuilding,
            price = price,
            maxHp = dyn?.maxHp?.toFloat()?.takeIf { it > 0f },
            maxShield = dyn?.maxShield?.toFloat()?.takeIf { it > 0f },
            armour = dyn?.armour?.takeIf { it > 0f },
            moveSpeed = dyn?.moveSpeed?.takeIf { it > 0f },
            maxAttackRange = dyn?.maxAttackRange?.takeIf { it > 0f },
            sightRange = dyn?.fogOfWarSightRange?.takeIf { it > 0 },
            attachmentSlots = meta?.let { runCatching { it.attachmentSlots?.size ?: 0 }.getOrDefault(0) } ?: 0,
            techLevel = raw?.let { runCatching { it.techLevel }.getOrDefault(1) } ?: 1,
            description = raw?.let { runCatching { it.displayDescription?.trim().orEmpty() }.getOrDefault("") }.orEmpty(),
        )
    }

    private fun collectRawUnitTypes(): Map<String, UnitTypeInterface> {
        val map = LinkedHashMap<String, UnitTypeInterface>()
        runCatching { resolveGame()?.getAllUnitTypes().orEmpty() }.getOrDefault(emptyList()).forEach { type ->
            val id = runCatching { type.internalName.trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return@forEach
            map.putIfAbsent(id.lowercase(), type)
        }
        runCatching {
            val active = CustomUnitMetadata.activeCustomUnits
            val backing = active.toArray()
            val count = active.size.coerceIn(0, backing.size)
            for (i in 0 until count) {
                val meta = backing[i] as? CustomUnitMetadata ?: continue
                val id = meta.internalName.trim()
                if (id.isNotEmpty()) map[id.lowercase()] = meta
            }
        }
        return map
    }

    private fun localizedFallback(internalName: String): String {
        val key = "mapeditor.unit.$internalName"
        return runCatching { readI18n(key) }.getOrDefault(key).takeUnless { it == key } ?: internalName
    }
}
