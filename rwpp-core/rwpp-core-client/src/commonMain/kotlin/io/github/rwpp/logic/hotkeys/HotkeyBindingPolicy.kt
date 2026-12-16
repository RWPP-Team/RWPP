/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.hotkeys

internal data class HotkeySlotKey(
    val actionKey: String,
    val slot: Int,
)

internal data class HotkeyConflictGroup(
    val canonicalChord: String,
    val displayChord: String,
    val slots: List<HotkeySlotKey>,
)

internal data class HotkeyConflictReport(
    val conflictingSlots: Set<HotkeySlotKey> = emptySet(),
    val groups: List<HotkeyConflictGroup> = emptyList(),
) {
    val hasConflicts: Boolean get() = conflictingSlots.isNotEmpty()
    val conflictCount: Int get() = groups.size

    fun isConflicting(actionKey: String, slot: Int): Boolean =
        HotkeySlotKey(actionKey, slot) in conflictingSlots

    fun isActionConflicting(actionKey: String): Boolean =
        conflictingSlots.any { it.actionKey == actionKey }

    companion object {
        val Empty = HotkeyConflictReport()
    }
}

private val hotkeyModifiers = setOf("CTRL", "SHIFT", "ALT")

/** Normalize aliases and whitespace without depending on the native input controller. */
internal fun normalizedHotkeyBindings(value: String): String =
    value.uppercase().split(',').joinToString(",") { binding ->
        binding.trim().split('+').joinToString("+") { part ->
            when (part.trim()) {
                "BACKSPACE" -> "DEL"
                "DELETE" -> "FORWARD_DEL"
                "ESC" -> "ESCAPE"
                else -> part.trim()
            }
        }
    }

/**
 * Canonical single-chord form used for conflict comparison across modifier orders and keycode aliases
 * (e.g. `SHIFT+CTRL+DPAD_UP` and `CTRL+SHIFT+UP` both normalize to `CTRL+SHIFT+UP`).
 */
internal fun canonicalHotkeyChord(binding: String): String {
    val normalized = normalizedHotkeyBindings(binding).trim()
    if (normalized.isBlank()) return ""
    val parts = normalized.split('+').map(String::trim).filter(String::isNotBlank)
    if (parts.isEmpty()) return ""
    val modifierParts = parts.dropLast(1)
    if (modifierParts.any { it !in hotkeyModifiers }) return ""
    val keyToken = canonicalHotkeyKeyToken(parts.last())
    if (keyToken.isEmpty() || keyToken in hotkeyModifiers) return ""
    val modifiers = buildList {
        if ("CTRL" in modifierParts) add("CTRL")
        if ("SHIFT" in modifierParts) add("SHIFT")
        if ("ALT" in modifierParts) add("ALT")
    }
    return (modifiers + keyToken).joinToString("+")
}

private fun canonicalHotkeyKeyToken(token: String): String {
    val normalized = token.trim().uppercase()
        .replace("NUMPAD_", "NUMPAD")
        .replace("NUM_", "NUMPAD")
    return when (normalized) {
        "", "UNKNOWN", "CLEARED", "<NULL>", "<ABSTRACT>" -> ""
        "BACKSPACE" -> "DEL"
        "DELETE" -> "FORWARD_DEL"
        "ESC" -> "ESCAPE"
        "DPAD_UP" -> "UP"
        "DPAD_DOWN" -> "DOWN"
        "DPAD_LEFT" -> "LEFT"
        "DPAD_RIGHT" -> "RIGHT"
        "DPAD_CENTER" -> "CENTER"
        "LALT" -> "ALT_LEFT"
        "RALT" -> "ALT_RIGHT"
        "LSHIFT" -> "SHIFT_LEFT"
        "RSHIFT" -> "SHIFT_RIGHT"
        "LCONTROL" -> "CTRL_LEFT"
        "RCONTROL" -> "CTRL_RIGHT"
        else -> normalized
    }
}

/** Pure validation; the native adapter supplies the accepted key names. */
internal fun validHotkeyBindings(value: String, nativeKeyNames: Set<String>): Boolean =
    normalizedHotkeyBindings(value).split(',').let { bindings ->
        bindings.size <= 2 && bindings.all { binding ->
            val parts = binding.trim().uppercase().split('+')
            binding.isBlank() || (parts.dropLast(1).distinct().size == parts.size - 1 &&
                    parts.dropLast(1).all { it in hotkeyModifiers } &&
                    parts.last() in nativeKeyNames)
        }
    }

/** Keep at most two distinct, valid alternatives for the editable binding slots. */
internal fun hotkeyBindingSlots(labels: List<String>, isValid: (String) -> Boolean): List<String> =
    labels.filter { it.isNotBlank() && isValid(it) }.distinct().take(2)
        .let { listOf(it.getOrElse(0) { "" }, it.getOrElse(1) { "" }) }

/** Keep up to two valid non-blank bindings without hiding duplicate slots on the same action. */
internal fun hotkeyEditableSlots(labels: List<String>, isValid: (String) -> Boolean): List<String> =
    labels.map { it.trim().uppercase() }.filter { it.isNotBlank() && isValid(it) }.take(2)
        .let { listOf(it.getOrElse(0) { "" }, it.getOrElse(1) { "" }) }

/** Detect all duplicate chords across actions and across slots of the same action. */
internal fun detectHotkeyConflicts(
    actionSlots: Map<String, List<String>>,
    canonicalize: (String) -> String = ::canonicalHotkeyChord,
): HotkeyConflictReport {
    val entriesByChord = linkedMapOf<String, MutableList<Pair<HotkeySlotKey, String>>>()
    actionSlots.forEach { (actionKey, slots) ->
        slots.forEachIndexed { slotIndex, rawBinding ->
            val chord = canonicalize(rawBinding)
            if (chord.isNotBlank()) {
                val display = canonicalHotkeyChord(rawBinding).ifBlank { rawBinding.trim().uppercase() }
                entriesByChord.getOrPut(chord) { mutableListOf() }
                    .add(HotkeySlotKey(actionKey, slotIndex) to display)
            }
        }
    }
    val groups = entriesByChord.entries.mapNotNull { (chord, entries) ->
        if (entries.size <= 1) null
        else HotkeyConflictGroup(
            canonicalChord = chord,
            displayChord = entries.first().second,
            slots = entries.map { it.first },
        )
    }
    if (groups.isEmpty()) return HotkeyConflictReport.Empty
    return HotkeyConflictReport(
        conflictingSlots = groups.flatMapTo(linkedSetOf()) { it.slots },
        groups = groups,
    )
}
