/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game

import java.io.IOException

/** No game socket was established. A room list may try a different transport. */
class RoomConnectTransportException(message: String) : IOException(message)
