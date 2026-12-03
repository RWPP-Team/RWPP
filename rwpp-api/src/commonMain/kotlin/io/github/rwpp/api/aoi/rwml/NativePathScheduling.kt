package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.gameFramework.path.PathEngine
import io.github.rwpp.api.aoi.accessor.PathEngineAccess
import io.github.rwpp.api.aoi.accessor.hasSolvedNodes

/** Authority also runs asynchronous queries; one late route must not freeze every session. */
internal object NativePathScheduling {
    @Suppress("CAST_NEVER_SUCCEEDS") // The interface is attached to the native class at load time.
    fun deferUnfinished(engine: PathEngine) {
        for (path in (engine as PathEngineAccess).veilActivePaths()) {
            if (path.remainingTime <= 0f && !path.hasSolvedNodes()) {
                path.remainingTime = 1f
            }
        }
    }
}
