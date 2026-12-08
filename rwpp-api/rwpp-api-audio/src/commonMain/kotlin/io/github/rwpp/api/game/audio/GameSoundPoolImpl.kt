/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.audio

import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** Shared asset cache with native desktop and Android playback backends. */
class GameSoundPoolImpl : GameSoundPool {
    private val sounds = ConcurrentHashMap<String, GameSound>()

    override fun newSound(input: InputStream, name: String): GameSound {
        sounds[name]?.let {
            input.close()
            return it
        }

        synchronized(sounds) {
            sounds[name]?.let {
                input.close()
                return it
            }

            val sound = input.use { stream ->
                val bytes = stream.readBytes()
                decodePlatformSound(bytes, name)
            }
            sounds[name] = sound
            return sound
        }
    }
}

internal expect fun decodePlatformSound(bytes: ByteArray, name: String): GameSound
