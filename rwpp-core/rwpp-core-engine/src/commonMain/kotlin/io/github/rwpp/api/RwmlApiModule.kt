/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api

import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.api.config.ConfigIOImpl
import io.github.rwpp.api.game.ai.AiApiInitialization
import io.github.rwpp.api.game.mode.GameModes
import io.github.rwpp.api.game.team.TeamModes
import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Module
import org.koin.core.annotation.Single

/** The built-in RWML API runtime's Koin entry point. */
@Module
@ComponentScan("io.github.rwpp.api")
class RwmlApiModule {
    @Single(binds = [ConfigIO::class])
    fun configIO(): ConfigIO = ConfigIOImpl()

    @Single(binds = [Initialization::class])
    fun aiApiInitialization(): AiApiInitialization = AiApiInitialization()

    @Single
    fun teamModes(): TeamModes = TeamModes

    @Single
    fun gameModes(): GameModes = GameModes
}
