/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game

/** Thread-safe native network-game map-load marker used while the engine loads a received start packet. */
object NetworkGameLoadingState {
    @Volatile
    var isLoadingMap: Boolean = false
        private set

    fun beginMapLoad() {
        isLoadingMap = true
    }

    fun finishMapLoad() {
        isLoadingMap = false
    }
}
