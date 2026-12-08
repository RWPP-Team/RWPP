/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.ui.host

import kotlinx.coroutines.CoroutineDispatcher
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

/** Scene changes and native GL work are drained only by the thread owning the Slick context. */
class RenderThreadDispatcher(private val clock: () -> Long = System::nanoTime) : CoroutineDispatcher() {
    private val owner = Thread.currentThread()
    private val pending = ConcurrentLinkedQueue<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        pending.add(block)
    }

    fun isOwnerThread(): Boolean = Thread.currentThread() === owner
    fun drain(maxTasks: Int = Int.MAX_VALUE, maxNanos: Long = Long.MAX_VALUE) {
        check(Thread.currentThread() === owner) {
            "Compose must run on its render thread: owner=${owner.name}#${owner.id}, " +
                    "current=${Thread.currentThread().name}#${Thread.currentThread().id}"
        }
        val timed = maxNanos != Long.MAX_VALUE
        val started = if (timed) clock() else 0L
        repeat(maxTasks) {
            (pending.poll() ?: return).run()
            if (timed && clock() - started >= maxNanos) return
        }
    }
}
