/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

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
