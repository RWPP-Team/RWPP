/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.api.ui.core.generalProportion
import io.github.rwpp.api.ui.platform.readPainterByBytes

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.AppContext
import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.api.config.ServerConfig
import io.github.rwpp.api.config.ServerType
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.LoadingContext
import io.github.rwpp.api.game.RoomConnectTransportException
import io.github.rwpp.api.game.RoomJoinTimeoutException
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.RoomDescription
import io.github.rwpp.api.net.isRcnRoomCode
import io.github.rwpp.api.net.RoomListUpdate
import io.github.rwpp.api.net.RoomPublicationStatus
import io.github.rwpp.net.Ipv6RoomDirectory
import io.github.rwpp.net.p2p.GuestGameTunnel
import io.github.rwpp.api.net.sorted
import io.github.rwpp.api.server.ServerData
import io.github.rwpp.api.server.ServerInfoQuery
import io.github.rwpp.api.server.SocketServerInfoQuery
import io.github.rwpp.appKoin
import io.github.rwpp.config.Blacklist
import io.github.rwpp.config.Blacklists
import io.github.rwpp.config.MultiplayerPreferences
import io.github.rwpp.config.Settings
import io.github.rwpp.data.ComposeServerData
import io.github.rwpp.gameVersion
import io.github.rwpp.game.room.joinServerAddressInput
import io.github.rwpp.generated.Res
import io.github.rwpp.generated.drag_30
import io.github.rwpp.generated.error_missingmap
import io.github.rwpp.generated.tune_30
import io.github.rwpp.api.ui.navigation.LocalScreenNavigator
import io.github.rwpp.api.ui.navigation.Screen
import io.github.rwpp.sound.Sounds
import io.github.rwpp.api.ui.core.autoClearFocus
import io.github.rwpp.widget.v2.*
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.api.ui.scrollbar.LazyColumnScrollbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject
import org.koin.core.annotation.Single
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.math.roundToInt

@Single
class MultiplayerScreen : Screen {
    val instance by appKoin.inject<MultiplayerPreferences>()
    val settings by appKoin.inject<Settings>()
    val configIO by appKoin.inject<ConfigIO>()
    val game by appKoin.inject<Game>()
    val net by appKoin.inject<Net>()
    val blacklistsInstance by appKoin.inject<Blacklists>()

    /** Reads server descriptions over the RWPP server-info protocol; the socket client is API-provided. */
    val serverInfoQuery: ServerInfoQuery = SocketServerInfoQuery()

    val allServerData by lazy {
        SnapshotStateList<ServerData>().apply {
            addAll(instance.allServerConfig.map { ComposeServerData(it) })
        }
    }

    var currentViewList by mutableStateOf<List<RoomDescription>>(listOf())
    var throwable by mutableStateOf<Throwable?>(null)

    var userName by run {
        val lastName = configIO.getGameConfig<String?>("lastNetworkPlayerName")
        mutableStateOf((lastName ?: "RWPP${(0..999).random()}").also { game.setUserName(it) })
    }

    val refresh = Channel<Unit>(1)
    var updateServerConfig by mutableStateOf(false)
    val blacklists = mutableStateListOf<Blacklist>().apply { addAll(blacklistsInstance.blacklists) }

    var enableModFilter by mutableStateOf(false)
    var mapNameFilter by mutableStateOf(instance.mapNameFilter)
    var creatorNameFilter by mutableStateOf(instance.creatorNameFilter)
    var playerLimitRange by mutableStateOf(instance.playerLimitRangeFrom..instance.playerLimitRangeTo)
    var joinServerAddress by mutableStateOf(instance.joinServerAddress)
    val showWelcomeMessage by mutableStateOf(settings.showWelcomeMessage)
    var battleroom by mutableStateOf(instance.battleroom)

    var serverAddress by mutableStateOf("")
    var isConnecting by mutableStateOf(false)
    var joinAttemptNumber by mutableIntStateOf(0)
    private var joinNavigationCommitted by mutableStateOf(false)
    private var joinCancelled by mutableStateOf(false)
    private var publishRcnAfterJoin = false
    private var enableRwppAfterRcnJoin = false

    var isShowingRoomList by mutableStateOf(false)
    var selectedServerConfig by run {
        val config = instance.allServerConfig.firstOrNull { it.type == ServerType.RoomList && it.useAsDefaultList }
        if (config != null) isShowingRoomList = true
        mutableStateOf(config)
    }

    var selectedDefaultRoomList by mutableStateOf(allServerData.firstOrNull { it.config === selectedServerConfig })
    var showServerInfoConfig by mutableStateOf(false)
    var selectedRoomDescription by mutableStateOf<RoomDescription?>(null)
    var showJoinRequestDialog by mutableStateOf(false)
    var showWelcomeMessageAdmittingDialog by mutableStateOf(showWelcomeMessage == null)

    var hostDialogVisible by mutableStateOf(false)
    var filterSurfaceDialogVisible by mutableStateOf(false)

    private fun openRoomList(config: ServerConfig) {
        if (!isShowingRoomList || selectedServerConfig !== config) {
            currentViewList = emptyList()
            throwable = null
        }
        selectedServerConfig = config
        isShowingRoomList = true
        refresh.trySend(Unit)
    }

    private fun beginJoinAttempt(publishRcn: Boolean = false, enableRcnRwpp: Boolean = false) {
        if (isConnecting) return
        publishRcnAfterJoin = publishRcn
        enableRwppAfterRcnJoin = enableRcnRwpp
        joinAttemptNumber++
        joinNavigationCommitted = false
        joinCancelled = false
        isConnecting = true
        // The native host may send welcome text as soon as transport starts. Clear before that
        // can happen; BattleRoom composition can occur after those messages have been received.
        UI.clearChatMessages()
    }

    private fun cancelCurrentJoin() {
        if (!isConnecting || joinNavigationCommitted || joinCancelled) return
        joinCancelled = true
        isConnecting = false
        game.cancelJoinServer()
    }

    private fun releaseJoinOnDispose() {
        // A server may start a verification map before the lobby/loading coroutine commits.
        // The native gameplay transition transfers ownership, rather than cancelling its socket.
        if (isConnecting && game.state.state != io.github.rwpp.api.State.Menu && game.completeJoinServer()) {
            joinNavigationCommitted = true
            isConnecting = false
        } else cancelCurrentJoin()
    }

    @Composable
    override fun Content() {
        val navigator = LocalScreenNavigator.current
        val lazyListState = rememberLazyListState()
        var isRefreshing by remember { mutableStateOf(false) }
        val liveProtocol = selectedServerConfig?.customRoomListProvider?.takeIf { isShowingRoomList }
            ?.let(net.roomListProtocols::get)
        val publication by game.roomPublicationStatus.collectAsState(initial = null)
        var liveListState by remember(liveProtocol) { mutableStateOf<RoomListUpdate>(RoomListUpdate.Connecting) }
        LaunchedEffect(liveProtocol, navigator.current === this@MultiplayerScreen) {
            if (liveProtocol == null || navigator.current !== this@MultiplayerScreen) return@LaunchedEffect
            currentViewList = emptyList()
            liveProtocol.watch(net.client).collect { status ->
                liveListState = status
                currentViewList = (status as? RoomListUpdate.Listed)?.rooms.orEmpty()
            }
        }
        val scope = rememberCoroutineScope()
        val reorderableLazyListState = rememberReorderableLazyListState(lazyListState) { from, to ->
            if (from.index !in allServerData.indices || to.index !in allServerData.indices) {
                return@rememberReorderableLazyListState
            }
            if (Ipv6RoomDirectory.matches(allServerData[from.index].config) ||
                Ipv6RoomDirectory.matches(allServerData[to.index].config)) return@rememberReorderableLazyListState
            allServerData.add(to.index, allServerData.removeAt(from.index))
            instance.allServerConfig.add(to.index, instance.allServerConfig.removeAt(from.index))
        }

        LaunchedEffect(blacklists.size) {
            blacklistsInstance.blacklists = blacklists.toMutableList()
        }
        LaunchedEffect(mapNameFilter) { instance.mapNameFilter = mapNameFilter }
        LaunchedEffect(creatorNameFilter) { instance.creatorNameFilter = creatorNameFilter }
        LaunchedEffect(joinServerAddress) { instance.joinServerAddress = joinServerAddress }
        LaunchedEffect(playerLimitRange) {
            instance.playerLimitRangeFrom = playerLimitRange.first
            instance.playerLimitRangeTo = playerLimitRange.last
        }

        DisposableEffect(Unit) {
            onDispose {
                releaseJoinOnDispose()
                game.setUserName(userName)
                showServerInfoConfig = false
                showJoinRequestDialog = false
                showWelcomeMessageAdmittingDialog = false
                hostDialogVisible = false
                filterSurfaceDialogVisible = false
            }
        }

        WelcomeMessageAdmittingDialog(showWelcomeMessageAdmittingDialog) {
            showWelcomeMessageAdmittingDialog = false
        }

        JoinServerRequestDialog(
            showJoinRequestDialog,
            { showJoinRequestDialog = false },
            selectedRoomDescription,
            blacklists
        ) { dismiss ->
            val room = selectedRoomDescription ?: return@JoinServerRequestDialog
            serverAddress = room.addressProvider()
            if (liveProtocol === Ipv6RoomDirectory && game.gameRoom.isHost &&
                Ipv6RoomDirectory.isPublishedRoom(room, publication as? RoomPublicationStatus.Published)
            ) {
                selectedRoomDescription = null
                if (navigator.current !is BattleRoomScreen) {
                    navigator.koinScope.get<BattleRoomScreen>().bindSession(game.gameRoom.sessionToken)
                    navigator.push<BattleRoomScreen>()
                }
            } else beginJoinAttempt()
            dismiss()
        }

        key(joinAttemptNumber) {
            AeroLoadingView(
                visible = isConnecting,
                onLoaded = {
                    cancelCurrentJoin()
                    isConnecting = false
                },
                cancellable = true,
                onCancel = ::cancelCurrentJoin,
            ) {
                val activeAttemptNumber = joinAttemptNumber
                val updateLoadingMessage: (String) -> Unit = this::message
                if (serverAddress.isBlank()) {
                    message(readI18n("rwpp.multiplayer.join.serverNotFound"))
                    return@AeroLoadingView false
                }

                message(readI18n("rwpp.multiplayer.join.connecting"))

                game.setUserName(userName)
                configIO.setGameConfig("lastNetworkIP", serverAddress)

                val listedRoom = selectedRoomDescription
                val address = serverAddress
                val loading = LoadingContext { messageKey -> updateLoadingMessage(readI18n(messageKey)) }
                var tunnel: GuestGameTunnel? = null
                var committed = false
                try {
                    var result = game.directJoinServer(address, listedRoom?.uuid2?.takeUnless { it == "Unknown" }, loading)
                    if (liveProtocol === Ipv6RoomDirectory && listedRoom != null &&
                        listedRoom.addressProvider() == address &&
                        result.exceptionOrNull() is RoomConnectTransportException &&
                        activeAttemptNumber == joinAttemptNumber && !joinCancelled
                    ) {
                        message(readI18n("rwpp.multiplayer.join.tryingP2p"))
                        val peer = Ipv6RoomDirectory.openPeer(net.client, listedRoom)
                        tunnel = peer
                        if (peer != null && activeAttemptNumber == joinAttemptNumber && !joinCancelled) {
                            result = game.directJoinServer(peer.endpoint, listedRoom.uuid, loading)
                        }
                    }
                    selectedRoomDescription = null
                    if (result.isSuccess) {
                        withContext(GameMainDispatcher) {
                            if (activeAttemptNumber != joinAttemptNumber || joinCancelled || !game.completeJoinServer()) {
                                false
                            } else {
                                committed = true
                                joinNavigationCommitted = true
                                if (enableRwppAfterRcnJoin) game.gameRoom.enableRcnRwppMode()
                                if (publishRcnAfterJoin) game.publishRcnRoom(Ipv6RoomDirectory)
                                isConnecting = false
                                if (game.state.state == io.github.rwpp.api.State.Menu) {
                                    if (navigator.current !is BattleRoomScreen) {
                                        navigator.koinScope.get<BattleRoomScreen>().bindSession(game.gameRoom.sessionToken)
                                        navigator.push<BattleRoomScreen>()
                                    }
                                } else if (navigator.current !is GameScreen) {
                                    navigator.koinScope.get<GameScreen>().bindSession(game.gameRoom.sessionToken)
                                    navigator.push<GameScreen>()
                                }
                                true
                            }
                        }
                    } else {
                        val failure = result.exceptionOrNull()
                        withContext(GameMainDispatcher) {
                            if (activeAttemptNumber == joinAttemptNumber && !joinCancelled) {
                                message(
                                    when (failure) {
                                        is RoomJoinTimeoutException -> readI18n("rwpp.multiplayer.join.timeout")
                                        else -> failure?.message?.takeIf(String::isNotBlank)
                                            ?: readI18n("rwpp.multiplayer.join.failed")
                                    }
                                )
                            }
                        }
                        false
                    }
                } finally {
                    if (!committed && (activeAttemptNumber != joinAttemptNumber || !joinNavigationCommitted)) tunnel?.close()
                }
            }
        }

        with(net) {
            LaunchedEffect(Unit) {
                refresh.send(Unit)
                for (u in refresh) {
                    if (isRefreshing) continue
                    if (isShowingRoomList && selectedServerConfig?.customRoomListProvider in net.roomListProtocols) continue
                    throwable = null
                    isRefreshing = true
                    val roomList = selectedServerConfig.takeIf { isShowingRoomList }
                    try {
                        if (roomList != null) {
                            val provider = roomList.customRoomListProvider
                            val rooms = if (provider == null) {
                                // Show the last successful list immediately; the refresh below
                                // replaces it without ever showing a timeout error.
                                net.cachedRoomList()?.let { cached ->
                                    if (cached.isNotEmpty()) currentViewList = cached
                                }
                                getRoomListFromSourceUrl(
                                    roomList.ip.split(";")
                                )
                            } else {
                                net.roomListProvider.getValue(provider)()
                            }
                            if (isShowingRoomList && selectedServerConfig === roomList) {
                                currentViewList = rooms
                            }
                        } else {
                            for (s in allServerData) {
                                if (s.config.type == ServerType.Server) {
                                    launch(Dispatchers.IO) {
                                        s.isLoading = true
                                        s.infoPacket = runCatching {
                                            serverInfoQuery.query(s.config)
                                        }.onFailure {
                                            logger().error(it.stackTraceToString())
                                        }.getOrNull()
                                        s.isLoading = false
                                    }
                                }
                            }
                        }

                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (isShowingRoomList && selectedServerConfig === roomList) {
                            throwable = e
                        }
                        logger().warn("Multiplayer refresh failed", e)
                    } finally {
                        isRefreshing = false
                    }
                }
            }
        }


        FilterSurfaceDialog(filterSurfaceDialogVisible) { filterSurfaceDialogVisible = false }
        HostGameDialog(hostDialogVisible, { hostDialogVisible = false }) {
            navigator.koinScope.get<BattleRoomScreen>().bindSession(game.gameRoom.lastSubmittedSessionToken)
            navigator.push<BattleRoomScreen>()
        }

        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                AeroPanel(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AeroButton(
                                text = readI18n("rwpp.multiplayer.host"),
                                modifier = Modifier.width(130.dp),
                                clickSound = Sounds.openPopup,
                                onClick = { hostDialogVisible = true }
                            )

                            AeroButton(
                                text = readI18n("rwpp.multiplayer.joinLastGame"),
                                modifier = Modifier.width(160.dp),
                                clickSound = Sounds.openPopup,
                                onClick = {
                                    val lastIp = configIO.getGameConfig<String?>("lastNetworkIP")
                                    if (lastIp != null) {
                                        serverAddress = lastIp
                                        beginJoinAttempt()
                                    }
                                }
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isShowingRoomList) {
                                AeroIconButton(
                                    painter = rememberVectorPainter(Icons.AutoMirrored.Filled.ArrowBack),
                                    onClick = {
                                        isShowingRoomList = false
                                        currentViewList = emptyList()
                                        throwable = null
                                    }
                                )
                            } else {
                                AeroIconButton(
                                    painter = rememberVectorPainter(Icons.Default.Add),
                                    onClick = { selectedServerConfig = null; showServerInfoConfig = true }
                                )
                            }

                            AeroIconButton(
                                painter = painterResource(Res.drawable.tune_30),
                                onClick = { filterSurfaceDialogVisible = true },
                            )

                            if (liveProtocol != null) {
                                if (liveListState == RoomListUpdate.Limited) {
                                    Text(readI18n("rwpp.multiplayer.ipv6.limited"), fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } else Box {
                                val requester = remember { FocusRequester() }

                                LaunchedEffect(Unit) {
                                    requester.requestFocus()
                                }

                                AeroIconButton(
                                    painter = rememberVectorPainter(Icons.Default.Refresh),
                                    onClick = { if (!isRefreshing) scope.launch { refresh.trySend(Unit) } },
                                    modifier = Modifier.focusRequester(requester)
                                )

                                val appContext = koinInject<AppContext>()
                                if (appContext.isDesktop()) {
                                    AeroBadge(
                                        text = "SPACE",
                                        modifier = Modifier.align(Alignment.BottomEnd)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                AeroPanel(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                AeroHeader(
                                    title = "MULTIPLAYER LOBBY",
                                    tag = "${currentViewList.size} ONLINE",
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                                AeroButton(
                                    text = readI18n("rwpp.common.exit"),
                                    isDanger = true,
                                    onClick = {
                                        // The exit button is also the cache reset: the next visit
                                        // must fetch a fresh list instead of the stored one.
                                        net.clearRoomListCache()
                                        navigator.pop()
                                    },
                                    clickSound = Sounds.closePopup,
                                    modifier = Modifier.width(100.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AeroTextField(
                                    value = userName,
                                    onValueChange = { userName = it },
                                    placeholder = readI18n("rwpp.multiplayer.userName"),
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Person,
                                            null,
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.width(180.dp)
                                )

                                AeroTextField(
                                    value = joinServerAddress,
                                    onValueChange = { joinServerAddress = it },
                                    placeholder = readI18n("rwpp.multiplayer.joinServer"),
                                    keyboardType = KeyboardType.Uri,
                                    normalizeInput = ::joinServerAddressInput,
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Add,
                                            null,
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    trailingIcon = {
                                        AeroIconButton(
                                            painter = rememberVectorPainter(Icons.AutoMirrored.Filled.ArrowForward),
                                            onClick = {
                                                if (joinServerAddress.isNotBlank()) {
                                                    serverAddress = joinServerAddress
                                                    beginJoinAttempt()
                                                }
                                            },
                                            size = 28.dp,
                                            iconSize = 14.dp
                                        )
                                    },
                                    modifier = Modifier.width(448.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            AeroDivider()
                            Spacer(modifier = Modifier.height(10.dp))

                            val realList = remember(
                                currentViewList,
                                enableModFilter,
                                playerLimitRange,
                                mapNameFilter,
                                creatorNameFilter,
                                blacklists.size,
                                battleroom
                            ) {
                                currentViewList.filter { room ->
                                    if (blacklists.any { it.uuid == room.uuid }) return@filter false
                                    if (battleroom && room.status == "ingame") return@filter false
                                    if (enableModFilter &&
                                        !room.version.contains("mod", true) && room.mods.isBlank()
                                    ) {
                                        return@filter false
                                    }
                                    // Filters combine with AND. The previous early `return@filter`
                                    // let a non-blank text filter short-circuit (and therefore
                                    // discard) every later condition, so one stale map-name filter
                                    // silently emptied the whole list.
                                    if (mapNameFilter.isNotBlank() &&
                                        !room.mapName.contains(mapNameFilter, true)
                                    ) {
                                        return@filter false
                                    }
                                    if (creatorNameFilter.isNotBlank() &&
                                        !room.creator.contains(creatorNameFilter, true)
                                    ) {
                                        return@filter false
                                    }
                                    val maxCount = room.playerMaxCount
                                    if (maxCount != null &&
                                        !(maxCount in playerLimitRange || maxCount > 100)
                                    ) {
                                        return@filter false
                                    }
                                    true
                                }.sorted.distinctBy { it.uuid }
                            }

                            AnimatedServerConfigInfo(
                                showServerInfoConfig,
                                selectedServerConfig,
                            ) { showServerInfoConfig = false }

                            CompositionLocalProvider(
                                LocalContentColor provides MaterialTheme.colorScheme.onSurface
                            ) {
                                LazyColumnScrollbar(
                                    state = lazyListState,
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        state = lazyListState
                                    ) {
                                        if (isShowingRoomList) {
                                            if (throwable != null) {
                                                item {
                                                    Text(
                                                        readI18n("rwpp.multiplayer.roomListFailed"),
                                                        color = MaterialTheme.colorScheme.error,
                                                    )
                                                }
                                            } else if (realList.isEmpty() && !isRefreshing) {
                                                item {
                                                    Text(
                                                        if (currentViewList.isNotEmpty()) {
                                                            // The source returned rooms but the filters hid
                                                            // them all; tell the player instead of showing a
                                                            // bare empty list that looks like a load failure.
                                                            readI18n(
                                                                "rwpp.multiplayer.roomListFiltered",
                                                                currentViewList.size,
                                                            )
                                                        } else {
                                                            readI18n("rwpp.multiplayer.roomListEmpty")
                                                        },
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            } else {
                                                RoomListAnimated(realList)
                                            }
                                        } else {
                                            ServerList(reorderableLazyListState, allServerData)
                                        }
                                        item(key = "bottom_bar_spacer") {
                                            Spacer(modifier = Modifier.height(innerPadding.calculateBottomPadding()))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun HostGameDialog(
        visible: Boolean,
        onDismissRequest: () -> Unit,
        onHost: () -> Unit,
    ) = AnimatedAlertDialog(
        visible, onDismissRequest = onDismissRequest
    ) { dismiss ->
        AeroPanel(
            modifier = Modifier
                .width(520.dp)
                .padding(10.dp)
                .autoClearFocus()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AeroHeaderWithCloseButton(
                    title = "HOST GAME",
                    tag = "NET_HOST",
                    onDismissRequest = dismiss
                )
                AeroDivider()

                var enableMods by remember { mutableStateOf(false) }
                var hostByProtocol by remember(visible) { mutableStateOf(false) }
                var exclusivelyRwpp by remember(visible) { mutableStateOf(false) }
                val directDirectory = selectedServerConfig?.customRoomListProvider?.takeIf { isShowingRoomList }
                    ?.let(net.roomListProtocols::get)
                val relay = hostByProtocol
                val selectedRoomListHostProtocol =
                    remember(selectedServerConfig) {
                        selectedServerConfig.takeIf { it?.type == ServerType.RoomList }?.customRoomHostProtocol ?: "RCN"
                    }
                val rcn = relay && selectedRoomListHostProtocol == "RCN"
                AeroToggleTile(
                    label = readI18n("rwpp.multiplayer.hostByProtocol", selectedRoomListHostProtocol),
                    checked = hostByProtocol,
                    onCheckedChange = { hostByProtocol = it },
                    modifier = Modifier.fillMaxWidth()
                )
                AeroToggleTile(
                    label = readI18n("rwpp.multiplayer.enableMods"),
                    checked = enableMods,
                    onCheckedChange = { enableMods = it },
                    modifier = Modifier.fillMaxWidth()
                )
                AeroToggleTile(
                    label = readI18n("rwpp.multiplayer.exclusive"),
                    checked = exclusivelyRwpp,
                    onCheckedChange = { exclusivelyRwpp = it },
                    modifier = Modifier.fillMaxWidth(),
                )

                var password by remember { mutableStateOf("") }
                AeroTextField(
                    value = password,
                    onValueChange = { password = it },
                    placeholder = readI18n("rwpp.multiplayer.password"),
                    modifier = Modifier.fillMaxWidth()
                )

                var maxPlayer: Int? by remember { mutableStateOf(10) }
                AeroTextField(
                    value = maxPlayer?.toString() ?: "",
                    onValueChange = { maxPlayer = it.toIntOrNull()?.coerceAtMost(100) },
                    placeholder = readI18n("rwpp.multiplayer.room.maxPlayer"),
                    typeInNumberOnly = true,
                    typeInOnlyInteger = true,
                    modifier = Modifier.fillMaxWidth()
                )

                var port by remember { mutableStateOf(configIO.getGameConfig<Int?>("networkPort")) }
                AeroTextField(
                    value = port?.toString() ?: "",
                    onValueChange = {
                        port = it.toIntOrNull()
                        configIO.setGameConfig("networkPort", port ?: 5123)
                    },
                    placeholder = readI18n("rwpp.multiplayer.port"),
                    lengthLimitCount = 5,
                    typeInNumberOnly = true,
                    typeInOnlyInteger = true,
                    modifier = Modifier.fillMaxWidth()
                )

                fun createRoom(public: Boolean) {
                    dismiss()
                    if (relay) {
                        selectedRoomDescription = null
                        serverAddress = net.roomListHostProtocol.getValue(selectedRoomListHostProtocol)(
                            maxPlayer?.coerceIn(10, 100) ?: 10, enableMods, public && !rcn,
                        )
                        beginJoinAttempt(publishRcn = rcn && public, enableRcnRwpp = rcn && exclusivelyRwpp)
                    } else {
                        game.setUserName(userName)
                        val roomPassword = password.ifBlank { null }
                        game.hostStartWithPasswordAndMods(
                            public,
                            roomPassword,
                            enableMods,
                            RwppRoomOptions(exclusive = exclusivelyRwpp),
                            directDirectory,
                        )
                        onHost()
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeroButton(
                        text = readI18n("rwpp.multiplayer.hostPrivate"),
                        modifier = Modifier.weight(1f),
                        clickSound = Sounds.openPopup,
                        onClick = { createRoom(false) }
                    )
                    AeroButton(
                        text = readI18n("rwpp.multiplayer.hostPublic"),
                        modifier = Modifier.weight(1f),
                        clickSound = Sounds.openPopup,
                        onClick = { createRoom(true) }
                    )
                }
            }
        }
    }

    fun LazyListScope.RoomListAnimated(
        descriptions: List<RoomDescription>
    ) {
        items(
            count = descriptions.size,
            key = { descriptions[it].uuid }
        ) { index ->
            val desc = descriptions[index]

            val style = io.github.rwpp.api.ui.theme.LocalRwppThemeStyle.current
            val listCardStyle = style.listCard
            val clock = io.github.rwpp.api.ui.theme.LocalRwppThemeClock.current
            val colors = MaterialTheme.colorScheme
            val animationsEnabled = io.github.rwpp.api.ui.core.AeroUiSettings.animationsEnabled
            val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily
            val accentColor: Color = colors.primary
            val interactionSource = remember { MutableInteractionSource() }
            val isHovered by interactionSource.collectIsHoveredAsState()
            val isPressed by interactionSource.collectIsPressedAsState()

            LaunchedEffect(isHovered) {
                if (isHovered) Sounds.playSound(Sounds.hover2)
            }

            val scale by animateFloatAsState(
                targetValue = when {
                    isPressed -> listCardStyle.pressScale
                    isHovered -> listCardStyle.hoverScale
                    else -> 1.0f
                },
                animationSpec = spring(dampingRatio = 0.65f, stiffness = 800f),
                label = "roomCardScale"
            )

            val animBgColor by animateColorAsState(
                targetValue = when {
                    isPressed -> accentColor.copy(alpha = 0.24f)
                    isHovered -> accentColor.copy(alpha = 0.14f)
                    else -> colors.surfaceContainer.copy(alpha = 0.52f)
                },
                animationSpec = tween(150),
                label = "roomCardBg"
            )

            val animBorderColor by animateColorAsState(
                targetValue = when {
                    isPressed -> accentColor
                    isHovered -> accentColor.copy(alpha = 0.85f)
                    else -> colors.outlineVariant.copy(alpha = 0.45f)
                },
                animationSpec = tween(150),
                label = "roomCardBorder"
            )

            val shape = style.shapes.control
            val bgPainter = listCardStyle.backgroundPainter
            val fgPainter = listCardStyle.foregroundPainter
            val cardContext = io.github.rwpp.api.ui.theme.ThemeControlDrawContext(
                accentColor = accentColor,
                secondaryColor = colors.secondary,
                tertiaryColor = colors.tertiary,
                borderColor = animBorderColor,
                surfaceColor = colors.surfaceContainer,
                isHovered = isHovered,
                isPressed = isPressed,
                timeSeconds = if (listCardStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                animationsEnabled = animationsEnabled,
            )

            Box(
                modifier = Modifier
                    .animateItem()
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(shape)
                    .then(
                        if (bgPainter != null) {
                            Modifier.drawBehind { bgPainter.invoke(this, cardContext) }
                        } else {
                            Modifier.background(animBgColor)
                        }
                    )
                    .then(
                        if (fgPainter != null) {
                            Modifier.drawWithContent {
                                drawContent()
                                fgPainter.invoke(this, cardContext)
                            }
                        } else if (listCardStyle.showLeftAccentBar && (isHovered || isPressed)) {
                            Modifier.drawWithContent {
                                drawContent()
                                drawRect(
                                    color = accentColor,
                                    size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height),
                                )
                            }
                        } else {
                            Modifier
                        }
                    )
                    .border(listCardStyle.borderWidth, animBorderColor, shape)
                    .clickable(interactionSource = interactionSource, indication = null) {
                        selectedRoomDescription = desc
                        showJoinRequestDialog = true
                        Sounds.playSound(Sounds.openPopup)
                    }
            ) {
                val color: Color =
                    if (desc.gameVersion != gameVersion) {
                        Color.Gray
                    } else if (desc.isUpperCase) {
                        Color.White
                    } else if (desc.isLocal) {
                        Color(255, 127, 80)
                    } else if (desc.isOpen) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.Gray
                    }
                val open: String =
                    if (desc.requiredPassword) {
                        "P"
                    } else if (desc.isLocal) {
                        "L"
                    } else if (desc.isOpen) {
                        "Y"
                    } else {
                        "N"
                    }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        AeroBadge(text = desc.customIp?.takeIf(::isRcnRoomCode) ?: desc.status, color = color)
                        Text(
                            text = desc.creator,
                            color = color,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = controlFont,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(0.3f)
                        )
                        Text(
                            text = desc.mapName.removeSuffix(".tmx"),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 12.sp,
                            fontFamily = controlFont,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(0.5f)
                        )
                        Text(
                            text = "${desc.playerCurrentCount ?: ""}/${desc.playerMaxCount}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            fontFamily = controlFont,
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AeroBadge(text = desc.version, color = MaterialTheme.colorScheme.outline)
                        AeroBadge(
                            text = open,
                            color = if (open == "Y") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun AnimatedServerConfigInfo(
        visible: Boolean,
        serverConfig: ServerConfig?,
        onDismissRequest: () -> Unit,
    ) {
        AnimatedAlertDialog(
            visible,
            onDismissRequest = onDismissRequest
        ) { dismiss ->
            AeroPanel(
                modifier = Modifier
                    .width(480.dp)
                    .padding(10.dp)
                    .autoClearFocus()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AeroHeaderWithCloseButton(
                        title = "SERVER CONFIGURATION",
                        tag = "EDIT",
                        onDismissRequest = dismiss
                    )
                    AeroDivider()

                    var type by remember { mutableStateOf(serverConfig?.type ?: ServerType.Server) }
                    var url by remember { mutableStateOf(serverConfig?.ip ?: "") }
                    var name by remember { mutableStateOf(serverConfig?.name ?: "") }

                    if (serverConfig == null) {
                        AeroDropdownMenu(
                            label = readI18n("rwpp.multiplayer.server.type.label"),
                            items = ServerType.entries.map { serverType ->
                                readI18n("rwpp.multiplayer.server.type.${serverType.name.lowercase()}")
                            },
                            selectedIndex = type.ordinal,
                            onItemSelected = { type = ServerType.entries[it] },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    AeroTextField(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = readI18n("rwpp.common.name"),
                        modifier = Modifier.fillMaxWidth()
                    )

                    AeroTextField(
                        value = url,
                        onValueChange = { url = it },
                        placeholder = readI18n("rwpp.multiplayer.server.address"),
                        modifier = Modifier.fillMaxWidth()
                    )

                    AeroButton(
                        text = readI18n("rwpp.multiplayer.room.apply").uppercase(),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (serverConfig != null) {
                                serverConfig.ip = url
                                serverConfig.name = name
                            } else {
                                val config = ServerConfig(url, name, type)
                                instance.allServerConfig.add(config)
                                allServerData.add(ComposeServerData(config))
                            }

                            updateServerConfig = !updateServerConfig
                            onDismissRequest()
                        }
                    )
                }
            }
        }
    }

    fun LazyListScope.ServerList(
        state: ReorderableLazyListState,
        serverDataList: List<ServerData>
    ) {
        items(
            serverDataList,
            key = { it.hashCode() }
        ) { serverData ->
            ReorderableItem(state, serverData.hashCode()) {
                val interactionSource = remember { MutableInteractionSource() }
                val cardInteractionSource = remember { MutableInteractionSource() }
                val cardHovered by cardInteractionSource.collectIsHoveredAsState()
                val cardPressed by cardInteractionSource.collectIsPressedAsState()
                val cardBorderColor by animateColorAsState(
                    targetValue = when {
                        cardPressed -> Color.White
                        cardHovered -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    },
                    animationSpec = tween(150),
                    label = "serverCardBorder"
                )

                LaunchedEffect(cardHovered) {
                    if (cardHovered) Sounds.playSound(Sounds.hover2)
                }

                AeroPanel(
                    modifier = Modifier
                        .then(Modifier.animateItem())
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .clickable(interactionSource = cardInteractionSource, indication = null) {
                            Sounds.playSound(Sounds.select)
                            if (serverData.config.type == ServerType.Server) {
                                val ip = serverData.config.ip
                                serverAddress = ip
                                configIO.setGameConfig("lastNetworkIP", ip)
                                beginJoinAttempt()
                            } else if (serverData.config.type == ServerType.RoomList) {
                                openRoomList(serverData.config)
                            }
                        },
                    borderColor = cardBorderColor
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val info = remember(serverData.infoPacket) { serverData.infoPacket }
                            val configName = remember(updateServerConfig) { serverData.config.name }
                            val version = remember(info) { info?.run { version } ?: "" }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = info?.name ?: configName,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )

                                if (version.isNotEmpty()) {
                                    AeroBadge(text = version, color = MaterialTheme.colorScheme.primary)
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (serverData.config.editable) {
                                    AeroIconButton(
                                        painter = rememberVectorPainter(Icons.Default.Delete),
                                        onClick = {
                                            instance.allServerConfig.remove(serverData.config)
                                            allServerData.remove(serverData)
                                        },
                                        size = 32.dp,
                                        iconSize = 16.dp,
                                        isDanger = true
                                    )

                                    AeroIconButton(
                                        painter = rememberVectorPainter(Icons.Default.Info),
                                        onClick = {
                                            selectedServerConfig = serverData.config
                                            showServerInfoConfig = true
                                        },
                                        size = 32.dp,
                                        iconSize = 16.dp
                                    )
                                }

                                if (!Ipv6RoomDirectory.matches(serverData.config)) Box(
                                    modifier = Modifier.draggableHandle(
                                        onDragStopped = {
                                            updateServerConfig = !updateServerConfig
                                        },
                                        interactionSource = interactionSource,
                                    )
                                ) {
                                    AeroIconButton(
                                        painter = painterResource(Res.drawable.drag_30),
                                        onClick = {},
                                        size = 32.dp,
                                        iconSize = 16.dp
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val iconPainter = remember {
                                runCatching {
                                    serverData.infoPacket?.iconBytes?.let { readPainterByBytes(it) }
                                }.getOrNull()
                            }

                            val checked = remember(selectedDefaultRoomList) {
                                selectedDefaultRoomList == serverData
                            }

                            if (serverData.config.type == ServerType.Server) {
                                Box(
                                    modifier = Modifier.size(80.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        painter = iconPainter ?: painterResource(Res.drawable.error_missingmap),
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp))
                                    )
                                    if (serverData.isLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                            }

                            val info = remember(serverData.infoPacket) { serverData.infoPacket }
                            val playerCount = remember(info) { info?.run { "$currentPlayer / $maxPlayerSize" } ?: "" }
                            val description = remember(info) { info?.run { description } ?: "" }
                            val mapName = remember(info) { info?.run { mapName } ?: "" }
                            val mods = remember(info) { info?.run { mods } ?: "" }

                            Column(modifier = Modifier.weight(1f)) {
                                if (serverData.config.type == ServerType.Server) {
                                    if (playerCount.isNotEmpty()) {
                                        Text(
                                            text = readI18n(
                                                "rwpp.multiplayer.server.playersAndMap",
                                                playerCount,
                                                mapName
                                            ),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (description.isNotEmpty()) {
                                        Text(
                                            text = description,
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (mods.isNotBlank()) {
                                        Text(
                                            text = readI18n("rwpp.multiplayer.server.mods", mods),
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                } else if (serverData.config.type == ServerType.RoomList) {
                                    AeroToggleTile(
                                        label = readI18n("rwpp.multiplayer.useAsDefaultList"),
                                        checked = checked,
                                        onCheckedChange = { itChecked ->
                                            if (itChecked) {
                                                instance.allServerConfig.forEach { c -> c.useAsDefaultList = false }
                                                serverData.config.useAsDefaultList = true
                                                selectedDefaultRoomList = serverData
                                            } else {
                                                selectedDefaultRoomList = null
                                                serverData.config.useAsDefaultList = false
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun resetFilter() {
        enableModFilter = false
        playerLimitRange = 0..100
        mapNameFilter = ""
        creatorNameFilter = ""
    }

    @Composable
    fun FilterSurfaceDialog(
        visible: Boolean,
        onDismissRequest: () -> Unit
    ) {
        AnimatedAlertDialog(
            visible, onDismissRequest = onDismissRequest
        ) { dismiss ->
            AeroPanel(
                modifier = Modifier
                    .fillMaxSize(generalProportion())
                    .padding(10.dp)
                    .autoClearFocus()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AeroHeaderWithCloseButton(
                        title = "FILTER",
                        tag = "FILTER",
                        onDismissRequest = dismiss
                    )
                    AeroDivider()

                    var showBlacklistDialog by remember { mutableStateOf(false) }
                    BlacklistTargetDialog(showBlacklistDialog) { showBlacklistDialog = false }

                    AeroTextField(
                        value = mapNameFilter,
                        onValueChange = { mapNameFilter = it },
                        placeholder = readI18n("rwpp.multiplayer.filter.gameMapNameFilter"),
                        modifier = Modifier.fillMaxWidth()
                    )

                    AeroTextField(
                        value = creatorNameFilter,
                        onValueChange = { creatorNameFilter = it },
                        placeholder = readI18n("rwpp.multiplayer.filter.creatorNameFilter"),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        var range by remember(playerLimitRange) { mutableStateOf(playerLimitRange) }
                        Text(
                            text = "${readI18n("rwpp.multiplayer.filter.playerLimitRange")}: ${range.first} ~ ${range.last}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        AeroRangeSlider(
                            valueRange = 0f..100f,
                            modifier = Modifier.fillMaxWidth(),
                            value = range.first.toFloat()..range.last.toFloat(),
                            onValueChange = { range = it.start.roundToInt()..it.endInclusive.roundToInt() },
                            onValueChangeFinished = { playerLimitRange = range }
                        )
                    }

                    AeroToggleTile(
                        label = readI18n("rwpp.multiplayer.enableMods"),
                        checked = enableModFilter,
                        onCheckedChange = { enableModFilter = it },
                        modifier = Modifier.fillMaxWidth()
                    )

                    AeroToggleTile(
                        label = readI18n("rwpp.multiplayer.battleroom"),
                        checked = battleroom,
                        onCheckedChange = { battleroom = it },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AeroButton(
                            text = readI18n("rwpp.multiplayer.filter.blacklist"),
                            modifier = Modifier.weight(1f),
                            onClick = { showBlacklistDialog = true }
                        )

                        AeroButton(
                            text = readI18n("rwpp.multiplayer.filter.reset"),
                            modifier = Modifier.weight(1f),
                            onClick = { resetFilter() }
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun BlacklistTargetDialog(
        visible: Boolean,
        onDismissRequest: () -> Unit,
    ) {
        var showBlacklistInfo by remember { mutableStateOf(false) }
        var infoSelectedIndex by remember { mutableIntStateOf(0) }
        var addMode by remember { mutableStateOf(false) }

        DisposableEffect(key1 = visible) {
            onDispose {
                if (!visible) {
                    showBlacklistInfo = false
                    addMode = false
                }
            }
        }

        AnimatedAlertDialog(
            visible = visible,
            onDismissRequest = { onDismissRequest() },
        ) { dismiss ->
            AeroPanel(
                modifier = Modifier.fillMaxSize(generalProportion())
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AeroHeaderWithCloseButton(
                            title = "BLACKLIST",
                            tag = "LIST",
                            onDismissRequest = dismiss
                        )
                        AeroDivider()

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(count = blacklists.size) { index ->
                                val blacklist = blacklists[index]
                                AeroPanel(
                                    modifier = Modifier
                                        .then(if (koinInject<Settings>().enableAnimations) Modifier.animateItem() else Modifier)
                                        .fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = blacklist.name,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = blacklist.uuid,
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            AeroIconButton(
                                                painter = rememberVectorPainter(Icons.Default.Delete),
                                                onClick = {
                                                    blacklists.removeAt(index)
                                                    infoSelectedIndex = 0
                                                },
                                                size = 32.dp,
                                                iconSize = 16.dp,
                                                isDanger = true
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun JoinServerRequestDialog(
        visible: Boolean,
        onDismissRequest: () -> Unit,
        roomDescription: RoomDescription?,
        blacklists: SnapshotStateList<Blacklist>,
        onJoin: (dismiss: () -> Unit) -> Unit,
    ) {
        roomDescription ?: return
        AnimatedAlertDialog(
            visible, onDismissRequest = onDismissRequest
        ) { dismiss ->
            AeroPanel(
                modifier = Modifier
                    .width(480.dp)
                    .padding(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AeroHeaderWithCloseButton(
                        title = "JOIN SERVER?",
                        tag = "ROOM",
                        onDismissRequest = dismiss
                    )
                    AeroDivider()

                    roomDescription.customIp?.takeIf(::isRcnRoomCode)?.let { code ->
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(readI18n("rwpp.multiplayer.rcnRoomCode", code))
                        }
                    }

                    Text(
                        text = readI18n(
                            "rwpp.multiplayer.roomInfo",
                            roomDescription.creator,
                            roomDescription.mapName,
                            roomDescription.playerCurrentCount?.toString() ?: "",
                            roomDescription.playerMaxCount?.toString() ?: "",
                            roomDescription.version,
                            roomDescription.mods
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AeroButton(
                            text = readI18n("rwpp.multiplayer.addToBlackList"),
                            modifier = Modifier.weight(1f),
                            isDanger = true,
                            onClick = {
                                blacklists.add(
                                    Blacklist(
                                        "${roomDescription.creator}: ${roomDescription.mapName}",
                                        roomDescription.uuid
                                    )
                                )
                                dismiss()
                            }
                        )

                        AeroButton(
                            text = readI18n("rwpp.multiplayer.join"),
                            modifier = Modifier.weight(1f),
                            onClick = { onJoin(dismiss) }
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun WelcomeMessageAdmittingDialog(
        visible: Boolean,
        onDismissRequest: () -> Unit,
    ) {
        val settings = koinInject<Settings>()

        AnimatedAlertDialog(
            visible, onDismissRequest = onDismissRequest, enableDismiss = false
        ) { dismiss ->
            AeroPanel(
                modifier = Modifier
                    .width(420.dp)
                    .padding(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    AeroHeader(title = "WELCOME MESSAGE", tag = "INFO")
                    AeroDivider()

                    Text(
                        text = readI18n("rwpp.multiplayer.admitting").trimIndent(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AeroButton(
                            text = readI18n("rwpp.common.yes"),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                settings.showWelcomeMessage = true
                                dismiss()
                            }
                        )

                        AeroButton(
                            text = readI18n("rwpp.common.no"),
                            modifier = Modifier.weight(1f),
                            isDanger = true,
                            onClick = {
                                settings.showWelcomeMessage = false
                                dismiss()
                            }
                        )
                    }
                }
            }
        }
    }

}
