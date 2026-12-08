/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import io.github.rwpp.api.event.AbstractEvent

enum class GameRecoveryStage { WAITING_FOR_SERVER, RESUMED, SESSION_ENDED }

/** A bounded recovery attempt or a safely stopped native session, never a silent frame skip. */
data class GameRecoveryEvent(
    val id: Long,
    val stage: GameRecoveryStage,
    val detail: String,
    val error: Throwable? = null,
) : AbstractEvent()
