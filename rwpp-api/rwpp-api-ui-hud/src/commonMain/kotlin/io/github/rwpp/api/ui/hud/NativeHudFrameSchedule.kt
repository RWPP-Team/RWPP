/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.hud

/** Native drawing owns HUD cadence; display callbacks only cover a stopped/absent game surface. */
class NativeHudFrameSchedule {
    @Volatile
    private var lastNativeFrame: Long? = null

    fun onNativeFrame(now: Long) {
        lastNativeFrame = now
    }

    fun needsDisplayFallback(now: Long): Boolean {
        val previous = lastNativeFrame ?: return true
        return now - previous >= 100_000_000L
    }
}
