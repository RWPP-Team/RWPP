/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api

import java.util.*

/** Tracks instances, not their classes: late modules catch up without replaying global engine events. */
class InitializationRegistry {
    private val initialized = Collections.newSetFromMap(IdentityHashMap<Initialization, Boolean>())
    private val ready = Collections.newSetFromMap(IdentityHashMap<Initialization, Boolean>())

    fun initialize(components: List<Initialization>, engineReady: Boolean) {
        for (component in components) {
            if (initialized.add(component)) {
                try {
                    component.init()
                } catch (failure: Throwable) {
                    initialized.remove(component); throw failure
                }
            }
        }
        if (engineReady) for (component in components) {
            if (ready.add(component)) {
                try {
                    component.onGameLoaded()
                } catch (failure: Throwable) {
                    ready.remove(component); throw failure
                }
            }
        }
    }
}
