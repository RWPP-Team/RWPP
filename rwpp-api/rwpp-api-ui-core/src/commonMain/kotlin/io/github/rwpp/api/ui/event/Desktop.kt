/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.event

import androidx.compose.ui.input.key.KeyEvent
import io.github.rwpp.api.event.AbstractEvent

sealed class DesktopEvent : AbstractEvent()

/**
 * @see [java.awt.event.KeyEvent]
 */
class KeyboardEvent(val keyEvent: KeyEvent) : DesktopEvent()