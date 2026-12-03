package io.github.rwpp.api.game

import java.io.IOException

/** No game socket was established. A room list may try a different transport. */
class RoomConnectTransportException(message: String) : IOException(message)
