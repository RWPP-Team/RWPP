/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.core

import java.util.*

fun isNativeUnitSearchPrompt(question: String?): Boolean =
    question == "Search units by internal name or text title."

/** Native prompts may contain a localization key or an arbitrary server/editor sentence. */
fun nativePromptText(raw: String?, lookup: (String) -> String): String? {
    if (raw.isNullOrBlank()) return raw
    return try {
        lookup(raw)
    } catch (_: MissingResourceException) {
        raw
    }
}
