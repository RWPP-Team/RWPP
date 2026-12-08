/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.net.transport

/** Server facade; host implementations supply listening and worker management. */
class TcpServerTransport(config: TransportConfig, banner: TransportBanner? = null) : CountedServerTransport {
    private val delegate = TransportRuntime.backend.tcpServer(config, banner)
    override val localAddress: TransportAddress? get() = delegate.localAddress
    override val peerCount: Int get() = (delegate as? CountedServerTransport)?.peerCount ?: 0
    override fun start(listener: TransportListener) = delegate.start(listener)
    override fun close() = delegate.close()
}
