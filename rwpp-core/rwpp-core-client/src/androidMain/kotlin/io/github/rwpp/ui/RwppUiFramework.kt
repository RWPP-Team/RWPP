/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.ui

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.gif.GifDecoder
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwml.api.ui.*
import io.github.rwpp.AppContext
import io.github.rwpp.android.AndroidModule
import io.github.rwpp.api.ApiRuntime
import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.api.game.Game
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.units.comp.CompModule
import io.github.rwpp.logic.LogicModule
import io.github.rwpp.logic.config.ConfigModule
import io.github.rwpp.logic.config.migrateTerrainEdgeBuildingPreference
import io.github.rwpp.logic.config.registerClientConfigSerializers
import io.github.rwpp.logic.i18n.ProductTranslations
import io.github.rwpp.api.ui.aero.isLoading
import io.github.rwpp.api.ui.aero.loadingMessage
import io.github.rwpp.api.ui.host.AndroidExtensionResources
import io.github.rwpp.api.ui.host.AndroidHudSurface
import kotlinx.coroutines.runBlocking
import org.koin.plugin.module.dsl.modules
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal const val ANDROID_SETTINGS_OPTION = 2

internal fun openAndroidAeroSettings(): Boolean {
    val navigator = UI.liveNavigator ?: return false
    val game = navigator.current as? GameScreen
        ?: return navigator.backStack.any { it is GameScreen }
    val open = Runnable {
        if (UI.liveNavigator === navigator && navigator.current === game) {
            GameEngine.getInstance()?.interfaceEngine?.pauseMenuOpen = false
            navigator.push<SettingsScreen>("RWPP")
        }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) open.run()
    else Handler(Looper.getMainLooper()).post(open)
    return true
}

private fun showAndroidAeroPauseMenu(): Boolean {
    return (UI.liveNavigator?.current as? GameScreen)?.openTouchPauseMenu() == true
}

private val nativePauseMenuHandler by lazy { Handler(Looper.getMainLooper()) }

private val extensionIconsRequested = AtomicBoolean()

internal actual fun requestExtensionIconFrame() {
    if (!extensionIconsRequested.compareAndSet(false, true)) return
    nativePauseMenuHandler.post {
        android.view.Choreographer.getInstance().postFrameCallback {
            extensionIconsRequested.set(false)
            if (renderExtensionIcons()) requestExtensionIconFrame()
        }
    }
}

internal actual fun requestClientTouchPauseMenu() {
    nativePauseMenuHandler.post { showAndroidAeroPauseMenu() }
}

internal actual fun runOnPlatformRenderThread(action: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) action() else nativePauseMenuHandler.post(action)
}

/** Android services that need the host handle after the framework entry point returns. */
internal object AndroidUiRuntime {
    private val lock = Any()

    @Volatile
    private var host: UiHost? = null

    private var launcherExecutor: java.util.concurrent.Executor? = null
    private var gameSurfaceFactory: (() -> UiSurface)? = null
    private var suspendLauncherUi: (() -> Unit)? = null
    private var restoreLauncherUi: (() -> Unit)? = null
    private var gameSurface: UiSurface? = null
    private var openingGame = false
    private val surfaceCloseListeners = java.util.IdentityHashMap<UiSurface, MutableList<() -> Unit>>()

    fun install(
        host: UiHost,
        launcherSurface: UiSurface,
        suspendLauncher: () -> Unit,
        restoreLauncher: () -> Unit,
        createGameSurface: () -> UiSurface
    ) {
        this.host = host
        launcherExecutor = launcherSurface.uiExecutor()
        suspendLauncherUi = suspendLauncher
        restoreLauncherUi = restoreLauncher
        gameSurfaceFactory = createGameSurface
    }

    fun clear(host: UiHost) {
        val pendingListeners: List<() -> Unit>
        val toClose = synchronized(lock) {
            if (this.host !== host) return
            this.host = null
            launcherExecutor = null
            gameSurfaceFactory = null
            suspendLauncherUi = null
            restoreLauncherUi = null
            openingGame = false
            UI.nativeWorldOwnsSurface = false
            pendingListeners = surfaceCloseListeners.values.flatten()
            surfaceCloseListeners.clear()
            gameSurface.also { gameSurface = null }
        }
        toClose?.close()
        pendingListeners.forEach { it() }
    }

    fun openGameScreen() {
        val launcher = launcherExecutor ?: error("RWPP Android UI has not been started")
        launcher.execute {
            val currentHost = host ?: return@execute
            val surface: UiSurface
            synchronized(lock) {
                val current = gameSurface
                if (openingGame) {
                    return@execute
                }
                surface = current?.takeUnless { it.isClosed } ?: checkNotNull(gameSurfaceFactory).invoke()
                    .also { gameSurface = it }
                openingGame = true
                UI.nativeWorldOwnsSurface = true
            }
            try {
                suspendLauncherUi?.invoke()
                currentHost.openScreen("game", surface)
            } catch (failure: Throwable) {
                gameSurfaceClosed(currentHost, surface, restore = true)
                throw failure
            }
        }
    }

    fun closeGameScreen() {
        val current = synchronized(lock) { gameSurface }
        current?.close()
    }

    fun closeGameScreenAndNotify(onClosed: () -> Unit): Boolean {
        val current = synchronized(lock) {
            val active = gameSurface?.takeUnless { it.isClosed }
            if (active == null) {
                null
            } else {
                surfaceCloseListeners.getOrPut(active) { mutableListOf() }.add(onClosed)
                active
            }
        }
        if (current == null) {
            onClosed()
            return false
        }
        current.close()
        return true
    }

    fun gameSurfaceClosed(host: UiHost, surface: UiSurface, restore: Boolean) {
        val restoreUi: (() -> Unit)?
        val listeners: List<() -> Unit>
        synchronized(lock) {
            listeners = surfaceCloseListeners.remove(surface).orEmpty()
            if (this.host !== host || gameSurface !== surface) {
                restoreUi = null
            } else {
                gameSurface = null
                openingGame = false
                UI.nativeWorldOwnsSurface = false
                restoreUi = restoreLauncherUi
            }
        }
        if (restore) restoreUi?.invoke()
        listeners.forEach { it() }
    }

    fun canResume(): Boolean = runCatching {
        host?.services()?.find(GameUi::class.java)?.snapshot()?.canResume == true
    }.getOrDefault(false)

    fun mapName(displayName: String): String = runCatching {
        host?.services()?.find(GameUi::class.java)?.mapName(displayName)
    }.getOrNull()?.takeIf(String::isNotBlank) ?: displayName
}

/** Android UI entry point. The host owns the Activity and the game engine lifecycle. */
class RwppUiFramework : UiFramework {
    private val started = AtomicBoolean(false)

    override fun start(host: UiHost) {
        check(started.compareAndSet(false, true)) { "RWPP Android UI has already been started" }
        val activity = host.platform() as? ComponentActivity
            ?: throw IllegalArgumentException("RWPP Android UI requires a ComponentActivity host")
        initializeKoin(activity)
        registerClientConfigSerializers()
        val configIO = appKoin.get<ConfigIO>()
        configIO.readAllConfig()
        if (appKoin.get<Settings>().migrateTerrainEdgeBuildingPreference()) {
            configIO.saveConfig(appKoin.get<Settings>())
        }
        ProductTranslations.install()
        installUiApiBridges()
        val documents = appKoin.get<AppContext>() as io.github.rwpp.android.impl.AppContextImpl
        io.github.rwpp.api.ui.core.ExtensionFileBridge.openDocumentResult = documents::openDocument
        io.github.rwpp.api.ui.core.ExtensionFileBridge.saveDocument = documents::saveDocument
        appKoin.get<AppContext>().init()
        runBlocking { appKoin.get<Game>().load {} }
        val surface = host.createSurface()

        surface.uiExecutor().execute {
            if (surface.isClosed || activity.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                surface.close()
                return@execute
            }

            isLoading = false
            loadingMessage = ""
            activity.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            AndroidExtensionPageHost.install(activity)
            val composeView = ComposeView(AndroidExtensionResources.context(activity)).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent { MainComposeContent(foregroundInsets = androidContentInsets(activity.window)) }
            }
            val restoreKeys = installVolumeKeyMapping(activity)
            val appContext = activity.applicationContext
            val memoryCallbacks = object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                        io.github.rwpp.mixin.android.AndroidMemoryOptimizer.trimCaches(
                            aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
                        )
                    }
                }

                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                @Deprecated("Deprecated in Android API 34")
                override fun onLowMemory() {
                    io.github.rwpp.mixin.android.AndroidMemoryOptimizer.trimCaches(aggressive = true)
                }
            }
            appContext.registerComponentCallbacks(memoryCallbacks)
            AndroidUiRuntime.install(
                host,
                surface,
                suspendLauncher = {
                    if (!surface.isClosed) {
                        UI.captureSuspendedExtensionPage(UI.liveNavigator)
                        composeView.disposeComposition()
                        composeView.visibility = View.GONE
                    }
                },
                restoreLauncher = {
                    surface.uiExecutor().execute {
                        if (!surface.isClosed) {
                            composeView.setContent { MainComposeContent(foregroundInsets = androidContentInsets(activity.window)) }
                            composeView.visibility = View.VISIBLE
                        }
                    }
                },
                createGameSurface = { createGameSurface(host, surface) }
            )
            io.github.rwpp.api.game.AndroidGameScreens.open = AndroidUiRuntime::openGameScreen
            io.github.rwpp.api.game.AndroidGameScreens.close = AndroidUiRuntime::closeGameScreen
            io.github.rwpp.api.game.AndroidGameScreens.closeAndAwait = AndroidUiRuntime::closeGameScreenAndNotify
            val gameScreenHandle = host.services().registerScreen("game-start", surface.uiExecutor()) {
                AndroidUiRuntime.openGameScreen()
            }
            val closeHandle = surface.onClose {
                runCatching { appContext.unregisterComponentCallbacks(memoryCallbacks) }
                gameScreenHandle.close()
                io.github.rwpp.api.game.AndroidGameScreens.open = null
                io.github.rwpp.api.game.AndroidGameScreens.close = null
                io.github.rwpp.api.game.AndroidGameScreens.closeAndAwait = null
                restoreKeys()
                AndroidExtensionPageHost.uninstall(activity)
                composeView.disposeComposition()
                AndroidUiRuntime.clear(host)
            }
            try {
                surface.attach(composeView)
            } catch (failure: Throwable) {
                runCatching { appContext.unregisterComponentCallbacks(memoryCallbacks) }
                closeHandle.close()
                restoreKeys()
                AndroidExtensionPageHost.uninstall(activity)
                composeView.disposeComposition()
                AndroidUiRuntime.clear(host)
                surface.close()
                throw failure
            }
        }
    }

    private fun createGameSurface(host: UiHost, launcherSurface: UiSurface): UiSurface {
        val surface = host.createGameSurface()
        val emptyCleanup: () -> Unit = {}
        val contentCleanup = AtomicReference(emptyCleanup)
        surface.onClose {
            contentCleanup.getAndSet(emptyCleanup).invoke()
            AndroidUiRuntime.gameSurfaceClosed(host, surface, restore = !launcherSurface.isClosed)
        }
        surface.attachFactory { nativeActivity ->
            val gameActivity = nativeActivity as? Activity
                ?: throw IllegalArgumentException("Android game surfaces require an Activity owner")
            gameActivity.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            val container = object : FrameLayout(gameActivity) {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    val handled = super.dispatchTouchEvent(event)
                    // Returning true keeps the event inside the Compose layer and stops the
                    // window from offering it to the native game view underneath.
                    return if (gameInputBlockedByNavigator()) true else handled
                }

                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    val handled = super.dispatchKeyEvent(event)
                    return if (gameInputBlockedByNavigator()) true else handled
                }
            }
            val composeView = ComposeView(AndroidExtensionResources.context(gameActivity)).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent { MainComposeContent(showBackground = false, foregroundInsets = androidContentInsets(gameActivity.window)) }
            }
            AndroidHudSurface.attach(composeView)
            container.addView(
                composeView, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            val restoreKeys = installVolumeKeyMapping(gameActivity, gameWindow = true)
            val cleaned = AtomicBoolean()
            val cleanup: () -> Unit = {
                if (cleaned.compareAndSet(false, true)) {
                    AndroidHudSurface.detach(composeView)
                    restoreKeys()
                    composeView.disposeComposition()
                }
            }
            contentCleanup.set(cleanup)
            container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit

                override fun onViewDetachedFromWindow(view: View) {
                    if (!surface.isClosed) {
                        cleanup()
                        contentCleanup.compareAndSet(cleanup, emptyCleanup)
                    }
                }
            })
            container
        }
        return surface
    }

    private fun initializeKoin(activity: ComponentActivity) {
        appKoin.declare(activity, secondaryTypes = listOf(Context::class, Activity::class))
        ApiRuntime.configureKoin {
            modules(io.github.rwpp.client.api.clientServices)
            modules(ConfigModule::class, LogicModule::class, AndroidModule::class, CompModule::class, UIModule::class)
        }
    }

    private fun installVolumeKeyMapping(activity: Activity, gameWindow: Boolean = false): () -> Unit {
        val window = activity.window
        val original = window.callback ?: return {}
        val closed = AtomicBoolean(false)
        var volumeUpDownTime = 0L
        var volumeDownDownTime = 0L
        val wrapped = object : Window.Callback by original {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (!gameWindow) return original.dispatchTouchEvent(event)
                val action = event.actionMasked
                when (action) {
                    MotionEvent.ACTION_DOWN -> {
                        val point = Offset(event.x, event.y)
                        HudQueuePopupTouch.down(point)
                        CommandHover.touchDown(point)
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        HudQueuePopupTouch.dismiss()
                        CommandHover.clear()
                    }
                }
                val handled = original.dispatchTouchEvent(event)
                // Preserve immediate tap feedback. Move events use the normal frame scheduler,
                // including when both pointers belong to a native selection box.
                if (action != MotionEvent.ACTION_MOVE) Snapshot.sendApplyNotifications()
                return handled
            }

            override fun onMenuItemSelected(featureId: Int, item: MenuItem): Boolean {
                if (gameWindow && item.itemId == ANDROID_SETTINGS_OPTION && openAndroidAeroSettings()) return true
                return original.onMenuItemSelected(featureId, item)
            }

            override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
                if (gameWindow && featureId == Window.FEATURE_OPTIONS_PANEL && showAndroidAeroPauseMenu()) return false
                return original.onMenuOpened(featureId, menu)
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (gameWindow && event.keyCode == KeyEvent.KEYCODE_MENU &&
                    UI.liveNavigator?.current is GameScreen
                ) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) showAndroidAeroPauseMenu()
                    return true
                }
                if (runCatching { appKoin.get<Settings>().enableVolumeKeyMapping }.getOrDefault(false)) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_VOLUME_UP -> {
                            when (event.action) {
                                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                                    volumeUpDownTime = event.downTime
                                    dispatchSyntheticKey(
                                        original,
                                        KeyEvent.ACTION_DOWN,
                                        KeyEvent.KEYCODE_SHIFT_LEFT,
                                        volumeUpDownTime
                                    )
                                }

                                KeyEvent.ACTION_UP -> {
                                    dispatchSyntheticKey(
                                        original,
                                        KeyEvent.ACTION_UP,
                                        KeyEvent.KEYCODE_SHIFT_LEFT,
                                        volumeUpDownTime
                                    )
                                    volumeUpDownTime = 0L
                                }
                            }
                            return true
                        }

                        KeyEvent.KEYCODE_VOLUME_DOWN -> {
                            when (event.action) {
                                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                                    volumeDownDownTime = event.downTime
                                    dispatchSyntheticKey(
                                        original,
                                        KeyEvent.ACTION_DOWN,
                                        KeyEvent.KEYCODE_S,
                                        volumeDownDownTime
                                    )
                                }

                                KeyEvent.ACTION_UP -> {
                                    dispatchSyntheticKey(
                                        original,
                                        KeyEvent.ACTION_UP,
                                        KeyEvent.KEYCODE_S,
                                        volumeDownDownTime
                                    )
                                    volumeDownDownTime = 0L
                                }
                            }
                            return true
                        }
                    }
                }
                return original.dispatchKeyEvent(event)
            }
        }
        window.callback = wrapped

        return {
            if (closed.compareAndSet(false, true) && window.callback === wrapped) {
                window.callback = original
            }
        }
    }

    private fun dispatchSyntheticKey(callback: Window.Callback, action: Int, keyCode: Int, downTime: Long) {
        val now = SystemClock.uptimeMillis()
        callback.dispatchKeyEvent(KeyEvent(downTime.takeIf { it != 0L } ?: now, now, action, keyCode, 0))
    }
}

@Composable
internal actual fun PlatformBackgroundLayer(path: String) {
    if (path.isBlank()) return
    val context = LocalContext.current
    val loader = remember(context) {
        ImageLoader.Builder(context).components { add(GifDecoder.Factory()) }.build()
    }
    AsyncImage(
        model = java.io.File(path),
        imageLoader = loader,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize()
    )
}
