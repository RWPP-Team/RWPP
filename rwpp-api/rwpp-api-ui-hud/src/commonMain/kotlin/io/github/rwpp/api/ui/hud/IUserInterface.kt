/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.hud

import androidx.compose.runtime.Composable
import org.koin.core.component.KoinComponent

interface IUserInterface : KoinComponent {
    /**
     * Show a warning dialog to the user.
     */
    fun showWarning(reason: String, isKicked: Boolean = false)

    /**
     * Show a question dialog to the user.
     * @param callback The callback function to be called when the user submits the answer, or dismisses the dialog when given null.
     */
    fun showQuestion(title: String, message: String, callback: (String?) -> Unit)

    /**
     * Show a dialog to the user. Note that there can only be one dialog at a time.
     *
     * @param content The dialog content. Passing null closes the current dialog. The lambda receives the
     * dismiss callback that runs the dialog transition before the content leaves the composition.
     */
    fun showDialog(content: (@Composable (dismiss: () -> Unit) -> Unit)?)
}
