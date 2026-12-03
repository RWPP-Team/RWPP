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
