/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game

/** Optional screen handlers supplied by an Android UI extension after the native engine has booted. */
object AndroidGameScreens {
    @Volatile
    var open: (() -> Unit)? = null

    @Volatile
    var close: (() -> Unit)? = null
}
