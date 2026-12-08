/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

import io.github.rwpp.api.aoi.api.logging.logger
import java.util.ArrayDeque

/** Native defeat/victory notices leave through KCP, without entering vanilla packet methods. */
internal object ServerAnnouncements {
    private val logger = logger()
    private val messages = ArrayDeque<String>()

    fun publish(message: String) {
        val text = message.take(1024)
        logger.info("{}", text)
        if (messages.size < 64) messages.addLast(text)
    }

    fun drain(): List<String> = messages.toList().also { messages.clear() }
}
