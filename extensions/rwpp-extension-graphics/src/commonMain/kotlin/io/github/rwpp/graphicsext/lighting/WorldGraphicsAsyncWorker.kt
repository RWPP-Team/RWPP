/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/**
 * Dedicated background worker threads separating RWPP graphics/VFX/lighting/terrain/shadow CPU logic
 * from the OpenGL/Canvas render thread.
 *
 * Threading guarantees:
 * - [submitVfxTask] runs strictly sequentially on a single dedicated daemon thread (`RWPP-VfxLogic`),
 *   so VFX simulation pools require zero internal locks and never race with themselves.
 * - [submitLatestVfxStep] coalesces queued simulation steps if the render thread outpaces the worker,
 *   while never dropping frame deltas (caller accumulates dt in its pending slot).
 * - [submitComputeTask] runs heavy one-shot CPU jobs (terrain distance-field mask rasterization,
 *   building shadow silhouette fills) on a bounded 2-thread daemon pool (`RWPP-GraphicsCompute-*`).
 * - All worker threads are daemon threads so process shutdown is never blocked.
 */
internal object WorldGraphicsAsyncWorker {
    @Volatile
    internal var asyncEnabled: Boolean = true

    private val vfxPendingSlot = AtomicReference<Runnable?>(null)
    private val vfxControlQueue = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
    private val vfxRunning = AtomicBoolean(false)
    private val vfxStepCount = AtomicLong(0L)
    private val vfxTotalNanos = AtomicLong(0L)
    private val vfxCoalescedCount = AtomicLong(0L)
    private val computeCompletedCount = AtomicLong(0L)

    @Volatile
    private var vfxThread: Thread? = null

    private fun ensureVfxThread(): Thread {
        vfxThread?.let { if (it.isAlive) return it }
        synchronized(this) {
            vfxThread?.let { if (it.isAlive) return it }
            val created = Thread(::runVfxLoop, "RWPP-VfxLogic").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
                start()
            }
            vfxThread = created
            return created
        }
    }

    private fun runVfxLoop() {
        while (true) {
            var didWork = false
            while (true) {
                val ctrl = vfxControlQueue.poll() ?: break
                didWork = true
                runCatching { ctrl.run() }
            }
            val job = vfxPendingSlot.getAndSet(null)
            if (job != null) {
                didWork = true
                vfxRunning.set(true)
                val started = System.nanoTime()
                try {
                    job.run()
                } catch (_: Throwable) {
                    // Never allow an unexpected frame error to kill the worker loop.
                } finally {
                    vfxTotalNanos.addAndGet(System.nanoTime() - started)
                    vfxStepCount.incrementAndGet()
                    vfxRunning.set(false)
                }
            }
            if (!didWork && vfxPendingSlot.get() == null && vfxControlQueue.isEmpty()) {
                LockSupport.parkNanos(25_000_000L)
            }
        }
    }

    /**
     * Submits a latest-frame VFX logic/bake step. If a previous step is still waiting to start,
     * it is replaced atomically (coalesced) so the worker never falls behind the render loop.
     */
    fun submitLatestVfxStep(task: Runnable) {
        if (!asyncEnabled) {
            val started = System.nanoTime()
            try {
                task.run()
            } finally {
                vfxTotalNanos.addAndGet(System.nanoTime() - started)
                vfxStepCount.incrementAndGet()
            }
            return
        }
        val worker = ensureVfxThread()
        val replaced = vfxPendingSlot.getAndSet(task)
        if (replaced != null) {
            vfxCoalescedCount.incrementAndGet()
        }
        LockSupport.unpark(worker)
    }

    /** Submits an ordered control task (e.g., reset/clear on map change) to the VFX logic thread. */
    fun submitVfxControl(task: Runnable) {
        if (!asyncEnabled) {
            task.run()
            return
        }
        val worker = ensureVfxThread()
        vfxControlQueue.add(task)
        LockSupport.unpark(worker)
    }

    /** Blocks until all currently queued VFX control & step tasks complete (for deterministic tests). */
    fun flushVfx(timeoutMs: Long = 2_000L): Boolean {
        if (!asyncEnabled) return true
        val worker = vfxThread ?: return true
        if (!worker.isAlive || Thread.currentThread() === worker) return true
        val latch = CountDownLatch(1)
        // Drain pending step first by enqueuing a barrier right after current work finishes.
        val barrier = Runnable {
            val pending = vfxPendingSlot.getAndSet(null)
            if (pending != null) {
                runCatching { pending.run() }
            }
            latch.countDown()
        }
        vfxControlQueue.add(barrier)
        LockSupport.unpark(worker)
        return runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    private val computeWorkerIndex = AtomicInteger(0)
    private val computeExecutor: ExecutorService by lazy {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4).coerceAtMost(2)
        Executors.newFixedThreadPool(threads, ThreadFactory { runnable ->
            Thread(runnable, "RWPP-GraphicsCompute-${computeWorkerIndex.incrementAndGet()}").apply {
                isDaemon = true
                priority = (Thread.NORM_PRIORITY - 1).coerceAtLeast(Thread.MIN_PRIORITY)
            }
        })
    }

    /** Submits heavy CPU-only graphics compute work (terrain mask EDT, building shadow fills). */
    fun submitComputeTask(task: Runnable) {
        if (!asyncEnabled) {
            try {
                task.run()
            } finally {
                computeCompletedCount.incrementAndGet()
            }
            return
        }
        computeExecutor.execute {
            try {
                task.run()
            } catch (_: Throwable) {
                // Keep pool healthy on unexpected input errors.
            } finally {
                computeCompletedCount.incrementAndGet()
            }
        }
    }

    fun isVfxWorkerBusy(): Boolean = vfxRunning.get() || vfxPendingSlot.get() != null

    fun stats(): AsyncWorkerStats = AsyncWorkerStats(
        vfxStepsCompleted = vfxStepCount.get(),
        vfxTotalNanos = vfxTotalNanos.get(),
        vfxStepsCoalesced = vfxCoalescedCount.get(),
        computeTasksCompleted = computeCompletedCount.get(),
        vfxWorkerAlive = vfxThread?.isAlive == true,
    )

    internal data class AsyncWorkerStats(
        val vfxStepsCompleted: Long,
        val vfxTotalNanos: Long,
        val vfxStepsCoalesced: Long,
        val computeTasksCompleted: Long,
        val vfxWorkerAlive: Boolean,
    )
}
