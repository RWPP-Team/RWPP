package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.gameFramework.path.Path
import com.corrodinggames.rts.gameFramework.path.PathEngine
import io.github.rwpp.api.aoi.accessor.PathEngineAccess
import io.github.rwpp.api.aoi.accessor.cancelSolverQuery
import io.github.rwpp.api.aoi.accessor.hasSolvedNodes

/** A late local query may delay its own unit; it must not block the whole tactical simulation. */
internal object NativePathMaintenance {
    @Suppress("CAST_NEVER_SUCCEEDS") // Attached to the native class at load time by @AddInterface.
    fun abandon(engine: PathEngine, path: Path, stillUsed: Set<Path> = emptySet()) {
        if (path in stillUsed) return
        val queues = engine as PathEngineAccess
        path.cancelSolverQuery()
        queues.veilActivePaths().remove(path)
        synchronized(queues.veilQueuedPathsLock()) {
            queues.veilQueuedPaths().remove(path)
        }
    }

    @Suppress("CAST_NEVER_SUCCEEDS") // Attached to the native class at load time by @AddInterface.
    fun deferUnfinished(engine: PathEngine) {
        for (path in (engine as PathEngineAccess).veilActivePaths()) {
            if (path.remainingTime <= 0f && !path.hasSolvedNodes()) {
                // PathEngine.update would synchronously wait for this solver. Leave its result
                // asynchronous until ready; other units and local projectiles continue stepping.
                path.remainingTime = 1f
            }
        }
    }
}
