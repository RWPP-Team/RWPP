/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import io.github.rwpp.api.ui.navigation.ExtensionPage

/**
 * Attempts to host [page] in a dedicated platform Activity/window instead of stacking it inside
 * the launcher navigator. Returns true when the platform took ownership of opening the page.
 */
internal expect fun openExtensionPageInHostActivity(page: ExtensionPage): Boolean

/** True while a dedicated host Activity for an extension page is active on the back stack. */
internal expect fun hasActiveExtensionPageActivity(): Boolean
