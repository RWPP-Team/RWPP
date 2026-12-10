/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import io.github.rwpp.api.extension.*
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.api.ui.core.LocalWindowManager
import io.github.rwpp.api.ui.core.UiSounds
import io.github.rwpp.api.ui.core.WindowManager

internal fun extensionSurfaceHudId(key: ExtensionSurfaceKey): String = "ext_surface:${key.id}"

internal fun resolveSurfaceText(key: String?, fallback: String): String {
    if (key == null) return fallback
    val localized = runCatching { readI18n(key) }.getOrNull()
    return localized?.takeIf { it.isNotBlank() && it != key } ?: fallback
}

@Composable
internal fun ExtensionSurfaceHudWidget(
    key: ExtensionSurfaceKey,
    surface: ExtensionSurfaceState,
    selectedUnit: NativeUnit?,
    editing: Boolean,
    visible: Boolean,
    onOpenDialog: () -> Unit,
) {
    if (!visible && !editing) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val launcher = surface.launcher
        if (launcher != null || editing) {
            val shape = io.github.rwpp.api.ui.theme.LocalRwppThemeStyle.current.shapes.control
            val accent = launcher?.alertColorArgb?.let(::Color) ?: MaterialTheme.colorScheme.primary
            val interactionSource = remember { MutableInteractionSource() }
            AeroPanel(
                modifier = Modifier.fillMaxWidth().clip(shape).clickable(
                    enabled = !editing && surface.dialog != null,
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = {
                        UiSounds.playSound(UiSounds.openPopup)
                        onOpenDialog()
                    },
                )
            ) {
                Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(4.dp, 16.dp).background(accent))
                        Text(
                            text = launcher?.let { resolveSurfaceText(it.titleKey, it.title) }
                                ?: resolveSurfaceText(surface.hudLabelKey, surface.hudLabel),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val hint = launcher?.hotkeyHint
                        if (!hint.isNullOrBlank()) {
                            Text(
                                text = hint,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        val badge = launcher?.badgeCount ?: 0
                        if (badge > 0) {
                            Box(
                                Modifier
                                    .background(Color(0xffff5f6d).copy(alpha = 0.9f))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = badge.toString(),
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                    val miniBar = launcher?.miniBar.orEmpty()
                    if (miniBar.isNotEmpty()) {
                        SegmentedBarStrip(miniBar, heightDp = 5)
                    }
                }
            }
        }

        if (!editing && surface.notifications.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                for (card in surface.notifications) key(card.id) {
                    SurfaceNotificationCard(key, card)
                }
            }
        }

        val strip = surface.unitStrip
        if (!editing && strip != null && selectedUnit != null && selectedUnit.id == strip.unitId) {
            SurfaceUnitStripCard(key, strip, onOpenDialog = if (surface.dialog != null) onOpenDialog else null)
        }
    }
}

@Composable
private fun SurfaceNotificationCard(surfaceKey: ExtensionSurfaceKey, card: HudNotificationCard) {
    val accent = Color(card.accentColorArgb)
    AeroPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(3.dp, 26.dp).background(accent))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = resolveSurfaceText(card.titleKey, card.title),
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (card.subtitle.isNotEmpty() || card.subtitleKey != null) {
                        Text(
                            text = resolveSurfaceText(card.subtitleKey, card.subtitle),
                            color = accent,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val progress = card.progress
            if (progress != null) {
                Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.12f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(accent))
                }
            }
            if (card.actions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (action in card.actions) key(action.id) {
                        SurfaceActionButton(surfaceKey, action)
                    }
                }
            }
        }
    }
}

@Composable
private fun SurfaceUnitStripCard(
    surfaceKey: ExtensionSurfaceKey,
    strip: HudUnitStrip,
    onOpenDialog: (() -> Unit)?,
) {
    val accent = Color(strip.accentColorArgb)
    AeroPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(4.dp, 18.dp).background(accent))
                Text(
                    text = strip.title,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = resolveSurfaceText(strip.statusKey, strip.status),
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (strip.actions.isNotEmpty() || onOpenDialog != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (action in strip.actions) key(action.id) {
                        SurfaceActionButton(surfaceKey, action)
                    }
                    if (onOpenDialog != null) {
                        AeroButton(
                            text = resolveSurfaceText(strip.openPanelLabelKey, strip.openPanelLabel),
                            onClick = onOpenDialog,
                            accentColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExtensionSurfaceModalDialog(
    key: ExtensionSurfaceKey?,
    onDismiss: () -> Unit,
) {
    if (key == null) {
        AnimatedAlertDialog(visible = false, onDismissRequest = onDismiss) {}
        return
    }
    val surface = ExtensionSurfaces.surfaces.collectAsState().value[key]
    val dialog = surface?.dialog
    AnimatedAlertDialog(visible = dialog != null, onDismissRequest = onDismiss) { dismiss ->
        if (dialog == null) return@AnimatedAlertDialog
        var selectedTabIndex by remember(key, dialog.tabs.map { it.id }) { mutableIntStateOf(0) }
        val safeTabIndex = selectedTabIndex.coerceIn(0, (dialog.tabs.size - 1).coerceAtLeast(0))
        val isSmall = LocalWindowManager.current == WindowManager.Small

        AeroPanel(
            Modifier
                .widthIn(max = 920.dp)
                .fillMaxWidth(if (isSmall) 0.96f else 0.92f)
                .fillMaxHeight(if (isSmall) 0.88f else 0.84f)
        ) {
            Column(Modifier.fillMaxSize().padding(if (isSmall) 10.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AeroHeaderWithCloseButton(resolveSurfaceText(dialog.titleKey, dialog.title), onDismissRequest = dismiss)

                val toggle = dialog.headerToggle
                if (dialog.tabs.size > 1 || toggle != null) {
                    val tabTitles = dialog.tabs.map { resolveSurfaceText(it.titleKey, it.title) }
                    if (isSmall) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (dialog.tabs.size > 1) {
                                AeroTabRow(
                                    selectedTabIndex = safeTabIndex,
                                    tabs = tabTitles,
                                    onTabSelected = { selectedTabIndex = it },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (toggle != null) {
                                AeroToggleTile(
                                    label = resolveSurfaceText(toggle.labelKey, toggle.label),
                                    checked = toggle.checked,
                                    onCheckedChange = { ExtensionSurfaces.dispatch(key, toggle.id) },
                                )
                            }
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (dialog.tabs.size > 1) {
                                AeroTabRow(
                                    selectedTabIndex = safeTabIndex,
                                    tabs = tabTitles,
                                    onTabSelected = { selectedTabIndex = it },
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            if (toggle != null) {
                                AeroToggleTile(
                                    label = resolveSurfaceText(toggle.labelKey, toggle.label),
                                    checked = toggle.checked,
                                    onCheckedChange = { ExtensionSurfaces.dispatch(key, toggle.id) },
                                )
                            }
                        }
                    }
                }

                val activeTab = dialog.tabs.getOrNull(safeTabIndex)
                if (activeTab != null) {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(activeTab.blocks, key = { it.id }) { block ->
                            when (block) {
                                is PanelBlock.SegmentedBarBlock -> SegmentedBarCard(block)
                                is PanelBlock.NoticeBlock -> NoticeBanner(block)
                                is PanelBlock.SectionCardBlock -> SectionCard(key, block, isSmall)
                                is PanelBlock.FeedBlock -> FeedCard(block)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentedBarStrip(segments: List<BarSegment>, heightDp: Int) {
    val total = segments.sumOf { it.fraction.toDouble() }.toFloat().coerceAtLeast(0.0001f)
    Row(
        Modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .background(Color.White.copy(alpha = 0.08f)),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        for (segment in segments) {
            val weight = (segment.fraction / total).coerceAtLeast(0.01f)
            Box(Modifier.weight(weight).fillMaxHeight().background(Color(segment.colorArgb)))
        }
    }
}

@Composable
private fun SegmentedBarCard(block: PanelBlock.SegmentedBarBlock) {
    val shape = io.github.rwpp.api.ui.theme.LocalRwppThemeStyle.current.shapes.compact
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), shape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = resolveSurfaceText(block.titleKey, block.title),
            color = MaterialTheme.colorScheme.primary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
        if (block.segments.isNotEmpty()) {
            SegmentedBarStrip(block.segments, heightDp = 10)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (segment in block.segments) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(8.dp).background(Color(segment.colorArgb)))
                        Text(
                            text = resolveSurfaceText(segment.labelKey, segment.label),
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
        if (block.notice.isNotEmpty() || block.noticeKey != null) {
            val color = block.noticeColorArgb?.let(::Color) ?: Color(0xffffd76f)
            Text(
                text = resolveSurfaceText(block.noticeKey, block.notice),
                color = color,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun NoticeBanner(block: PanelBlock.NoticeBlock) {
    val accent = block.accentColorArgb?.let(::Color) ?: MaterialTheme.colorScheme.primary
    Row(
        Modifier
            .fillMaxWidth()
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.4f))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(3.dp, 18.dp).background(accent))
        Text(
            text = resolveSurfaceText(block.textKey, block.text),
            color = Color.White,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun SectionCard(surfaceKey: ExtensionSurfaceKey, block: PanelBlock.SectionCardBlock, isSmall: Boolean) {
    val accent = block.accentColorArgb?.let(::Color) ?: MaterialTheme.colorScheme.primary
    val shape = io.github.rwpp.api.ui.theme.LocalRwppThemeStyle.current.shapes.compact
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.4f))
            .border(1.dp, accent.copy(alpha = 0.35f), shape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(4.dp, 22.dp).background(accent))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = resolveSurfaceText(block.titleKey, block.title),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (block.badge.isNotEmpty() || block.badgeKey != null) {
                        val badgeColor = block.badgeColorArgb?.let(::Color) ?: accent
                        Box(
                            Modifier
                                .background(badgeColor.copy(alpha = 0.2f))
                                .border(1.dp, badgeColor.copy(alpha = 0.6f))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = resolveSurfaceText(block.badgeKey, block.badge),
                                color = badgeColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (block.subtitle.isNotEmpty() || block.subtitleKey != null) {
                    Text(
                        text = resolveSurfaceText(block.subtitleKey, block.subtitle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
            }
            if (!isSmall && block.headerActions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (action in block.headerActions) key(action.id) {
                        SurfaceActionButton(surfaceKey, action)
                    }
                }
            }
        }
        if (isSmall && block.headerActions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (action in block.headerActions) key(action.id) {
                    SurfaceActionButton(surfaceKey, action)
                }
            }
        }

        for (row in block.rows) key(row.id) {
            val rowAccent = row.accentColorArgb?.let(::Color) ?: accent
            val canToggle = row.collapsibleActions && row.actions.isNotEmpty()
            var expanded by remember(row.id) { mutableStateOf(row.initiallyExpanded || !row.collapsibleActions) }
            val rowInteraction = remember { MutableInteractionSource() }
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.22f))
                    .let { mod ->
                        if (canToggle) {
                            mod.clickable(
                                interactionSource = rowInteraction,
                                indication = null,
                                onClick = {
                                    UiSounds.playSound(UiSounds.select2)
                                    expanded = !expanded
                                },
                            )
                        } else mod
                    }
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(4.dp, 20.dp).background(rowAccent))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = resolveSurfaceText(row.titleKey, row.title),
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (row.badge.isNotEmpty() || row.badgeKey != null) {
                                val badgeColor = row.badgeColorArgb?.let(::Color) ?: rowAccent
                                Text(
                                    text = resolveSurfaceText(row.badgeKey, row.badge),
                                    color = badgeColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        if (row.subtitle.isNotEmpty() || row.subtitleKey != null) {
                            Text(
                                text = resolveSurfaceText(row.subtitleKey, row.subtitle),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    if (canToggle) {
                        Text(
                            text = if (expanded) "▾" else "▸",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (row.actions.isNotEmpty()) {
                    AnimatedVisibility(visible = expanded || !canToggle) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            for (action in row.actions) key(action.id) {
                                SurfaceActionButton(surfaceKey, action)
                            }
                        }
                    }
                }
            }
        }

        if (block.footerActions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (action in block.footerActions) key(action.id) {
                    SurfaceActionButton(surfaceKey, action)
                }
            }
        }
    }
}

@Composable
private fun FeedCard(block: PanelBlock.FeedBlock) {
    val shape = io.github.rwpp.api.ui.theme.LocalRwppThemeStyle.current.shapes.compact
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.35f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f), shape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = resolveSurfaceText(block.titleKey, block.title),
            color = MaterialTheme.colorScheme.primary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
        for (entry in block.entries) key(entry.id) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Text(
                    text = entry.timestamp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = entry.text,
                    color = entry.colorArgb?.let(::Color) ?: Color.White.copy(alpha = 0.9f),
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SurfaceActionButton(surfaceKey: ExtensionSurfaceKey, action: SurfaceAction) {
    val color = action.accentColorArgb?.let(::Color) ?: MaterialTheme.colorScheme.primary
    val text = resolveSurfaceText(action.labelKey, action.label)
    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(onSurface = color, onSurfaceVariant = color)) {
        AeroButton(
            text = text,
            onClick = { ExtensionSurfaces.dispatch(surfaceKey, action.id) },
            accentColor = color,
            enabled = action.enabled,
        )
    }
}
