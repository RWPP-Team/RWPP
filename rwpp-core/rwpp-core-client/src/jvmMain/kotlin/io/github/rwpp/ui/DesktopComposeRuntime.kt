/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.logic.hud.GameUiPauseState

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.mixin.desktop.DesktopComposeGameAccess
import io.github.rwpp.mixin.desktop.DesktopComposeLauncherAccess
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.logging.logger
import io.github.rwpp.appKoin
import io.github.rwpp.api.ui.aero.isLoading
import io.github.rwpp.api.ui.host.DesktopComposeHostBridge
import io.github.rwpp.api.ui.host.OffscreenComposeRenderer
import io.github.rwpp.api.ui.host.SlickAwtComposeInputListener
import io.github.rwpp.api.ui.host.SlickAwtGlContextBridge
import io.github.rwpp.api.ui.host.UiFramePacer
import io.github.rwpp.api.ui.hud.HudFrameClock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.lwjgl.opengl.Display
import org.newdawn.slick.GameContainer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CompletableFuture
import org.jetbrains.skia.Picture
import javax.swing.SwingUtilities

/** AWT owns the scene. During gameplay Slick plays the recorded HUD on its own GL context. */
internal object DesktopComposeRuntime {
    @Volatile
    private var enabled = false

    @Volatile
    private var renderer: OffscreenComposeRenderer? = null

    @Volatile
    private var contextBridge: SlickAwtGlContextBridge? = null

    @Volatile
    private var inputListener: SlickAwtComposeInputListener? = null

    @Volatile
    private var attaching = false

    @Volatile
    private var nativeDocumentsCleanupAttempted = false
    private val framePacer = UiFramePacer()
    private val settings by lazy { appKoin.get<io.github.rwpp.config.Settings>() }
    private val modReloads = ConcurrentLinkedQueue<() -> Unit>()

    /** Screen changes must repaint the offscreen texture, otherwise the menu wallpaper lingers. */
    @Volatile
    private var lastGameplayOwnership = false
    private val perfLogEnabled = java.lang.Boolean.getBoolean("rwpp.perfLog")
    private var perfWindowStart = 0L
    private var perfFrames = 0
    private var perfPrepareCount = 0
    private var perfDrawCount = 0
    private var perfPrepareNs = 0L
    private var perfDrawNs = 0L
    private var perfWorldCanvasNs = 0L
    private var perfBlitNs = 0L
    private var perfMaxFrameNs = 0L
    private var perfLastFrameNs = 0L

    // Exactly one outstanding recording. The EDT owns the scene, Slick owns all GL objects.
    // Never queue up frames if a cold mod action panel takes longer than one game frame.
    private var pendingHud: CompletableFuture<Picture?>? = null

    private fun discardHud() {
        val pending = pendingHud ?: return
        pendingHud = null
        pending.thenAccept { it?.close() }
    }

    private fun presentHud(scene: OffscreenComposeRenderer, picture: Picture) {
        val start = if (perfLogEnabled) System.nanoTime() else 0L
        picture.use { scene.drawRecordedHud(it) }
        if (perfLogEnabled) {
            perfDrawCount++
            perfDrawNs += System.nanoTime() - start
        }
    }

    private val extensionIconsRequested = java.util.concurrent.atomic.AtomicBoolean()

    fun requestExtensionIconFrame() {
        if (extensionIconsRequested.compareAndSet(false, true)) requestFrame()
    }

    fun requestFrame() {
        framePacer.request()
    }

    suspend fun <T> runModReload(action: () -> T): T = suspendCancellableCoroutine { result ->
        val reload = { if (result.isActive) result.resumeWith(runCatching(action)) }
        modReloads.add(reload)
        result.invokeOnCancellation { modReloads.remove(reload) }
    }

    /** Runs [action] on the Slick/LWJGL render thread where the OpenGL context is current. */
    fun postOnRenderThread(action: () -> Unit) {
        if (runCatching { Display.isCurrent() }.getOrDefault(false)) {
            action()
        } else {
            modReloads.add(action)
            framePacer.request()
        }
    }

    /** A native reload occupies the Slick thread. Present progress without pumping game tasks. */
    fun presentModProgress() {
        val scene = renderer ?: return
        val bridge = contextBridge ?: return
        if (!Display.isCurrent()) return
        bridge.call { scene.render() }
        scene.drawToScreen()
        Display.swapBuffers()
    }

    fun enable() {
        enabled = true
    }

    fun isAttached(): Boolean = renderer != null || attaching

    fun render(game: Any, nativeContainer: Any) {
        val nativeGame = game as? DesktopComposeGameAccess ?: return
        if (!enabled || !nativeGame.loadStarted() || nativeGame.gameEngine() == null) return
        val container = nativeContainer as GameContainer
        // The engine skips updateFrameInternal while its main menu is open.
        io.github.rwpp.api.ApiRuntime.pumpHeadlessFrame()
        val scene = renderer ?: run {
            attaching = true
            try {
                // Game startup invokes the Slick-owned game dispatcher. Keep this phase on the
                // Slick thread and finish it before the Compose dispatcher is created on AWT.
                cleanupNativeMenuDocuments(nativeGame)
                runBlocking { appKoin.get<Game>().load { } }

                val bridge = SlickAwtGlContextBridge()
                val createdRenderer = bridge.call {
                    val displayCurrent = Display.isCurrent()
                    logger().info(
                        "Creating RWPP desktop Compose scene on thread='${Thread.currentThread().name}#${Thread.currentThread().id}', " +
                                "awtEdt=${SwingUtilities.isEventDispatchThread()}, Display.isCurrent=$displayCurrent"
                    )
                    check(displayCurrent) { "Slick's Display context is not current while creating Compose scene" }
                    val gameScreen = appKoin.get<GameScreen>()
                    val activeGame = appKoin.get<Game>()
                    val hostBridge = object : DesktopComposeHostBridge {
                        override fun onFrameTick() = HudFrameClock.tick()
                        override fun isGameplayActive(): Boolean = navigatorHoldsGameScreen()
                        override fun hasExternalMouseCapture(): Boolean =
                            io.github.rwpp.game.building.BuildingPlanningController.hasDesktopMouseCapture()
                        override fun isBackKeyRoutable(): Boolean {
                            if (gameInputBlockedByNavigator() || isShowSendMessageDialog) return false
                            return gameScreen.showPauseMenu || gameScreen.isEditMode
                        }
                        override fun blocksGameWorldInput(): Boolean =
                            gameInputBlockedByNavigator() ||
                                    activeGame.state.state == io.github.rwpp.api.State.Menu ||
                                    gameScreen.showPauseMenu ||
                                    gameScreen.isEditMode ||
                                    gameScreen.sandboxEditorDialogOpen ||
                                    gameScreen.endGameSummaryOpen ||
                                    isShowSendMessageDialog
                        override fun allowsNativeOverlayHotkeys(): Boolean =
                            !GameUiPauseState.blocked && !UI.showPlayerList &&
                                    !gameScreen.endGameSummaryOpen &&
                                    UI.dialogContent == null && UI.briefing == null &&
                                    UI.warning == null && UI.question == null
                    }
                    val created = OffscreenComposeRenderer(hostBridge)
                    try {
                        created._input = container.input
                        created.updateBounds(container.width, container.height)
                        isLoading = false
                        created.setContent { MainComposeContent() }
                        created
                    } catch (error: Throwable) {
                        runCatching { created.close() }
                        throw error
                    }
                }

                val listener = SlickAwtComposeInputListener(createdRenderer, bridge, ::requestFrame)
                container.input.addPrimaryListener(listener)
                renderer = createdRenderer
                contextBridge = bridge
                inputListener = listener
                appKoin.get<io.github.rwpp.AppContext>().onExit {
                    // Compose callbacks run inside the synchronous Slick input bridge, so this
                    // call is reentrant on AWT with the same Display context already borrowed.
                    container.input.removeListener(listener)
                    bridge.call {
                        discardHud()
                        io.github.rwpp.graphics.releaseNativeHudTarget()
                        DesktopWorldCanvases.close()
                        createdRenderer.close()
                    }
                    renderer = null
                    inputListener = null
                    contextBridge = null
                }
                logger().info("RWPP desktop Compose scene attached to game window")
                createdRenderer
            } finally {
                attaching = false
            }
        }
        val bridge = contextBridge ?: return
        // Native updates hold gameUpdateLock, which AWT must acquire to present progress.
        while (true) (modReloads.poll() ?: break).invoke()
        // Runs on the Slick thread that owns the LWJGL window, outside the AWT GL bridge.
        // The HUD frame pacer can skip a Compose frame, so this state must not be gated by it.
        val engine = GameEngine.getInstance()
        if (extensionIconsRequested.getAndSet(false) && engine != null) {
            // A paused menu never binds JavaCanvas to the window. Borrow Slick's current
            // graphics only for the native icon pass, including the final GL readback.
            synchronized(engine.renderLock) {
                val canvas = engine.graphics as? com.corrodinggames.rts.java.JavaCanvas
                if (canvas != null) {
                    val previous = canvas.slickGraphics
                    try {
                        if (previous == null) canvas.slickGraphics = container.graphics
                        if (renderExtensionIcons()) requestExtensionIconFrame()
                    } finally {
                        canvas.slickGraphics = previous
                    }
                }
            }
        }
        val nativeWorld = engine?.let {
            nativeMapOwnsSurface(
                it.gameLoopActive, it.map?.mapLoaded == true, it.currentMapPath,
                networkGameStarted = it.networkEngine?.let { net -> net.networked && net.gameStarted } == true,
            )
        } ?: false
        val wallpaperChanged = UI.nativeWorldOwnsSurface != nativeWorld
        if (wallpaperChanged) UI.nativeWorldOwnsSurface = nativeWorld
        val gameplay = scene.syncSystemShortcutGate()
        val gameplayChanged = gameplay != lastGameplayOwnership
        if (gameplayChanged) {
            lastGameplayOwnership = gameplay
            framePacer.request()
        }
        val perfFrameStart = if (perfLogEnabled) System.nanoTime() else 0L
        val resize = scene.framebufferWidth != Display.getWidth() || scene.framebufferHeight != Display.getHeight()
        val transition = wallpaperChanged || gameplayChanged || resize
        val pending = pendingHud
        if (transition || !gameplay) {
            discardHud()
        } else if (pending != null && pending.isDone) {
            pendingHud = null
            pending.join()?.let { presentHud(scene, it) }
        }
        if (pendingHud == null && (transition || framePacer.shouldRender(System.nanoTime(), settings.hudRefreshRate))) {
            val prepStart = if (perfLogEnabled) System.nanoTime() else 0L
            // Keep native sampling, input callbacks and layout synchronized with the game.
            // Only the CPU recording of the prepared scene overlaps the next native frame.
            val record = gameplay && !transition
            val needsDraw = bridge.callOnAwt {
                if (transition) scene.forceFrame()
                val dirty = scene.prepareFrame()
                if (dirty && record) {
                    val result = CompletableFuture<Picture?>()
                    pendingHud = result
                    SwingUtilities.invokeLater {
                        try {
                            result.complete(scene.recordPreparedHud())
                        } catch (failure: Throwable) {
                            result.completeExceptionally(failure)
                        }
                    }
                }
                dirty
            }
            if (perfLogEnabled) {
                perfPrepareCount++
                perfPrepareNs += System.nanoTime() - prepStart
            }
            if (needsDraw && !record) {
                val drawStart = if (perfLogEnabled) System.nanoTime() else 0L
                bridge.call { scene.drawPreparedFrame() }
                if (perfLogEnabled) {
                    perfDrawCount++
                    perfDrawNs += System.nanoTime() - drawStart
                }
            }
        }
        val wcStart = if (perfLogEnabled) System.nanoTime() else 0L
        engine?.let { DesktopWorldCanvases.draw(it) }
        val blitStart = if (perfLogEnabled) System.nanoTime() else 0L
        if (perfLogEnabled) perfWorldCanvasNs += blitStart - wcStart
        // This method only composites an existing GL texture. Keep it on Slick's
        // current context instead of transferring that context to AWT every game frame.
        scene.drawToScreen()
        if (perfLogEnabled) {
            val now = System.nanoTime()
            perfBlitNs += now - blitStart
            perfFrames++
            if (perfLastFrameNs != 0L) {
                val dt = now - perfLastFrameNs
                if (dt > perfMaxFrameNs) perfMaxFrameNs = dt
            }
            perfLastFrameNs = now
            if (perfWindowStart == 0L) perfWindowStart = perfFrameStart
            val elapsedNs = now - perfWindowStart
            if (elapsedNs >= 2_000_000_000L) {
                val secs = elapsedNs / 1_000_000_000.0
                logger().info(
                    String.format(
                        "RWPP_PERF fps=%.1f maxFrameMs=%.2f prep=%d(avg=%.3fms) draw=%d(avg=%.3fms) worldCanvasAvg=%.3fms blitAvg=%.3fms",
                        perfFrames / secs,
                        perfMaxFrameNs / 1_000_000.0,
                        perfPrepareCount,
                        if (perfPrepareCount > 0) perfPrepareNs / 1_000_000.0 / perfPrepareCount else 0.0,
                        perfDrawCount,
                        if (perfDrawCount > 0) perfDrawNs / 1_000_000.0 / perfDrawCount else 0.0,
                        if (perfFrames > 0) perfWorldCanvasNs / 1_000_000.0 / perfFrames else 0.0,
                        if (perfFrames > 0) perfBlitNs / 1_000_000.0 / perfFrames else 0.0,
                    )
                )
                perfWindowStart = now
                perfFrames = 0
                perfPrepareCount = 0
                perfDrawCount = 0
                perfPrepareNs = 0L
                perfDrawNs = 0L
                perfWorldCanvasNs = 0L
                perfBlitNs = 0L
                perfMaxFrameNs = 0L
            }
        }
        // Fixed-function Compose compositing invalidates Slick's cached shader/texture bindings.
        // Match the native cache reset below: the scoped renderer restored the incoming program,
        // which may be nonzero, while currentShader=null means the native path assumes program 0.
        org.lwjgl.opengl.GL20.glUseProgram(0)
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0)
        org.lwjgl.opengl.GL13.glClientActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0)
        com.corrodinggames.rts.java.JavaCanvas.currentShader = null
        com.corrodinggames.rts.java.JavaCanvas.lastBoundGraphics = null
        org.newdawn.slick.opengl.TextureImpl.unbind()
    }

    /** Compose replaces the native menu stack, so release the hidden LibRocket document stack once. */
    private fun cleanupNativeMenuDocuments(game: DesktopComposeGameAccess) {
        if (nativeDocumentsCleanupAttempted) return
        nativeDocumentsCleanupAttempted = true
        runCatching {
            val launcher = game.mainLauncher() ?: return
            val rocket = (launcher as? DesktopComposeLauncherAccess)?.libRocket() ?: return
            rocket.closeActiveDocument()
            rocket.clearHistory()
        }.onFailure { error ->
            logger().info("Could not release the hidden LibRocket menu stack: ${error.message}")
        }
    }
}
