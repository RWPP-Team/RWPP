/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game

import com.corrodinggames.rts.gameFramework.network.PasswordPrompt

/** Runtime delegate for native join prompt lifecycle callbacks. */
interface NativeJoinPromptHandler {
    fun onOpened(prompt: PasswordPrompt)
    fun onCancelJoinServer()
    fun onClosed(prompt: PasswordPrompt)
}

/** UI extensions present native questions and return answers without replacing the native protocol. */
object NativeJoinPrompts {
    @Volatile
    var handler: NativeJoinPromptHandler? = null

    fun opened(prompt: PasswordPrompt) {
        if (prompt.respondViaPacket || prompt.question == null) handler?.onOpened(prompt)
    }

    /** Invoke from the game dispatcher, just like the native submit/cancel callbacks. */
    fun respond(prompt: PasswordPrompt, input: String?) {
        try {
            if (input == null) {
                if (prompt.respondViaPacket || prompt.question == null) handler?.onCancelJoinServer()
                prompt.cancelAndDisconnect()
            } else {
                prompt.submitInput(input)
            }
        } finally {
            handler?.onClosed(prompt)
        }
    }
}
