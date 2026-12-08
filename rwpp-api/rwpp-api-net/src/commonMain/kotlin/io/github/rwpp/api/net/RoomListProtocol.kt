/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.net

import kotlinx.coroutines.flow.Flow
import okhttp3.OkHttpClient

/** A live directory that accepts publication of a directly hosted game. */
interface RoomListProtocol {
    fun watch(client: OkHttpClient): Flow<RoomListUpdate>

    /** A null snapshot pauses publication until the native room accepts joins again. */
    fun publish(client: OkHttpClient, room: suspend () -> HostedRoomSnapshot?): Flow<RoomPublicationStatus>

    fun publishRelay(client: OkHttpClient, room: suspend () -> HostedRoomSnapshot?): Flow<RoomPublicationStatus> =
        throw UnsupportedOperationException("Relay directory publication is unavailable")
}

data class HostedRoomSnapshot @JvmOverloads constructor(
    val port: Int,
    val version: Int,
    val name: String,
    val map: String,
    val players: Int,
    val maxPlayers: Int,
    val password: Boolean,
    val relayRoom: String? = null,
)

sealed interface RoomListUpdate {
    data object Connecting : RoomListUpdate
    data object Retrying : RoomListUpdate
    data object Limited : RoomListUpdate
    data class Listed(val rooms: List<RoomDescription>) : RoomListUpdate
}

sealed interface RoomPublicationStatus {
    data object Connecting : RoomPublicationStatus
    data object Paused : RoomPublicationStatus
    data object Retrying : RoomPublicationStatus
    data object Limited : RoomPublicationStatus
    data object NoPublicIpv6 : RoomPublicationStatus
    data object Ipv6DnsUnavailable : RoomPublicationStatus
    data object Ipv6ConnectionUnavailable : RoomPublicationStatus
    data object SourceAddressRejected : RoomPublicationStatus
    data object RegistrationRejected : RoomPublicationStatus
    data class Published(val endpoint: String) : RoomPublicationStatus
}
