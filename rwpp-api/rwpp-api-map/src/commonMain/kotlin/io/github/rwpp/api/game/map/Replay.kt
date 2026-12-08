/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.map

import java.text.SimpleDateFormat
import java.util.*

class Replay(
    val id: Int,
    val name: String,
    private val displayNameProvider: (() -> String)? = null,
) {
    /** Filename timestamp used for matching old recordings that lack native metadata. */
    val timestampMillis: Long? = replayTimestampMillis(name)

    fun displayName(): String = displayNameProvider?.invoke() ?: name
}

private val replayTimestampPattern = Regex(".*\\((.*)\\).*")
private val replayTimestampFormats = listOf(
    "d MMM yyyy HH.mm.ss",
    "d MMM yyyy HH:mm:ss",
    "d MMM yyyy HH_mm_ss",
    "d MMM yyyy HH-mm-ss",
    "d MMM. yyyy HH.mm.ss",
)

private fun replayTimestampMillis(name: String): Long? {
    val value = replayTimestampPattern.matchEntire(name)?.groupValues?.getOrNull(1) ?: return null
    for (format in replayTimestampFormats) {
        val date = runCatching { SimpleDateFormat(format, Locale.ENGLISH).parse(value) }.getOrNull()
        if (date != null) return date.time
    }
    return null
}
