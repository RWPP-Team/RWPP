/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
package io.github.rwpp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AnimatedAlertDialog

/** The compact HUD editor exit button opens this explicit save, discard, or continue choice. */
@Composable
internal fun UnsavedChangesDialog(
    visible: Boolean,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onContinue: () -> Unit,
    saveEnabled: Boolean = true,
    saveBlockedMessage: String? = null,
) {
    AnimatedAlertDialog(visible = visible, onDismissRequest = onContinue) { dismiss ->
        AeroPanel(Modifier.widthIn(max = 480.dp).fillMaxWidth(0.94f)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(readI18n("rwpp.edit.unsavedTitle"), style = MaterialTheme.typography.titleLarge)
                Text(readI18n("rwpp.edit.unsavedMessage"))
                if (!saveEnabled && !saveBlockedMessage.isNullOrBlank()) {
                    Text(
                        text = saveBlockedMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                AeroButton(
                    text = readI18n("rwpp.edit.saveAndReturn"),
                    onClick = onSave,
                    enabled = saveEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )
                AeroButton(
                    readI18n("rwpp.edit.discardAndReturn"), onDiscard,
                    isDanger = true, modifier = Modifier.fillMaxWidth(),
                )
                AeroButton(readI18n("rwpp.edit.continueEditing"), dismiss, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
