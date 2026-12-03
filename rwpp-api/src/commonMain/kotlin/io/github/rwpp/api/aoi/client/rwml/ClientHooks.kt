package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.api.i18n.AoiText

internal object ClientHooks {
    @JvmStatic fun reject(): Nothing =
        throw UnsupportedOperationException(AoiText.text("veil.clienthooks.ec183b7c"))
}
