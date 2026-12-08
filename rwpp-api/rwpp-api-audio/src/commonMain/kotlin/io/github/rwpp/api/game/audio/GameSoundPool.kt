/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.audio

import java.io.InputStream

/** Loads and caches decoded sounds by their stable asset name. */
interface GameSoundPool {
    fun newSound(input: InputStream, name: String): GameSound
}

fun interface GameSound {
    fun play(volume: Float)
}
