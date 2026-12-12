/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("DuplicatedCode")

package io.github.rwpp
import io.github.rwpp.widget.v2.MapInspectorDialog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.State
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.ModReloadFailedEvent
import io.github.rwpp.api.event.events.ReloadModEvent
import io.github.rwpp.api.event.events.ReloadModFinishedEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.event.events.StateChangedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.config.CoreData
import io.github.rwpp.api.ui.event.OnDispose
import io.github.rwpp.api.ui.platform.BackHandler
import io.github.rwpp.api.ui.navigation.Screen
import io.github.rwpp.api.ui.navigation.ScreenNavigator
import io.github.rwpp.sound.Sounds
import io.github.rwpp.ui.*
import io.github.rwpp.api.ui.core.*
import io.github.rwpp.api.ui.theme.*
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.widget.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope
import kotlin.time.Duration.Companion.milliseconds

@Suppress("UnusedBoxWithConstraintsScope", "UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun App() {
    LaunchedEffect(Unit) {
        appKoin.get<CoreData>().lastPlayTime = System.currentTimeMillis()
    }

    val scope = currentKoinScope()
    val appSettings = remember(scope) { scope.get<io.github.rwpp.config.Settings>() }
    val globalUiScale = AeroUiScalePreference.multiplier
    SideEffect {
        val configuredScale = appSettings.globalUiScale.coerceIn(AERO_UI_SCALE_RANGE)
        if (AeroUiScalePreference.multiplier != configuredScale) {
            AeroUiScalePreference.multiplier = configuredScale
        }
        syncUiApiSettings()
    }
    val navigator = remember(scope) {
        val game = appKoin.get<Game>()
        val initialScreen: Screen = if (game.state.state == State.Playing || game.state.state == State.Paused) {
            scope.get<GameScreen>().apply { bindSession(game.gameRoom.sessionToken) }
        } else if (runCatching {
                val network = com.corrodinggames.rts.gameFramework.GameEngine.getInstance().networkEngine
                network.networked && !network.gameStarted
            }.getOrDefault(false)) {
            UI.consumeSuspendedExtensionPageId()
            scope.get<BattleRoomScreen>().apply { bindSession(game.gameRoom.sessionToken) }
        } else {
            val returnPage = UI.consumeSuspendedExtensionPageId()
                ?.let(io.github.rwpp.api.ui.navigation.ExtensionPages::find)
            if (returnPage != null) ExtensionPageScreen(returnPage) else scope.get<MainMenuScreen>()
        }
        // Android recreates this composition when the game surface closes, so a return to the
        // battle room or an extension page (e.g. Map Editor after sandbox playtest) can build
        // that screen as the root. Keep the menu underneath it, otherwise it has nothing to pop to.
        if (initialScreen is BattleRoomScreen || initialScreen is ExtensionPageScreen) {
            ScreenNavigator(scope.get<MainMenuScreen>(), scope).apply { push(initialScreen) }
        } else {
            ScreenNavigator(initialScreen, scope)
        }
    }
    DisposableEffect(navigator) {
        UI.publishNavigator(navigator)
        onDispose { UI.publishNavigator(null) }
    }
    val appUiScope = rememberCoroutineScope()
    var networkLoadingSnapshot by remember { mutableStateOf<NativeNetworkLoadingSnapshot?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            while (true) {
                networkLoadingSnapshot = readNativeNetworkLoadingSnapshot()
                delay(100.milliseconds)
            }
        }
    }

    GlobalEventChannel.filter(StateChangedEvent::class).OnDispose {
        var screenPending = false
        subscribeAlways { e ->
            val eventToken = appKoin.get<Game>().gameRoom.sessionToken
            appUiScope.launch {
                val game = appKoin.get<Game>()
                if (e.state != game.state.state) return@launch
                if (e.state == State.Menu) {
                    UI.briefing?.let(UI::dismissWarning)
                    screenPending = false
                    var index = navigator.backStack.indexOfFirst { it is GameScreen }
                    val prev = navigator.backStack.getOrNull(index - 1)
                    if (prev is BattleRoomScreen) index -= 1
                    if (index >= 0) {
                        if (index == 0 && (UI.hasSuspendedExtensionPage() || hasActiveExtensionPageActivity())) {
                            // Android's closing game Activity holds only [GameScreen] while an
                            // extension page (e.g. Map Editor) is active underneath it.
                            // Do not replace it with MainMenuScreen or the menu flashes before the
                            // game Activity finishes and reveals the extension page.
                            (navigator.backStack.getOrNull(0) as? GameScreen)?.showPauseMenu = false
                        } else {
                            navigator.removeFrom(index, scope.get<MainMenuScreen>())
                        }
                    }
                } else {
                    val token = eventToken.takeIf { it > 0L } ?: game.gameRoom.sessionToken
                    val current = navigator.current
                    if (current !is GameScreen && !screenPending) {
                        screenPending = true
                        navigator.push(scope.get<GameScreen>().apply {
                            showPauseMenu = false
                            bindSession(token)
                        })
                    } else if (current is GameScreen && token > 0L) {
                        current.bindSession(token)
                    }
                }
            }
        }
    }

    GlobalEventChannel.filter(RoomReturnedEvent::class).OnDispose {
        subscribeAlways {
            val eventToken = appKoin.get<Game>().gameRoom.sessionToken
            appUiScope.launch {
                if (navigator.current !is BattleRoomScreen) {
                    // The gameplay screens are gone once the native engine returns to the room,
                    // so rebuild the stack as menu -> room instead of stacking on a dead game.
                    val room = navigator.koinScope.get<BattleRoomScreen>().apply {
                        bindSession(eventToken)
                    }
                    navigator.replaceAll(navigator.koinScope.get<MainMenuScreen>())
                    navigator.push(room)
                }
                closeGameWindowForRoomReturn()
            }
        }
    }

    BackHandler(navigator.canPop && navigator.current !is GameScreen && navigator.current !is BattleRoomScreen) {
        navigator.pop()
    }

    RWPPTheme {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
        ) {
            val dialogMaxHeight = maxHeight * 0.9f
            CompositionLocalProvider(
                LocalTextSelectionColors provides RWSelectionColors,
                LocalWindowManager provides platformWindowManager(maxWidth, maxHeight)
            ) {
                AeroScaledContainer(userScale = globalUiScale) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        val activeStyle = LocalRwppThemeStyle.current
                        val backdropPainter = activeStyle.ambient.backdropPainter
                        val pausesMenuBackground = (navigator.current as? ExtensionPageScreen)?.page?.pausesBackground == true
                        if (backdropPainter != null && !UI.nativeWorldOwnsSurface && navigator.current !is GameScreen && !pausesMenuBackground) {
                            val themeClock = LocalRwppThemeClock.current
                            val colors = MaterialTheme.colorScheme
                            val animationsEnabled = AeroUiSettings.animationsEnabled
                            val hasWallpaper = UI.backgroundImagePath.isNotBlank()
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                backdropPainter.invoke(
                                    this,
                                    ThemeAmbientDrawContext(
                                        primaryColor = colors.primary,
                                        secondaryColor = colors.secondary,
                                        tertiaryColor = colors.tertiary,
                                        surfaceColor = colors.surface,
                                        timeSeconds = if (activeStyle.ambient.animated && animationsEnabled) themeClock.timeSeconds else 0f,
                                        animationsEnabled = animationsEnabled,
                                        hasCustomWallpaper = hasWallpaper,
                                    )
                                )
                            }
                        }
                        navigator.Content()
                        AeroNetworkLoadingDialog(networkLoadingSnapshot)
                        AnimatedAlertDialog(
                            visible = isShowSendMessageDialog,
                            onDismissRequest = { isShowSendMessageDialog = false; isSendingTeamChat = false },
                        ) { dismiss ->
                            AeroChatDialog(onDismiss = dismiss)
                        }

                        val briefing = UI.briefing
                        val activeWarning = briefing ?: UI.warning
                        val isBriefing = briefing != null
                        key(activeWarning) {
                            AnimatedAlertDialog(
                                visible = activeWarning != null,
                                enableDismiss = !isBriefing,
                                isDanger = true,
                                onDismissRequest = {
                                    activeWarning?.let(UI::dismissWarning)
                                }
                            ) { dismiss ->
                                AeroPanel(
                                    modifier = Modifier
                                        .widthIn(max = 500.dp)
                                        .fillMaxWidth(0.92f)
                                        .heightIn(max = dialogMaxHeight)
                                        .autoClearFocus(),
                                    borderColor = MaterialTheme.colorScheme.error
                                ) {
                                    // Hug the copy: a constant 90% panel leaves the alert mostly empty
                                    // and covers the battlefield the player is being told about.
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Column {
                                            if (isBriefing) {
                                                AeroHeader("BRIEFING", color = MaterialTheme.colorScheme.error)
                                            } else {
                                                AeroHeaderWithCloseButton(
                                                    title = "SYSTEM ALERT",
                                                    tag = "WARN.SYS",
                                                    color = MaterialTheme.colorScheme.error,
                                                    onDismissRequest = dismiss
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(12.dp))
                                            AeroDivider(color = MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                                        }

                                        // fill = false keeps a short message compact while a long one
                                        // scrolls inside the panel cap, so 确认 stays on screen.
                                        Column(
                                            modifier = Modifier
                                                .weight(1f, fill = false)
                                                .fillMaxWidth()
                                                .verticalScroll(rememberScrollState()),
                                            verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            AeroSciFiWarningIndicator(
                                                size = 120.dp,
                                                accentColor = MaterialTheme.colorScheme.error
                                            )

                                            Spacer(modifier = Modifier.height(20.dp))

                                            Box(
                                                modifier = Modifier
                                                    .background(
                                                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                                                        shape = RoundedCornerShape(2.dp)
                                                    )
                                                    .border(
                                                        width = 1.dp,
                                                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.4f),
                                                        shape = RoundedCornerShape(2.dp)
                                                    )
                                                    .padding(horizontal = 10.dp, vertical = 3.dp)
                                            ) {
                                                Text(
                                                    text = "/// HAZARD LEVEL: CRITICAL ///",
                                                    color = MaterialTheme.colorScheme.error,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = FontFamily.Monospace,
                                                    letterSpacing = 2.sp
                                                )
                                            }

                                            Spacer(modifier = Modifier.height(16.dp))

                                            val warningBoxShape = io.github.rwpp.api.ui.theme.LocalRwppThemeStyle.current.shapes.control
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 8.dp)
                                                    .background(
                                                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f),
                                                        shape = warningBoxShape
                                                    )
                                                    .border(
                                                        width = 1.dp,
                                                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.35f),
                                                        shape = warningBoxShape
                                                    )
                                                    .padding(16.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = activeWarning?.reason?.ifEmpty { "UNKNOWN SYSTEM EXCEPTION DETECTED" }
                                                        ?: "",
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    fontFamily = FontFamily.Monospace,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                        }

                                        AeroButton(
                                            text = readI18n("rwpp.common.acknowledge"),
                                            isDanger = true,
                                            clickSound = Sounds.closePopup,
                                            onClick = dismiss
                                        )
                                    }
                                }
                            }
                        }


                        key(UI.question) {
                            val activeQuestion = UI.question
                            AnimatedAlertDialog(
                                visible = activeQuestion != null,
                                onDismissRequest = { UI.dismissQuestion(activeQuestion) }
                            ) { dismiss ->
                                val widthFraction =
                                    if (LocalWindowManager.current == WindowManager.Small) 0.9f else 0.75f

                                AeroPanel(
                                    modifier = Modifier
                                        .fillMaxWidth(widthFraction)
                                        .widthIn(max = 560.dp)
                                        .heightIn(max = dialogMaxHeight)
                                        .autoClearFocus()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        AeroHeaderWithCloseButton(
                                            title = activeQuestion?.title ?: "SYSTEM QUERY",
                                            tag = "INQUIRY.REQ",
                                            color = MaterialTheme.colorScheme.primary,
                                            onDismissRequest = {
                                                dismiss()
                                            }
                                        )

                                        Spacer(modifier = Modifier.height(12.dp))
                                        AeroDivider()
                                        Spacer(modifier = Modifier.height(12.dp))

                                        Column(
                                            modifier = Modifier
                                                .weight(1f, fill = false)
                                                .fillMaxWidth()
                                                .verticalScroll(rememberScrollState()),
                                            verticalArrangement = Arrangement.spacedBy(16.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Icon(
                                                    Icons.Default.Info,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                Text(
                                                    text = activeQuestion?.message ?: "",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                        }

                                        var message by remember { mutableStateOf("") }
                                        val submitReply = {
                                            if (message.isNotEmpty() || activeQuestion?.allowEmptyReply == true) {
                                                activeQuestion?.replyOnce(message)
                                                message = ""
                                                dismiss()
                                            }
                                        }

                                        AeroTextField(
                                            value = message,
                                            onValueChange = { message = it },
                                            placeholder = "REPLY DATA",
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .onKeyEvent {
                                                    if (it.key == Key.Enter) {
                                                        submitReply()
                                                        true
                                                    } else false
                                                },
                                            trailingIcon = {
                                                AeroIconButton(
                                                    painter = rememberVectorPainter(Icons.AutoMirrored.Filled.ArrowForward),
                                                    size = 28.dp,
                                                    iconSize = 16.dp,
                                                    onClick = { submitReply() }
                                                )
                                            }
                                        )
                                    }
                                }
                            }

                        }
                        var reloadingModViewVisible by remember { mutableStateOf(false) }

                        GlobalEventChannel.filter(ReloadModEvent::class).OnDispose {
                            subscribeAlways {
                                reloadingModViewVisible = !loadingOverlayKeepsContent
                            }
                        }

                        GlobalEventChannel.filter(ReloadModFinishedEvent::class).OnDispose {
                            subscribeAlways {
                                reloadingModViewVisible = false
                            }
                        }

                        GlobalEventChannel.filter(ModReloadFailedEvent::class).OnDispose {
                            subscribeAlways {
                                reloadingModViewVisible = false
                            }
                        }

                        // A reload started in ModsScreen already owns a progress overlay.
                        if (!loadingOverlayKeepsContent) {
                            AeroLoadingView(reloadingModViewVisible, onLoaded = {}) { null }
                        }

                        var currentDialog by remember {
                            mutableStateOf<(@Composable (dismiss: () -> Unit) -> Unit)?>(null)
                        }
                        AnimatedAlertDialog(
                            currentDialog != null,
                            {
                                currentDialog = null
                            }
                        ) { dismiss ->
                            LaunchedEffect(UI.dialogContent) {
                                if (UI.dialogContent == null) {
                                    dismiss()
                                    delay(DIALOG_BUILD_TIME.milliseconds)
                                    currentDialog = null
                                }

                                currentDialog = UI.dialogContent
                            }

                            currentDialog?.invoke(dismiss)
                        }

                        MapInspectorDialog(
                            visible = UI.inspectingMap != null,
                            map = UI.inspectingMap,
                            onDismissRequest = { UI.inspectingMap = null }
                        )

                        AnimatedAlertDialog(UI.showPlayerList, { UI.showPlayerList = false }) { dismiss ->
                            AeroPlayerList(dismiss)
                        }
                    }
                }
            }
        }
    }
}
