package io.github.rwpp.api.aoi.client.rwml

import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.core.AssetSource
import io.github.rwpp.api.aoi.core.DiskAssetSource
import io.github.rwpp.api.event.EventOwner

internal fun installBuiltInAoi(context: ExtensionContext, owner: EventOwner) {
    val rwml = Rwml.get()
    rwml?.ui()?.messages()?.let { owner.own(AoiText.bind(it)) }
    val dataDirectory = context.dataDirectory().toAbsolutePath()
    val gameDirectory = rwml?.gameBoot()?.context()?.directory() ?: dataDirectory.parent.parent
    val disk = DiskAssetSource(gameDirectory.resolve("assets"))
    val host = context.gameAssets()
    val assets = AssetSource { name -> disk.read(name) ?: runCatching { host.read(name) }.getOrNull() }
    AoiRoomMaps.install(owner, assets, dataDirectory.resolve("aoi-terrain"))
    AoiUnitCatalog.install(owner)
    ProtectedNativeRuntime.install(owner)
}
