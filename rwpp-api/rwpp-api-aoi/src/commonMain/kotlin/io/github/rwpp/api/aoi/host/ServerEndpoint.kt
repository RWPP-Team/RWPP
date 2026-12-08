/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.host

import io.github.rwpp.api.aoi.api.i18n.AoiText

/** The native join box accepts a host and optional port, including bracketed IPv6 addresses. */
data class ServerEndpoint(val host: String, val port: Int = 5123) {
    init {
        require(host.length in 1..253 && host.none { it.isWhitespace() || it.isISOControl() || it in "/\\?#@[]" }) {
            AoiText.text("veil.serverendpoint.f34684ad")
        }
        require(port in 1..65535) { AoiText.text("veil.serverendpoint.78c894dc") }
    }

    override fun toString(): String = if (':' in host) "[$host]:$port" else "$host:$port"

    companion object {
        fun parse(address: String): ServerEndpoint {
            val value = address.trim()
            if (value.startsWith('[')) {
                val end = value.indexOf(']')
                require(end > 1 && (end + 1 == value.length || value.getOrNull(end + 1) == ':'))
                val port = if (end + 1 == value.length) 5123 else value.substring(end + 2).toInt()
                return ServerEndpoint(value.substring(1, end), port)
            }

            require(value.count { it == ':' } <= 1) { AoiText.text("veil.serverendpoint.e5374f5c") }
            val parts = value.split(':', limit = 2)
            return ServerEndpoint(parts[0], if (parts.size == 1) 5123 else parts[1].toInt())
        }
    }
}
