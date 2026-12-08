/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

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
