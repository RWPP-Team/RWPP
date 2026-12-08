/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.host

import io.github.rwml.api.ui.UiSurface
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the user-confirmed close path while still delegating a confirmed close to the host surface. */
class SurfaceCloseController(
    private val surface: UiSurface,
    private val confirmExit: () -> Boolean
) {
    private val closeRequested = AtomicBoolean(false)

    fun requestClose() {
        if (closeRequested.get() || surface.isClosed) return
        if (confirmExit() && closeRequested.compareAndSet(false, true)) {
            surface.close()
        }
    }
}
