/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.game.map

import java.io.InputStream

/** Optional identity marker for maps whose preview should be rendered and cached by content key. */
interface PreviewIdentityMap {
    val previewIdentity: String
    val preferRenderedPreview: Boolean get() = true
}

/** Runtime bridge for opening local/mod/asset game paths without depending on engine impls. */
object MapResourceAccess {
    @Volatile
    var openGamePath: ((String) -> InputStream?)? = null

    @Volatile
    var openGamePathWithModTag: ((String) -> InputStream?)? = null
}
