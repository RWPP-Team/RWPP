/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.ai

/** Serializes native mod reload mutations with AI unit-mix rebuilds. */
object NativeModMutationGate {
    private val monitor = Any()

    fun <T> withLock(action: () -> T): T = synchronized(monitor, action)

    /** Snapshot a native ArrayList without using its fail-fast iterator. */
    fun snapshot(list: ArrayList<*>): Array<Any?> = synchronized(monitor) {
        list.toArray()
    }
}
