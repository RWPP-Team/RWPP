/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.net.transport

/** TCP fallback facade; I/O is supplied by the client or server backend. */
class TcpClientTransport(
    config: TransportConfig,
    host: String,
    connectTimeoutMillis: Int = 1500,
    messages: TransportMessages = TransportMessages.DEFAULT,
) : ClientTransport by TransportRuntime.backend.tcpClient(config, host, connectTimeoutMillis, messages)
