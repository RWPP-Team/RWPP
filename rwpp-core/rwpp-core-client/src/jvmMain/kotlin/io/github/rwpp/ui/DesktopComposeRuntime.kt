/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.logic.hud.GameUiPauseState

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.java.SlickMainGame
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
import javax.swing.SwingUtilities

/** Compose owns its scene on AWT; each operation borrows Slick's current Display context. */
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

    private val engineField by lazy {
        SlickMainGame::class.java.getDeclaredField("gameEngine").apply { isAccessible = true }
    }
    private val loadedField by lazy {
        SlickMainGame::class.java.getDeclaredField("loadStarted").apply { isAccessible = true }
    }

    fun enable() {
        enabled = true
    }

    fun isAttached(): Boolean = renderer != null || attaching

    fun render(game: Any, nativeContainer: Any) {
        if (!enabled || !loadedField.getBoolean(game) || engineField.get(game) == null) return
        val container = nativeContainer as GameContainer
        // The engine skips updateFrameInternal while its main menu is open.
        io.github.rwpp.api.ApiRuntime.pumpHeadlessFrame()
        val scene = renderer ?: run {
            attaching = true
            try {
                // Game startup invokes the Slick-owned game dispatcher. Keep this phase on the
                // Slick thread and finish it before the Compose dispatcher is created on AWT.
                cleanupNativeMenuDocuments(game)
                runBlocking { appKoin.get<Game>().load { } }

                val bridge = SlickAwtGlContextBridge()
                val createdRenderer = bridge.call {
                    val displayCurrent = Display.isCurrent()
                    logger().info(
                        "Creating RWPP desktop Compose scene on thread='${Thread.currentThread().name}#${Thread.currentThread().id}', " +
                                "awtEdt=${SwingUtilities.isEventDispatchThread()}, Display.isCurrent=$displayCurrent"
                    )
                    check(displayCurrent) { "Slick's Display context is not current while creating Compose scene" }
                    val hostBridge = object : DesktopComposeHostBridge {
                        override fun onFrameTick() = HudFrameClock.tick()
                        override fun isGameplayActive(): Boolean = navigatorHoldsGameScreen()
                        override fun hasExternalMouseCapture(): Boolean =
                            io.github.rwpp.game.building.BuildingPlanningController.hasDesktopMouseCapture()
                        override fun isBackKeyRoutable(): Boolean {
                            if (gameInputBlockedByNavigator() || isShowSendMessageDialog) return false
                            val screen = appKoin.get<GameScreen>()
                            return screen.showPauseMenu || screen.isEditMode
                        }
                        override fun blocksGameWorldInput(): Boolean =
                            gameInputBlockedByNavigator() ||
                                    appKoin.get<Game>().state.state == io.github.rwpp.api.State.Menu ||
                                    appKoin.get<GameScreen>().showPauseMenu ||
                                    appKoin.get<GameScreen>().isEditMode ||
                                    appKoin.get<GameScreen>().sandboxEditorDialogOpen ||
                                    isShowSendMessageDialog
                        override fun allowsNativeOverlayHotkeys(): Boolean =
                            !GameUiPauseState.blocked && !UI.showPlayerList &&
                                    UI.dialogContent == null && UI.briefing == null &&
                                    UI.warning == null && UI.question == null
                    }
                    val created = OffscreenComposeRenderer(hostBridge)
                    try {
                        created._input = container.input
                        created.updateBounds(container.width, container.height)
                        isLoading = false
                        DesktopScopeTreeMetrics.mount {
                            created.setContent {
                                DesktopScopeTreeMetrics.Content {
                                    DesktopScopeTreeProbe { MainComposeContent() }
                                }
                            }
                        }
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
                    bridge.call { DesktopWorldCanvases.close(); createdRenderer.close() }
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
        val nativeWorld = engine?.let {
            nativeMapOwnsSurface(it.gameLoopActive, it.map?.mapLoaded == true, it.currentMapPath)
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
        if (wallpaperChanged || framePacer.shouldRender(System.nanoTime(), settings.hudRefreshRate)) {
            if (DesktopScopeTreeMetrics.isActive) {
                bridge.call {
                    if (wallpaperChanged || gameplayChanged) scene.forceFrame()
                    DesktopScopeTreeMetrics.render(scene)
                }
            } else {
                // Phase 1 on AWT without borrowing the GL context avoids 60Hz wglMakeCurrent GPU stalls
                // on idle frames where Compose has no visual invalidations.
                val prepStart = if (perfLogEnabled) System.nanoTime() else 0L
                val needsDraw = bridge.callOnAwt {
                    if (wallpaperChanged || gameplayChanged) scene.forceFrame()
                    scene.prepareFrame()
                }
                if (perfLogEnabled) {
                    perfPrepareCount++
                    perfPrepareNs += System.nanoTime() - prepStart
                }
                if (needsDraw) {
                    val drawStart = if (perfLogEnabled) System.nanoTime() else 0L
                    bridge.call { scene.drawPreparedFrame() }
                    if (perfLogEnabled) {
                        perfDrawCount++
                        perfDrawNs += System.nanoTime() - drawStart
                    }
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
    private fun cleanupNativeMenuDocuments(game: Any) {
        if (nativeDocumentsCleanupAttempted) return
        nativeDocumentsCleanupAttempted = true
        runCatching {
            val launcher =
                SlickMainGame::class.java.getDeclaredField("mainLauncher").apply { isAccessible = true }.get(game)
                    ?: return
            val rocket = launcher.javaClass.getDeclaredField("libRocket").apply { isAccessible = true }.get(launcher)
                ?: return
            rocket.javaClass.getMethod("closeActiveDocument").invoke(rocket)
            rocket.javaClass.getMethod("clearHistory").invoke(rocket)
        }.onFailure { error ->
            logger().info("Could not release the hidden LibRocket menu stack: ${error.message}")
        }
    }
}
