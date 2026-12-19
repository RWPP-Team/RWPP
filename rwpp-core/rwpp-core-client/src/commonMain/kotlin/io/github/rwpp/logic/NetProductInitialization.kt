/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("HttpUrlsUsage")

package io.github.rwpp.logic

import io.github.rwpp.api.Initialization
import io.github.rwpp.api.config.ServerConfig
import io.github.rwpp.api.config.ServerType
import io.github.rwpp.api.net.Net
import io.github.rwpp.config.MultiplayerPreferences
import io.github.rwpp.net.Ipv6RoomDirectory
import io.github.rwpp.net.RcnRoomList
import org.koin.core.annotation.Single

/** Registers RWPP-only network behavior on top of the shared API network service. */
@Single(binds = [Initialization::class])
class NetProductInitialization(
    private val net: Net,
    private val multiplayerPreferences: MultiplayerPreferences,
) : Initialization {
    override fun init() {
        val serverConfigs = multiplayerPreferences.allServerConfig
        serverConfigs.removeAll(::isLegacyQRoomList)
        if (serverConfigs.none { it.name == OFFICIAL_ROOM_LIST_NAME }) {
            serverConfigs.add(officialRoomList)
        }
        net.roomListProvider[RcnRoomList.PROVIDER] = { RcnRoomList.fetch(net.client) }
        if (serverConfigs.none(RcnRoomList::matches)) {
            serverConfigs.add(RcnRoomList.config())
        }
        net.roomListProtocols[Ipv6RoomDirectory.PROVIDER] = Ipv6RoomDirectory
        val ipv6 = serverConfigs.firstOrNull(Ipv6RoomDirectory::matches)
            ?: Ipv6RoomDirectory.config()
        ipv6.name = Ipv6RoomDirectory.config().name
        // Older clients selected the built-in RWPP directory automatically. Remove that
        // persisted default during upgrade, while keeping every user-selected list intact.
        if (Ipv6RoomDirectory.matches(ipv6)) ipv6.useAsDefaultList = false
        serverConfigs.removeAll(Ipv6RoomDirectory::matches)
        serverConfigs.add(0, ipv6)
    }

    private companion object {
        const val OFFICIAL_ROOM_LIST_NAME = "Official Room List"
    }
}

/** Remove only the exact built-in Q Room List entry; labels alone are user-editable data. */
private fun isLegacyQRoomList(config: ServerConfig): Boolean =
    config.name == "Q Room List" &&
            config.ip.isEmpty() &&
            config.type == ServerType.RoomList &&
            !config.editable &&
            config.customRoomListProvider == "qRoomListProvider" &&
            config.customRoomHostProtocol == "QN"

private val officialRoomList: ServerConfig
    get() = ServerConfig(
        "http://gs1.corrodinggames.com/masterserver/1.4/interface?action=list&game_version=176&game_version_beta=false;http://gs4.corrodinggames.net/masterserver/1.4/interface?action=list&game_version=176&game_version_beta=false",
        "Official Room List",
        ServerType.RoomList,
        editable = false,
        customRoomHostProtocol = "RCN",
    )
