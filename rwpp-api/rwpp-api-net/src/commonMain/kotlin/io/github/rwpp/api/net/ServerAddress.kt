/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.net

import java.net.InetAddress
import java.net.NetworkInterface
const val DEFAULT_SERVER_PORT = 5123

private val rcnRoomQuery = Regex("(?:[RS]|R(?:new|mod)(?:upp|p))[0-9]+", RegexOption.IGNORE_CASE)
private val rcnRoomBanner = Regex("(?m)^[ \\t]*\\{\\{RELAY-CN\\}\\} Room ID[ \\t]*:[ \\t]*([RS][0-9]{1,10})[ \\t\\r]*$")

fun isRcnRoomCode(code: String): Boolean =
    code.length in 2..11 && (code[0] == 'R' || code[0] == 'S') && code.drop(1).all { it in '0'..'9' }

fun rcnRoomCode(address: String?): String? = address?.let {
    it.takeIf(::isRcnRoomCode) ?: rcnRoomBanner.find(it)?.groupValues?.get(1)
}

/** The native connector forwards the room/allocation code as its registration query. */
fun isRcnRoomQuery(query: String?): Boolean = query?.let(rcnRoomQuery::matches) == true

fun isRcnJoinAddress(address: String?): Boolean = isRcnRoomQuery(
    address?.trim()?.removePrefix("[TCP]")?.substringAfterLast('/')?.substringAfterLast('\\'),
)

data class ServerEndpoint(val host: String, val port: Int)

fun parseServerEndpoint(address: String, defaultPort: Int = DEFAULT_SERVER_PORT): ServerEndpoint {
    val text = address.trim()
    if (text.startsWith('[')) {
        val close = text.indexOf(']')
        require(close > 1) { "Invalid bracketed server address" }
        val host = text.substring(1, close)
        val suffix = text.substring(close + 1)
        if (suffix.isEmpty()) return ServerEndpoint(host, defaultPort)
        require(suffix.startsWith(':')) { "Expected a port after the server address" }
        return ServerEndpoint(host, parsePort(suffix.substring(1)))
    }
    val colon = text.indexOf(':')
    return if (colon >= 0 && colon == text.lastIndexOf(':')) {
        ServerEndpoint(text.substring(0, colon), parsePort(text.substring(colon + 1)))
    } else ServerEndpoint(text, defaultPort)
}

private fun parsePort(value: String): Int = value.toIntOrNull()?.takeIf { it in 1..65535 }
    ?: throw IllegalArgumentException("Invalid server port")

/** A paste-ready endpoint for either an IP literal or a hostname. */
fun formatServerEndpoint(host: String, port: Int): String = "${formatServerHost(host)}:$port"

fun formatServerHost(host: String): String =
    if (host.indexOf(':') != host.lastIndexOf(':')) "[${host.removeSurrounding("[", "]")}]" else host

/** The native connector splits on the final colon, so a bare IPv6 literal needs an explicit port. */
fun nativeServerAddress(address: String): String {
    val text = address.trim()
    if (text.startsWith("get|")) return text
    val prefix = if (text.startsWith("[TCP]")) "[TCP]" else ""
    val rest = text.removePrefix(prefix)
    // Native shorthand expansion only applies to inputs longer than four characters.
    if (rest.length <= 4 && isRcnRoomCode(rest)) {
        return "${prefix}${rest.first().lowercaseChar()}.relay.corrodinggames.com/$rest"
    }
    val suffixStart = rest.indexOfFirst { it == '/' || it == '\\' }.let { if (it < 0) rest.length else it }
    val hostAndPort = rest.substring(0, suffixStart)
    if (!hostAndPort.startsWith('[') && hostAndPort.indexOf(':') == hostAndPort.lastIndexOf(':')) return text
    val endpoint = parseServerEndpoint(hostAndPort)
    return prefix + formatServerEndpoint(endpoint.host, endpoint.port) + rest.substring(suffixStart)
}

fun targetsLocalListener(address: String, port: Int): Boolean {
    val direct = address.trim().removePrefix("[TCP]")
    if (direct.startsWith("get|") || direct.any { it == '/' || it == '\\' }) return false
    return runCatching {
        val endpoint = parseServerEndpoint(direct)
        if (endpoint.port != port) return false
        val host = endpoint.host
        if (host.equals("localhost", ignoreCase = true)) return true
        if (':' !in host && !host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return false
        val inet = InetAddress.getByName(host)
        inet.isLoopbackAddress || NetworkInterface.getByInetAddress(inet) != null
    }.getOrDefault(false)
}
