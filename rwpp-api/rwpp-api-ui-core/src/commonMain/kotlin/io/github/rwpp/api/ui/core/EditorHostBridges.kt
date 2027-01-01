/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.core

import androidx.compose.ui.graphics.ImageBitmap
import java.io.File

/**
 * Runtime bridge exposing native unit type sprite rendering (both built-in and loaded custom mod
 * units) to UI extensions without depending on `rwpp-core-*`.
 */
object UnitTypeIconBridge {
    @Volatile
    var loadUnitTypeIcon: ((internalName: String, teamId: Int) -> ImageBitmap?)? = null
}

/**
 * Runtime bridge exposing platform-native document import/export (AWT FileDialog on desktop,
 * Storage Access Framework + ContentResolver on Android) to UI extensions.
 */
object ExtensionFileBridge {
    @Volatile
    var openDocument: ((onSelected: (File) -> Unit) -> Unit)? = null

    /** A null file means cancellation. The result is delivered even if launching or copying fails. */
    @Volatile
    var openDocumentResult: ((mimeTypes: Array<String>, onResult: (Result<File?>) -> Unit) -> Unit)? = null

    @Volatile
    var releaseImportedDocument: ((File) -> Unit)? = null

    @Volatile
    var saveDocument: ((name: String, mime: String, write: (java.io.OutputStream) -> Unit,
                        done: (Result<Boolean>) -> Unit) -> Unit)? = null

    @Volatile
    var exportDocument: ((suggestedName: String, bytes: ByteArray, onResult: (Result<Unit>) -> Unit) -> Unit)? = null
}

/**
 * Dispatches actions that touch the native LWJGL/OpenGL context (such as closing the game screen
 * and reloading the main menu background map) onto the platform render thread.
 */
object RenderThreadBridge {
    @Volatile
    var runOnRenderThread: ((() -> Unit) -> Unit)? = null

    fun post(action: () -> Unit) {
        val handler = runOnRenderThread
        if (handler != null) handler(action) else action()
    }
}
