/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.net.transport

/** KCP protocol facade; the installed platform owns sockets and execution. */
class KcpClientTransport(
    config: TransportConfig,
    host: String,
    messages: TransportMessages = TransportMessages.DEFAULT,
) : ClientTransport by TransportRuntime.backend.kcpClient(config, host, messages)
