/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.room

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.net.formatServerEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

data class RoomNetworkAddresses(val local: Boolean, val ipv4: List<String>, val ipv6: List<String>)

suspend fun readRoomNetworkAddresses(publishedEndpoint: String?): RoomNetworkAddresses? {
    val network = GameEngine.getInstance()?.networkEngine ?: return null
    if (network.isServer && !network.usingRelayServer) {
        val port = network.networkPort
        return withContext(Dispatchers.IO) {
            roomNetworkAddresses(
                local = true,
                addresses = localRoomAddresses(),
                port = port,
                publishedEndpoint = publishedEndpoint,
                preferredRoutedIpv6 = probeDefaultRouteIpv6(),
            )
        }
    }
    val socket = network.lastConnectedSocket ?: return null
    val remote = socket.inetAddress ?: return null
    return roomNetworkAddresses(false, listOf(remote), socket.port)
}

private fun localRoomAddresses(): List<InetAddress> = try {
    NetworkInterface.getNetworkInterfaces()?.asSequence()
        ?.filter { it.isUp && !it.isLoopback }
        ?.sortedBy { interfacePriority(it) }
        ?.flatMap { it.inetAddresses.asSequence() }
        ?.filter { !it.isLoopbackAddress && !it.isAnyLocalAddress && !it.isMulticastAddress }
        ?.toList().orEmpty()
} catch (_: SocketException) {
    emptyList()
} catch (_: SecurityException) {
    emptyList()
}

private fun interfacePriority(iface: NetworkInterface): Int {
    val name = "${iface.name.orEmpty()} ${iface.displayName.orEmpty()}".lowercase()
    val virtualOrTunnel = iface.isVirtual || iface.isPointToPoint ||
        name.contains("virtual") || name.contains("vmware") || name.contains("vbox") ||
        name.contains("hyper-v") || name.contains("wsl") || name.contains("docker") ||
        name.contains("veth") || name.contains("loopback") || name.contains("teredo") ||
        name.contains("isatap") || name.contains("tailscale") || name.contains("zerotier") ||
        name.contains("wireguard") || name.contains("clash") || name.contains("mihomo") ||
        name.contains("sing-box") || name.contains("v2ray") || name.contains("tun") ||
        name.contains("tap") || name.contains("wg") || name.contains("utun")
    if (virtualOrTunnel) return 2
    val physical = name.contains("wi-fi") || name.contains("wifi") || name.contains("wlan") ||
        name.contains("ethernet") || name.contains("eth") || name.contains("en") ||
        name.contains("rmnet") || name.contains("ccmni") || name.contains("cellular")
    return if (physical) 0 else 1
}

private fun probeDefaultRouteIpv6(): Inet6Address? {
    val targets = arrayOf("2400:3200::1", "2001:4860:4860::8888")
    for (host in targets) {
        val local = runCatching {
            val remote = InetAddress.getByName(host) as? Inet6Address ?: return@runCatching null
            DatagramSocket().use { socket ->
                socket.connect(remote, 53)
                socket.localAddress as? Inet6Address
            }
        }.getOrNull()
        if (local != null && local.isPublicRoomAddress()) return local
    }
    return null
}

fun roomNetworkAddresses(
    local: Boolean,
    addresses: List<InetAddress>,
    port: Int,
    publishedEndpoint: String? = null,
    preferredRoutedIpv6: Inet6Address? = null,
): RoomNetworkAddresses {
    val ipv4 = addresses.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
    val ipv6 = addresses.filterIsInstance<Inet6Address>().filter(Inet6Address::isPublicRoomAddress)
        .mapNotNull { it.hostAddress?.substringBefore('%') }.distinct().map { formatServerEndpoint(it, port) }
    val preferred = if (local) publishedEndpoint?.let { normalizePublishedIpv6Endpoint(it, port) } else null
    val routed = if (local) preferredRoutedIpv6?.takeIf(Inet6Address::isPublicRoomAddress)
        ?.hostAddress?.substringBefore('%')?.let { formatServerEndpoint(it, port) } else null
    val orderedIpv6 = when {
        publishedEndpoint != null && preferred != null && preferred in ipv6 ->
            listOf(publishedEndpoint) + ipv6.filterNot { it == preferred }
        routed != null && routed in ipv6 ->
            listOf(routed) + ipv6.filterNot { it == routed }
        else -> ipv6
    }
    return RoomNetworkAddresses(local, ipv4.distinct().map { formatServerEndpoint(it, port) },
        orderedIpv6)
}

private fun normalizePublishedIpv6Endpoint(endpoint: String, port: Int): String? {
    val suffix = "]:$port"
    if (!endpoint.startsWith('[') || !endpoint.endsWith(suffix)) return null
    val host = endpoint.removePrefix("[").removeSuffix(suffix)
    if (':' !in host || host.any { it == '%' || it == '[' || it == ']' }) return null
    val address = runCatching { InetAddress.getByName(host) as? Inet6Address }.getOrNull()
    return address?.hostAddress?.let { formatServerEndpoint(it, port) }
}

fun Inet6Address.isPublicRoomAddress(): Boolean {
    val bytes = address
    val first = ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
    val second = ((bytes[2].toInt() and 255) shl 8) or (bytes[3].toInt() and 255)
    return (first and 0xe000) == 0x2000 && (first != 0x2001 || second >= 0x0200 && second != 0x0db8) &&
        first != 0x2002 && first != 0x3ffe && (first != 0x3fff || second >= 0x1000)
}

fun joinServerAddressInput(raw: String): String = if ('\n' in raw || '\r' in raw) {
    raw.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
} else raw

