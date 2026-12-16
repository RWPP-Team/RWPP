/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.gameFramework.InputControllerButton
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hotkeys.NativeGameHotkeys
import io.github.rwpp.logic.hotkeys.HotkeyConflictReport
import io.github.rwpp.logic.hotkeys.hotkeyActionLabel
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.aero.AeroSettingGroup
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle

private val captureKeys: Map<Key, String> = buildMap {
    listOf(
        Key.A, Key.B, Key.C, Key.D, Key.E, Key.F, Key.G, Key.H, Key.I, Key.J, Key.K, Key.L, Key.M,
        Key.N, Key.O, Key.P, Key.Q, Key.R, Key.S, Key.T, Key.U, Key.V, Key.W, Key.X, Key.Y, Key.Z
    )
        .forEachIndexed { index, key -> put(key, ('A' + index).toString()) }
    listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
        .forEachIndexed { index, key -> put(key, index.toString()) }
    listOf(Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6, Key.F7, Key.F8, Key.F9, Key.F10, Key.F11, Key.F12)
        .forEachIndexed { index, key -> put(key, "F${index + 1}") }
    listOf(
        Key.NumPad0,
        Key.NumPad1,
        Key.NumPad2,
        Key.NumPad3,
        Key.NumPad4,
        Key.NumPad5,
        Key.NumPad6,
        Key.NumPad7,
        Key.NumPad8,
        Key.NumPad9
    )
        .forEachIndexed { index, key -> put(key, "NUMPAD$index") }
    put(Key.Spacebar, "SPACE"); put(Key.Enter, "ENTER"); put(Key.NumPadEnter, "NUMPADENTER")
    put(Key.Tab, "TAB"); put(Key.Backspace, "DEL"); put(Key.Delete, "FORWARD_DEL")
    put(Key.DirectionUp, "DPAD_UP"); put(Key.DirectionDown, "DPAD_DOWN")
    put(Key.DirectionLeft, "DPAD_LEFT"); put(Key.DirectionRight, "DPAD_RIGHT")
    put(Key.MoveHome, "MOVE_HOME"); put(Key.MoveEnd, "MOVE_END"); put(Key.Insert, "INSERT")
    put(Key.PageUp, "PAGE_UP"); put(Key.PageDown, "PAGE_DOWN")
    put(Key.Minus, "MINUS"); put(Key.Equals, "EQUALS"); put(Key.Comma, "COMMA"); put(Key.Period, "PERIOD")
    put(Key.Slash, "SLASH"); put(Key.Semicolon, "SEMICOLON"); put(Key.Apostrophe, "APOSTROPHE")
    put(Key.Backslash, "BACKSLASH"); put(Key.Grave, "GRAVE")
}

internal fun capturedHotkey(key: Key, ctrl: Boolean, shift: Boolean, alt: Boolean): String? {
    val name = captureKeys[key] ?: return null
    val binding = listOfNotNull(
        if (ctrl) "CTRL" else null, if (shift) "SHIFT" else null,
        if (alt) "ALT" else null, name
    ).joinToString("+")
    return binding.takeIf(NativeGameHotkeys::validNativeHotkeyBindings)
}

@Composable
internal fun HotkeySettings(
    settings: Settings,
    buttons: List<InputControllerButton>,
    slotsByAction: Map<String, List<String>>,
    conflictReport: HotkeyConflictReport,
    onHotkeysChanged: () -> Unit,
) {
    MouseControlPreferences(settings)
    var search by remember { mutableStateOf("") }
    var showConflictsOnly by remember { mutableStateOf(false) }
    LaunchedEffect(conflictReport.hasConflicts) {
        if (!conflictReport.hasConflicts) showConflictsOnly = false
    }
    val buttonByKey = remember(buttons) { buttons.associateBy { it.settingsKey } }
    val errorColor = MaterialTheme.colorScheme.error
    val controlShape = LocalRwppThemeStyle.current.shapes.control

    AeroSettingGroup("HOTKEYS", "KEYBOARD") {
        Text(
            readI18n("rwpp.hotkeys.hint"),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp
        )
        if (conflictReport.hasConflicts) {
            val binding1Label = readI18n("rwpp.hotkeys.binding1")
            val binding2Label = readI18n("rwpp.hotkeys.binding2")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(controlShape)
                    .background(errorColor.copy(alpha = 0.08f))
                    .border(1.5.dp, errorColor, controlShape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = readI18n("rwpp.hotkeys.conflictTitle", conflictReport.conflictCount),
                        color = errorColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    AeroButton(
                        text = readI18n(
                            if (showConflictsOnly) "rwpp.hotkeys.showAll" else "rwpp.hotkeys.conflictOnly"
                        ),
                        onClick = { showConflictsOnly = !showConflictsOnly },
                        isDanger = true,
                        modifier = Modifier.width(136.dp),
                    )
                }
                conflictReport.groups.take(5).forEach { group ->
                    val actionsSummary = group.slots.groupBy { it.actionKey }.entries.joinToString(" / ") { (actionKey, slots) ->
                        val name = buttonByKey[actionKey]?.let { hotkeyActionLabel(it.displayName) } ?: actionKey
                        if (slots.size > 1) {
                            val slotNames = slots.joinToString(" / ") { slot ->
                                if (slot.slot == 0) binding1Label else binding2Label
                            }
                            "$name ($slotNames)"
                        } else {
                            name
                        }
                    }
                    Text(
                        text = readI18n("rwpp.hotkeys.conflictItem", group.displayChord, actionsSummary),
                        color = errorColor,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                if (conflictReport.groups.size > 5) {
                    Text(
                        text = readI18n("rwpp.hotkeys.conflictMore", conflictReport.groups.size - 5),
                        color = errorColor.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                    )
                }
            }
        }
        PortableConfigActions(
            "rwpp-hotkeys.toml", MapSerializer(String.serializer(), String.serializer()),
            snapshot = {
                buttons.associate { button ->
                    val currentSlots = slotsByAction[button.settingsKey]
                        ?: NativeGameHotkeys.editableBindingSlots(
                            button.inputBindings.indices.map { button.getBindingLabelAt(it) }
                        )
                    button.settingsKey to currentSlots.filter(String::isNotBlank).joinToString(",")
                }
            },
            apply = { imported ->
                require(imported.size <= 512 && imported.all { (key, value) ->
                    key.length in 1..128 && value.length <= 128 &&
                            NativeGameHotkeys.validNativeHotkeyBindings(value)
                })
                settings.hotkeyBindings = imported
                onHotkeysChanged()
            },
        )
        AeroTextField(search, { search = it }, readI18n("rwpp.hotkeys.search"), Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(readI18n("rwpp.hotkeys.action"), Modifier.weight(1f))
            Text(readI18n("rwpp.hotkeys.binding1"), Modifier.width(140.dp))
            Text(readI18n("rwpp.hotkeys.binding2"), Modifier.width(140.dp))
        }
        buttons.filter { button ->
            val matchesConflict = !showConflictsOnly || conflictReport.isActionConflicting(button.settingsKey)
            val matchesSearch = search.isBlank() || hotkeyActionLabel(button.displayName).contains(search, true) ||
                button.displayName.contains(search, true)
            matchesConflict && matchesSearch
        }.forEach { button ->
            key(button.settingsKey) {
                val bindings = slotsByAction[button.settingsKey] ?: listOf("", "")
                val actionConflicting = conflictReport.isActionConflicting(button.settingsKey)
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = hotkeyActionLabel(button.displayName),
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        color = if (actionConflicting) errorColor else Color.Unspecified,
                    )
                    repeat(2) { slot ->
                        fun save(value: String) {
                            val updated = bindings.toMutableList().also { it[slot] = value }
                            settings.hotkeyBindings += (button.settingsKey to updated.filter(String::isNotBlank)
                                .joinToString(","))
                            onHotkeysChanged()
                        }
                        HotkeyBindingField(
                            binding = bindings[slot],
                            prompt = readI18n("rwpp.hotkeys.pressKey"),
                            modifier = Modifier.width(132.dp),
                            isConflict = conflictReport.isConflicting(button.settingsKey, slot),
                            onBindingChanged = ::save,
                        )
                    }
                }
            }
        }
    }
}

/**
 * A shortcut field is not a text input: it never accepts characters, it only turns
 * the next key combination into a binding. A real text field routes keys through the
 * text input session first, so this control owns its own focusable node and reads the
 * key events directly.
 */
@Composable
internal fun HotkeyBindingField(
    binding: String,
    prompt: String,
    modifier: Modifier = Modifier,
    isConflict: Boolean = false,
    onBindingChanged: (String) -> Unit,
    onCaptureChanged: (Boolean) -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val interactionSource = remember { MutableInteractionSource() }
    val shape = LocalRwppThemeStyle.current.shapes.control
    val accentColor = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error
    val borderColor = when {
        isConflict -> errorColor
        focused -> accentColor
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val borderWidth = if (isConflict) 2.dp else 1.dp
    val backgroundColor = when {
        isConflict && focused -> errorColor.copy(alpha = 0.16f)
        isConflict -> errorColor.copy(alpha = 0.10f)
        focused -> accentColor.copy(alpha = 0.08f)
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val textColor = when {
        focused -> if (isConflict) errorColor else accentColor
        isConflict -> errorColor
        else -> MaterialTheme.colorScheme.onSurface
    }

    fun endCapture() {
        if (focused) {
            focused = false
            onCaptureChanged(false)
        }
        focusManager.clearFocus()
    }

    fun save(value: String) {
        onBindingChanged(value)
        endCapture()
    }

    fun capture(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return true
        when (event.key) {
            Key.Escape -> endCapture()
            Key.Delete if !event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed -> save("")
            else -> capturedHotkey(
                event.key,
                event.isCtrlPressed,
                event.isShiftPressed,
                event.isAltPressed,
            )?.let(::save)
        }
        return true
    }

    Box(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(backgroundColor)
            .border(borderWidth, borderColor, shape)
            .focusRequester(focusRequester)
            .onFocusChanged { state ->
                if (focused != state.isFocused) {
                    focused = state.isFocused
                    onCaptureChanged(state.isFocused)
                }
            }
            .onPreviewKeyEvent(::capture)
            .focusable(interactionSource = interactionSource)
            .pointerInput(Unit) { detectTapGestures { focusRequester.requestFocus() } }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = if (focused) prompt else binding.ifBlank { "—" },
            color = textColor,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
