/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/game/triggers.ts), Apache License 2.0.
 * Field semantics follow MissionEngine / status c.java, d.java, a/c.java and a/b.java.
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.tmx.TmxObject

enum class FieldType { STRING, TEXT, INT, FLOAT, BOOL, TIME, COLOR, TEAM, ENUM, UNIT, ID_LIST, POINT_ID, UNIT_LIST }

/**
 * One editable property. The label is the i18n key `mapeditor.field.<labelKey>`, the help text
 * `mapeditor.fieldDesc.<labelKey>` (optional, absent when [hasDescription] is false).
 */
data class FieldDef(
    val key: String,
    val type: FieldType,
    val labelKey: String = key,
    val options: List<String> = emptyList(),
    val placeholder: String = "",
    val hasDescription: Boolean = true,
    val aliases: List<String> = emptyList(),
) {
    fun matchesKey(candidate: String): Boolean =
        candidate.equals(key, ignoreCase = true) || aliases.any { candidate.equals(it, ignoreCase = true) }

    fun findMatchingKey(properties: Map<String, String>): String? {
        if (key in properties) return key
        properties.keys.firstOrNull { it.equals(key, ignoreCase = true) }?.let { return it }
        for (alias in aliases) {
            if (alias in properties) return alias
            properties.keys.firstOrNull { it.equals(alias, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    fun readValue(properties: Map<String, String>): String =
        findMatchingKey(properties)?.let { properties[it] }.orEmpty()

    fun writeValue(properties: MutableMap<String, String>, value: String) {
        if (value.isEmpty()) {
            val toRemove = properties.keys.filter(::matchesKey)
            for (k in toRemove) properties.remove(k)
        } else {
            val existing = findMatchingKey(properties)
            properties[existing ?: key] = value
        }
    }
}

enum class ObjectGroupKind { TRIGGER, ACTION, MARKER, UNIT, MISC }

data class ObjectTypeDef(
    /** The `type` attribute; empty for plain objects identified by name. */
    val type: String,
    /** i18n suffix for `mapeditor.type.<id>` and `mapeditor.typeDesc.<id>`. */
    val id: String,
    val group: ObjectGroupKind,
    val triggersLayerOnly: Boolean,
    val fields: List<FieldDef> = emptyList(),
    val defaults: Map<String, String> = emptyMap(),
    val point: Boolean = false,
    /** Objects identified by name rather than type (map_info). */
    val fixedName: String? = null,
)

object ObjectTypes {
    /** Common trigger properties applied to every MissionEngine trigger (TriggerLoader.java / TriggerEngine.java). */
    val COMMON_TRIGGER_FIELDS = listOf(
        FieldDef("id", FieldType.STRING, "triggerId"),
        FieldDef("team", FieldType.TEAM),
        FieldDef("activatedBy", FieldType.ID_LIST, aliases = listOf("whenActivatedIds")),
        FieldDef("alsoActivate", FieldType.ID_LIST, aliases = listOf("activateIds")),
        FieldDef("deactivatedBy", FieldType.ID_LIST),
        FieldDef("allToActivate", FieldType.BOOL),
        FieldDef("delay", FieldType.TIME),
        FieldDef("warmup", FieldType.TIME),
        FieldDef("repeatDelay", FieldType.TIME),
        FieldDef("repeatCount", FieldType.INT),
        FieldDef("resetActivationAfter", FieldType.TIME),
        FieldDef("globalMessage", FieldType.TEXT),
        FieldDef("globalMessage_delayPerChar", FieldType.STRING, "messageDelay"),
        FieldDef("globalMessage_textColor", FieldType.COLOR, "messageColor", hasDescription = false),
        FieldDef("debugMessage", FieldType.STRING),
        FieldDef("showOnMap", FieldType.BOOL),
        FieldDef("comment", FieldType.TEXT),
    )

    val TRIGGER_ACTIVATION_KEYS = setOf(
        "id", "team", "activatedBy", "alsoActivate", "deactivatedBy", "allToActivate",
        "delay", "warmup", "repeatDelay", "repeatCount", "resetActivationAfter",
    )

    val TRIGGER_MESSAGE_KEYS = setOf(
        "globalMessage", "globalMessage_delayPerChar", "globalMessage_textColor",
        "debugMessage", "showOnMap", "comment",
    )

    private val UNIT_DETECT_FIELDS = listOf(
        FieldDef("minUnits", FieldType.INT),
        FieldDef("maxUnits", FieldType.INT),
        FieldDef("unitType", FieldType.UNIT),
        FieldDef("onlyBuildings", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyMainBuildings", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyBuilders", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyIdle", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyEmptyQueue", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyAttack", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyAttackAir", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyOnResourcePool", FieldType.BOOL, hasDescription = false),
        FieldDef("onlyTechLevel", FieldType.INT),
        FieldDef("onlyIfEmpty", FieldType.BOOL),
        FieldDef("onlyWithTag", FieldType.STRING),
        FieldDef("includeIncomplete", FieldType.BOOL, hasDescription = false),
    )

    val ALL: List<ObjectTypeDef> = listOf(
        ObjectTypeDef("", "plain", ObjectGroupKind.MISC, false),
        ObjectTypeDef(
            "map_info", "map_info", ObjectGroupKind.MARKER, true,
            fields = listOf(
                FieldDef("type", FieldType.ENUM, "mapType", listOf("skirmish", "mission", "survival", "challenge")),
                FieldDef(
                    "winCondition", FieldType.ENUM,
                    options = listOf("allUnitsAndBuildings", "allBuildings", "mainBuildings", "commandCenter", "requiredObjectives", "none"),
                ),
                FieldDef("fog", FieldType.ENUM, options = listOf("", "none", "map", "los")),
                FieldDef("introText", FieldType.TEXT),
                FieldDef("shareFogWithAllies", FieldType.BOOL, hasDescription = false),
                FieldDef("survivalWaves", FieldType.TEXT),
                FieldDef("survivalWavesClassic", FieldType.BOOL),
                FieldDef("startWithMusic", FieldType.STRING, hasDescription = false),
            ),
            defaults = mapOf("type" to "skirmish"),
            fixedName = "map_info",
        ),
        ObjectTypeDef(
            "team_info", "team_info", ObjectGroupKind.MARKER, true,
            fields = listOf(
                FieldDef("team", FieldType.TEAM, "teamNumber"),
                FieldDef("credits", FieldType.INT, hasDescription = false),
                FieldDef("allyGroup", FieldType.INT),
                FieldDef("ai", FieldType.ENUM, options = listOf("", "survival")),
                FieldDef("basicAI", FieldType.BOOL),
                FieldDef("disabledAI", FieldType.BOOL, hasDescription = false),
                FieldDef("lockAiDifficulty", FieldType.INT, hasDescription = false),
            ),
            defaults = mapOf("team" to "1"),
        ),
        ObjectTypeDef("point", "point", ObjectGroupKind.MARKER, true, point = true),
        ObjectTypeDef(
            "camera_start", "camera_start", ObjectGroupKind.MARKER, true,
            fields = listOf(FieldDef("zoomTo", FieldType.INT, hasDescription = false)),
            point = true,
            fixedName = "camera_start",
        ),
        ObjectTypeDef(
            "attack_point", "attack_point", ObjectGroupKind.MARKER, true,
            point = true,
            fixedName = "attack_point",
        ),
        ObjectTypeDef(
            "camera_pan", "camera_pan", ObjectGroupKind.MARKER, true,
            fields = listOf(FieldDef("index", FieldType.INT)), defaults = mapOf("index" to "0"), point = true,
        ),
        ObjectTypeDef("info", "info", ObjectGroupKind.MISC, false),
        ObjectTypeDef("comment", "comment", ObjectGroupKind.MISC, false),
        ObjectTypeDef("rotate", "rotate", ObjectGroupKind.MARKER, true, listOf(FieldDef("dir", FieldType.FLOAT)), mapOf("dir" to "0")),
        ObjectTypeDef("fall", "fall", ObjectGroupKind.MARKER, true),
        ObjectTypeDef("set_team", "set_team", ObjectGroupKind.MARKER, true, listOf(FieldDef("team", FieldType.TEAM, "targetTeam")), mapOf("team" to "0")),
        ObjectTypeDef("ai_allow_full_use", "ai_allow_full_use", ObjectGroupKind.MARKER, true),
        ObjectTypeDef("disable_unit_ai", "disable_unit_ai", ObjectGroupKind.MARKER, true),
        ObjectTypeDef("basic", "basic", ObjectGroupKind.TRIGGER, true),
        ObjectTypeDef("unitDetect", "unitDetect", ObjectGroupKind.TRIGGER, true, UNIT_DETECT_FIELDS, mapOf("minUnits" to "1")),
        ObjectTypeDef("teamTagDetect", "teamTagDetect", ObjectGroupKind.TRIGGER, true, listOf(FieldDef("teamTag", FieldType.STRING))),
        ObjectTypeDef("objective", "objective", ObjectGroupKind.TRIGGER, true, listOf(FieldDef("text", FieldType.TEXT, "objectiveText"))),
        ObjectTypeDef(
            "unitAdd", "unitAdd", ObjectGroupKind.ACTION, true,
            listOf(FieldDef("spawnUnits", FieldType.UNIT_LIST, placeholder = "tank*3, heavyTank")),
            mapOf("team" to "0", "spawnUnits" to "tank"),
        ),
        ObjectTypeDef("unitRemove", "unitRemove", ObjectGroupKind.ACTION, true, listOf(FieldDef("onlyIfEmpty", FieldType.BOOL))),
        ObjectTypeDef(
            "move", "move", ObjectGroupKind.ACTION, true,
            listOf(
                FieldDef("target", FieldType.POINT_ID),
                FieldDef("unload", FieldType.BOOL),
                FieldDef("onlyIfEmpty", FieldType.BOOL),
            ),
            mapOf("team" to "0"),
        ),
        ObjectTypeDef(
            "changeCredits", "changeCredits", ObjectGroupKind.ACTION, true,
            listOf(FieldDef("add", FieldType.INT, "addCredits"), FieldDef("set", FieldType.INT, "setCredits")),
            mapOf("team" to "0"),
        ),
        ObjectTypeDef(
            "teamTags", "teamTags", ObjectGroupKind.ACTION, true,
            listOf(FieldDef("addTeamTags", FieldType.STRING), FieldDef("removeTeamTags", FieldType.STRING)),
            mapOf("team" to "0"),
        ),
        ObjectTypeDef(
            "mapText", "mapText", ObjectGroupKind.ACTION, true,
            listOf(
                FieldDef("text", FieldType.TEXT, "mapText"),
                FieldDef("textSize", FieldType.INT, placeholder = "20", hasDescription = false),
                FieldDef("textColor", FieldType.COLOR, hasDescription = false),
                FieldDef("textOffsetX", FieldType.FLOAT, hasDescription = false),
                FieldDef("textOffsetY", FieldType.FLOAT, hasDescription = false),
                FieldDef("style", FieldType.ENUM, options = listOf("", "arrow")),
            ),
            mapOf("text" to "Text"),
        ),
        ObjectTypeDef("moveCamera", "moveCamera", ObjectGroupKind.ACTION, true),
        ObjectTypeDef(
            "unit", "unit", ObjectGroupKind.UNIT, false,
            listOf(
                FieldDef("unit", FieldType.UNIT, "unitName", hasDescription = false),
                FieldDef("customUnit", FieldType.STRING),
                FieldDef("type", FieldType.STRING, "unitSubtype"),
                FieldDef("randomRotate", FieldType.BOOL, hasDescription = false),
            ),
            mapOf("unit" to "tank", "team" to "0"),
        ),
    )

    private val byTypeLower = ALL.associateBy { it.type.lowercase() }

    /** These types are MissionEngine triggers and therefore accept [COMMON_TRIGGER_FIELDS]. */
    val MISSION_TRIGGER_TYPES = setOf(
        "objective", "move", "changeCredits", "teamTags", "unitAdd", "unitRemove",
        "mapText", "moveCamera", "unitDetect", "teamTagDetect", "basic",
    )

    private val missionTriggerTypesLower = MISSION_TRIGGER_TYPES.mapTo(HashSet()) { it.lowercase() }

    fun isMissionTriggerType(type: String): Boolean = type.trim().lowercase() in missionTriggerTypesLower

    fun effectiveType(obj: TmxObject): String = when {
        obj.type.isEmpty() && obj.name.equals("map_info", ignoreCase = true) -> "map_info"
        obj.type.isEmpty() && obj.name.equals("camera_start", ignoreCase = true) -> "camera_start"
        obj.type.isEmpty() && obj.name.equals("attack_point", ignoreCase = true) -> "attack_point"
        obj.type.isEmpty() && obj.isUnit -> "unit"
        else -> byTypeLower[obj.type.trim().lowercase()]?.type?.takeIf { it.isNotEmpty() } ?: obj.type
    }

    fun definitionFor(obj: TmxObject): ObjectTypeDef? = definitionFor(effectiveType(obj), obj.name)

    fun definitionFor(type: String, name: String): ObjectTypeDef? {
        if (type.isEmpty()) {
            when {
                name.equals("map_info", ignoreCase = true) -> return byTypeLower["map_info"]
                name.equals("camera_start", ignoreCase = true) -> return byTypeLower["camera_start"]
                name.equals("attack_point", ignoreCase = true) -> return byTypeLower["attack_point"]
            }
        }
        return byTypeLower[type.trim().lowercase()]
    }

    /** Effective editable fields for a TMX object (treats sandbox-saved and editor-placed units uniformly). */
    fun fieldsFor(obj: TmxObject): List<FieldDef> = fieldsFor(effectiveType(obj), obj.name, obj.properties)

    /** Effective editable fields: the type's own, then the common trigger fields not already listed. */
    fun fieldsFor(type: String, name: String, existingProperties: Map<String, String> = emptyMap()): List<FieldDef> {
        val own = definitionFor(type, name)?.fields.orEmpty()
        val hasTriggerProp = existingProperties.isNotEmpty() && COMMON_TRIGGER_FIELDS.any { field ->
            field.key != "team" && field.key != "id" && field.key != "comment" && field.findMatchingKey(existingProperties) != null
        }
        if (!isMissionTriggerType(type) && !hasTriggerProp) {
            // Unit objects still need a team.
            return if (type.equals("unit", true) && own.none { it.key.equals("team", true) }) {
                listOf(FieldDef("team", FieldType.TEAM)) + own
            } else {
                own
            }
        }
        val keys = own.mapTo(HashSet()) { it.key.lowercase() }
        return own + COMMON_TRIGGER_FIELDS.filterNot { it.key.lowercase() in keys }
    }

    /** Display color (ARGB) used on the canvas for a TMX object. */
    fun color(obj: TmxObject): Long = color(effectiveType(obj), obj.name)

    /** Display color (ARGB) used on the canvas. */
    fun color(type: String, name: String): Long = when {
        name.equals("map_info", ignoreCase = true) -> 0xFFF0C040
        name.equals("camera_start", ignoreCase = true) -> 0xFF40C0F0
        name.equals("attack_point", ignoreCase = true) -> 0xFFF04040
        else -> when (type.trim().lowercase()) {
            "unitdetect", "teamtagdetect", "basic" -> 0xFF40E0A0
            "unitadd" -> 0xFFF08040
            "unitremove" -> 0xFFE05050
            "move" -> 0xFF50A0F0
            "changecredits", "teamtags" -> 0xFFD0D040
            "maptext" -> 0xFFE080E0
            "movecamera" -> 0xFF60D0D0
            "objective" -> 0xFFFFD700
            "team_info" -> 0xFFA0A0FF
            "point" -> 0xFFFFFFFF
            "camera_pan" -> 0xFF80C0FF
            "unit" -> 0xFFC0F060
            "rotate", "fall", "set_team", "ai_allow_full_use", "disable_unit_ai" -> 0xFFB080F0
            else -> 0xFF9AA4B0
        }
    }
}
