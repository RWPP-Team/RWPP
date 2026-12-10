/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.api.ui.core.LocalWindowManager
import io.github.rwpp.api.ui.navigation.LocalScreenNavigator
import io.github.rwpp.api.ui.navigation.Screen
import io.github.rwpp.api.ui.scrollbar.LazyVerticalGridScrollbar
import io.github.rwpp.generated.Res
import io.github.rwpp.generated.download
import io.github.rwpp.net.RcnMapClient
import io.github.rwpp.net.RcnMapItem
import io.github.rwpp.net.downloadRcnMap
import io.github.rwpp.sound.Sounds
import io.github.rwpp.widget.v2.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject
import org.koin.core.annotation.Single

private val RcnMapTypeValues = listOf("", "pvp", "pve")
private val RcnPlayerCountValues = listOf("", "2", "4", "6", "8", "10", "other")

@Single
class ResourceBrowserScreen : Screen {
    @Composable
    override fun Content() {
        val navigator = LocalScreenNavigator.current
        val scope = rememberCoroutineScope()
        val net = koinInject<Net>()
        val compact = usesCompactSelectionLayout(LocalWindowManager.current)

        var showTransfer by remember { mutableStateOf(false) }
        var progress by remember { mutableStateOf<Float?>(null) }
        var downloadError by remember { mutableStateOf<String?>(null) }
        var installed by remember { mutableStateOf(false) }
        var transferJob by remember { mutableStateOf<Job?>(null) }

        var isLoading by remember { mutableStateOf(false) }
        var page by remember { mutableIntStateOf(1) }
        var selectedMapTypeIndex by remember { mutableIntStateOf(0) }
        var selectedPlayerCountIndex by remember { mutableIntStateOf(0) }
        var retry by remember { mutableIntStateOf(0) }
        var canLoadMore by remember { mutableStateOf(false) }
        var totalMaps by remember { mutableIntStateOf(0) }
        var guardToken by remember { mutableStateOf("") }
        var searchError by remember { mutableStateOf<String?>(null) }
        var keyword by remember { mutableStateOf("") }
        var searchInput by remember { mutableStateOf("") }
        val allMaps = remember { SnapshotStateList<RcnMapItem>() }

        val mapType = RcnMapTypeValues.getOrElse(selectedMapTypeIndex) { "" }
        val playerCount = RcnPlayerCountValues.getOrElse(selectedPlayerCountIndex) { "" }

        fun submitSearch() {
            keyword = searchInput.trim()
            page = 1
            allMaps.clear()
            retry++
        }

        fun selectMapType(index: Int) {
            if (selectedMapTypeIndex != index) {
                allMaps.clear()
                page = 1
                selectedMapTypeIndex = index
            }
        }

        fun selectPlayerCount(index: Int) {
            if (selectedPlayerCountIndex != index) {
                allMaps.clear()
                page = 1
                selectedPlayerCountIndex = index
            }
        }

        fun startDownload(item: RcnMapItem) {
            if (showTransfer) return
            progress = null
            downloadError = null
            installed = false
            showTransfer = true
            transferJob = scope.launch {
                try {
                    net.downloadRcnMap(item, guardToken) { progress = it }
                    installed = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    downloadError = failure.message?.takeIf(String::isNotBlank)
                        ?: readI18n("rwpp.browser.transferFailed")
                }
            }
        }

        LaunchedEffect(keyword, page, mapType, playerCount, retry) {
            if (page == 1) {
                allMaps.clear()
                totalMaps = 0
            }
            searchError = null
            canLoadMore = false
            isLoading = true
            try {
                val result = RcnMapClient.load(
                    baseClient = net.client,
                    page = page,
                    nameKey = keyword,
                    mapType = mapType,
                    playerCount = playerCount,
                )
                if (result.guardToken.isNotEmpty()) {
                    guardToken = result.guardToken
                }
                if (result.error.isNotEmpty()) {
                    searchError = result.error
                } else {
                    if (result.total > 0) {
                        totalMaps = result.total
                    }
                    val known = allMaps.mapTo(hashSetOf(), RcnMapItem::stableKey)
                    val fresh = result.items.filter { known.add(it.stableKey) }
                    allMaps.addAll(fresh)
                    canLoadMore = result.hasMore && fresh.isNotEmpty()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                searchError = failure.message?.takeIf(String::isNotBlank)
                    ?: readI18n("rwpp.browser.transferFailed")
            } finally {
                isLoading = false
            }
        }

        if (showTransfer) {
            val percentage = progress
            val done = installed || downloadError != null
            AnimatedAlertDialog(
                visible = true,
                onDismissRequest = {
                    showTransfer = false
                    transferJob = null
                },
                onDismissStarted = { transferJob?.cancel() },
            ) { dismiss ->
                LaunchedEffect(installed) {
                    if (installed) dismiss()
                }
                AeroPanel(
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .fillMaxWidth(0.92f)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        AeroHeader(
                            title = "DATA TRANSFER",
                            tag = if (downloadError != null) "ERROR" else if (done) "COMPLETE" else "DOWNLOADING",
                            color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                        )

                        Text(
                            text = downloadError ?: when {
                                done -> readI18n("rwpp.browser.resourceAcquired")
                                percentage == null -> readI18n("rwpp.browser.downloading")
                                else -> readI18n("rwpp.browser.downloadProgress", (percentage * 100).toInt())
                            },
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )

                        if (downloadError == null) {
                            val progressBar = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                            if (percentage == null) LinearProgressIndicator(modifier = progressBar)
                            else LinearProgressIndicator(progress = { percentage }, modifier = progressBar)
                        }

                        AeroButton(
                            text = readI18n(if (done) "rwpp.common.close" else "rwpp.common.cancel").uppercase(),
                            onClick = dismiss
                        )
                    }
                }
            }
        }

        val mapTypeLabels = remember {
            listOf(
                readI18n("rwpp.browser.filterAll"),
                readI18n("rwpp.browser.mapTypePvp"),
                readI18n("rwpp.browser.mapTypePve"),
            )
        }
        val playerCountLabels = remember {
            listOf(
                readI18n("rwpp.browser.filterAll"),
                "2P",
                "4P",
                "6P",
                "8P",
                "10P",
                readI18n("rwpp.browser.playerCountOther"),
            )
        }

        val headerBar: @Composable () -> Unit = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AeroHeader(
                    title = "RCN MAP LIBRARY",
                    tag = "RCN MAPS",
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                AeroButton(
                    text = readI18n("rwpp.common.exit"),
                    isDanger = true,
                    onClick = { navigator.pop() },
                    clickSound = Sounds.closePopup,
                    modifier = Modifier.width(100.dp)
                )
            }
        }

        val searchField: @Composable (Modifier) -> Unit = { modifier ->
            AeroTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                placeholder = readI18n("rwpp.browser.search"),
                modifier = modifier,
                leadingIcon = {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    AeroIconButton(
                        painter = rememberVectorPainter(Icons.AutoMirrored.Filled.ArrowForward),
                        size = 28.dp,
                        iconSize = 14.dp,
                        onClick = ::submitSearch,
                    )
                }
            )
        }

        val listFooter: @Composable () -> Unit = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                } else if (searchError != null) {
                    Text(
                        text = searchError.orEmpty(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AeroButton(
                        text = readI18n("rwpp.browser.retrySearch"),
                        modifier = Modifier.width(200.dp),
                        onClick = { retry++ }
                    )
                } else if (canLoadMore) {
                    AeroButton(
                        text = readI18n("rwpp.browser.loadMore"),
                        modifier = Modifier.width(200.dp),
                        onClick = { page++ }
                    )
                } else if (allMaps.isEmpty()) {
                    Text(
                        readI18n("rwpp.browser.noResults"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        AeroPanel(
            modifier = Modifier.fillMaxSize().padding(10.dp)
        ) {
            ResponsiveSelectionBody(
                compact = compact,
                modifier = Modifier.fillMaxSize().padding(12.dp),
                compactContent = {
                    item(key = "rcn-map-header") {
                        headerBar()
                    }
                    item(key = "rcn-map-filters") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ResponsiveFilterChoices(
                                label = readI18n("rwpp.browser.mapType"),
                                items = mapTypeLabels,
                                selectedIndex = selectedMapTypeIndex,
                                onItemSelected = ::selectMapType,
                            )
                            ResponsiveFilterChoices(
                                label = readI18n("rwpp.browser.playerCount"),
                                items = playerCountLabels,
                                selectedIndex = selectedPlayerCountIndex,
                                onItemSelected = ::selectPlayerCount,
                            )
                            searchField(Modifier.fillMaxWidth())
                            if (totalMaps > 0) {
                                Text(
                                    text = readI18n("rwpp.browser.totalMaps", totalMaps),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            AeroDivider(modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                    items(
                        items = allMaps,
                        key = { it.stableKey },
                    ) { item ->
                        RcnMapCard(
                            item = item,
                            onOpenPreview = { url -> net.openUriInBrowser(url) },
                            onDownload = { startDownload(item) },
                        )
                    }
                    item(key = "rcn-map-footer") {
                        listFooter()
                    }
                },
                desktopContent = {
                    Column(modifier = Modifier.fillMaxSize()) {
                        headerBar()

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AeroDropdownMenu(
                                label = readI18n("rwpp.browser.mapType"),
                                items = mapTypeLabels,
                                selectedIndex = selectedMapTypeIndex,
                                onItemSelected = ::selectMapType,
                                modifier = Modifier.weight(0.25f),
                            )

                            AeroDropdownMenu(
                                label = readI18n("rwpp.browser.playerCount"),
                                items = playerCountLabels,
                                selectedIndex = selectedPlayerCountIndex,
                                onItemSelected = ::selectPlayerCount,
                                modifier = Modifier.weight(0.25f),
                            )

                            searchField(Modifier.weight(0.5f))
                        }

                        if (totalMaps > 0) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = readI18n("rwpp.browser.totalMaps", totalMaps),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        AeroDivider(modifier = Modifier.padding(vertical = 8.dp))

                        val state = rememberLazyGridState()
                        LazyVerticalGridScrollbar(
                            state = state,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            LazyVerticalGrid(
                                state = state,
                                columns = GridCells.Adaptive(300.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(
                                    items = allMaps,
                                    key = { it.stableKey }
                                ) { item ->
                                    RcnMapCard(
                                        item = item,
                                        onOpenPreview = { url -> net.openUriInBrowser(url) },
                                        onDownload = { startDownload(item) },
                                    )
                                }

                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    listFooter()
                                }
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun RcnMapCard(
    item: RcnMapItem,
    onOpenPreview: (String) -> Unit,
    onDownload: () -> Unit,
) {
    AeroPanel(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                val previewModel = item.thumbnailUrl.ifEmpty { item.imageUrl }.ifEmpty { null }
                AsyncImage(
                    imageLoader = io.github.rwpp.api.ui.coil.rwppImageLoader(),
                    model = previewModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = item.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (item.author.isNotEmpty()) {
                    Text(
                        text = item.author,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (item.tags.isNotEmpty()) {
                    Text(
                        text = item.tags.joinToString(" · "),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                item.downloadCount?.let { count ->
                    Text(
                        text = readI18n("rwpp.browser.downloadCount", count),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val externalUrl = item.imageUrl
                    .takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
                if (externalUrl != null) {
                    AeroIconButton(
                        painter = rememberVectorPainter(Icons.Default.Home),
                        size = 32.dp,
                        iconSize = 16.dp,
                        contentDescription = readI18n("rwpp.browser.openPreviewImage"),
                        onClick = { onOpenPreview(externalUrl) }
                    )
                }

                if (item.canDownload) {
                    AeroIconButton(
                        painter = painterResource(Res.drawable.download),
                        size = 32.dp,
                        iconSize = 16.dp,
                        contentDescription = readI18n("rwpp.browser.downloadResource"),
                        onClick = onDownload,
                    )
                }
            }
        }
    }
}
