/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:JvmName("i18nKt")

package io.github.rwpp.api.i18n

import com.corrodinggames.rts.gameFramework.localization.LocaleEngine
import io.github.rwml.api.Rwml

/** Reads registered properties through the native locale engine once the game is ready. */
fun readI18n(path: String, vararg args: Any?): String {
    // Android's launcher can render before the game DEX has been mounted.
    val messages = Rwml.get()?.ui()?.messages()
    if (messages != null && !messages.nativeReady()) return messages.text(path, *args)
    return LocaleEngine.getString(path, *args)
}
