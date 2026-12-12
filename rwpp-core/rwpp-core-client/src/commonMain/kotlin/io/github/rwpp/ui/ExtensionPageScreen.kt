/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.ui.aero.AeroMenuButton
import io.github.rwpp.api.ui.navigation.ExtensionPage
import io.github.rwpp.api.ui.navigation.ExtensionPages
import io.github.rwpp.api.ui.navigation.LocalScreenNavigator
import io.github.rwpp.api.ui.navigation.Screen
import io.github.rwpp.generated.Res
import io.github.rwpp.generated.extension_30
import org.jetbrains.compose.resources.painterResource

/** Hosts one extension-owned page on the RWPP navigation stack. */
class ExtensionPageScreen(val page: ExtensionPage) : Screen {
    @Composable
    override fun Content() {
        val navigator = LocalScreenNavigator.current
        val pages by ExtensionPages.pages.collectAsState()
        val registered = pages.any { it === page }
        LaunchedEffect(registered) {
            // The owning extension unloaded: its composables must not keep running.
            if (!registered && navigator.current === this@ExtensionPageScreen) navigator.pop()
        }
        if (registered) page.content { if (navigator.current === this@ExtensionPageScreen) navigator.pop() }
    }
}

/** Menu buttons for every page contributed by loaded extensions. */
@Composable
internal fun ExtensionPageMenuButtons() {
    val navigator = LocalScreenNavigator.current
    val pages by ExtensionPages.pages.collectAsState()
    for (page in pages) {
        val title = runCatching { page.title() }
            .onFailure { logger().warn("Extension page {} title failed", page.id, it) }
            .getOrDefault(page.id)
        AeroMenuButton(
            title = title,
            subTitle = page.subtitle.uppercase(),
            iconVector = page.icon,
            iconPainter = if (page.icon == null) painterResource(Res.drawable.extension_30) else null,
            onClick = {
                if (!openExtensionPageInHostActivity(page)) {
                    navigator.push(ExtensionPageScreen(page))
                }
            },
            accentColor = page.accentColor ?: MaterialTheme.colorScheme.secondary,
        )
    }
}
