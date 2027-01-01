/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
@file:Suppress("UNUSED_PARAMETER", "unused", "CAST_NEVER_SUCCEEDS")
package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.path.Path
import com.corrodinggames.rts.gameFramework.path.PathEngine
import io.github.rwpp.api.aoi.accessor.PathEngineAccess
import kim.der.relaycn.asm.api.annotation.*
import java.util.LinkedList

/**
 * Between the engine's dispatch and the next tick, deadlines are stable. Give the
 * stock workers more work as they finish instead of waiting for a render frame.
 * All dispatches use the original queue monitor. Close the window and drain any
 * in-flight assignment before changing deadlines, clearing or synchronously solving.
 */
private object PathDispatch {
    private val enabled = !java.lang.Boolean.getBoolean("rwpp.paths.stock")
    private val verify = java.lang.Boolean.getBoolean("rwpp.paths.verify")
    private var checked = 0
    @Volatile private var window: Window? = null
    private var logged = false

    private class Window(val engine: PathEngine, val queue: LinkedList<Path>, val lock: Any) {
        var expectedSize = -1
        var minimum = 0f
    }

    fun open(self: Any) {
        if (!enabled || window != null || self !is PathEngineAccess) return
        val queue = self.veilQueuedPaths()
        if (queue.size < 128 || SessionMode.visibilityRestricted) return
        val game = GameEngine.getInstance() ?: return
        if (game.pathEngine !== (self as Any) || game.isReplayOrNetworked()) return
        val lock = self.veilQueuedPathsLock()
        synchronized(lock) {
            window = Window(game.pathEngine, queue, lock)
        }
    }

    fun close(self: Any) {
        val current = window ?: return
        if (current.engine !== self) return
        synchronized(current.lock) {
            if (window === current) window = null
        }
    }

    // Called after solveCurrentPath has released solverLock. Never acquire that
    // monitor from inside the queue lock: solvePathBlocking uses the reverse order.
    fun refill() {
        val current = window ?: return
        synchronized(current.lock) {
            if (window !== current || current.queue.isEmpty()) return
            if (!logged) {
                logged = true
                println("RWPP path worker refill queued=${current.queue.size}")
            }
            current.engine.assignQueuedPaths(0f)
        }
    }

    fun take(self: Any): Path? {
        val current = window ?: return null
        if (current.engine !== self || !Thread.holdsLock(current.lock)) return null
        val queue = current.queue
        if (queue.isEmpty()) return null
        // Appends invalidate the cached minimum. Equal priorities use FIFO exactly
        // as in popMostUrgentPath. Never sort the queue (later ticks can create ties).
        val first = queue.peekFirst()
        var best = first
        if (queue.size != current.expectedSize || first.remainingTime != current.minimum) {
            for (path in queue) if (path.remainingTime < best.remainingTime) best = path
            current.minimum = best.remainingTime
        }
        if (verify) {
            var reference = first
            for (path in queue) if (reference.remainingTime > path.remainingTime) reference = path
            check(best === reference) { "Path dispatch order mismatch" }
            if (++checked % 2000 == 1) println("RWPP path priority checked=$checked")
        }
        current.expectedSize = queue.size - 1
        if (best === first) return queue.removeFirst()
        check(queue.remove(best))
        return best
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/path/PathEngine")
object PathDispatchMixin {
    @AsmInject(method = "assignQueuedPaths(F)V", target = InjectionPoint.HEAD, require = 1)
    fun dispatch(self: Any, delta: Float) = PathDispatch.open(self)

    @AsmInject(method = "update(F)V", target = InjectionPoint.HEAD, require = 1)
    fun tick(self: Any, delta: Float) = PathDispatch.close(self)

    @AsmInject(method = "cancelAllActivePaths()V", target = InjectionPoint.HEAD, require = 1)
    fun cancel(self: Any) = PathDispatch.close(self)

    @AsmInject(method = "finishAllActivePaths()V", target = InjectionPoint.HEAD, require = 1)
    fun finish(self: Any) = PathDispatch.close(self)

    @AsmInject(method = "solvePathBlocking(Lcom/corrodinggames/rts/gameFramework/path/Path;)V",
        target = InjectionPoint.HEAD, require = 1)
    fun blocking(self: Any, path: Any) = PathDispatch.close(self)

    @AsmInject(method = "popMostUrgentPath()Lcom/corrodinggames/rts/gameFramework/path/Path;",
        target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun pop(callback: CallbackInfo, self: Any) {
        PathDispatch.take(self)?.let { callback.setReturnValue(it) }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/path/PathSolver")
object PathWorkerMixin {
    @AsmInject(method = "solveCurrentPath()V", target = InjectionPoint.TAIL, require = 1)
    fun finished(self: Any) = PathDispatch.refill()
}
