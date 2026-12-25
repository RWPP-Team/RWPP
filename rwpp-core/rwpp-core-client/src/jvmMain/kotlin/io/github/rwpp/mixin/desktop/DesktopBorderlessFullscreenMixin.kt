/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.desktop

import com.corrodinggames.rts.appFramework.GameViewInterface
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.files.FileLoader
import com.corrodinggames.rts.gameFramework.utility.IniFile
import io.github.rwpp.appKoin
import io.github.rwpp.config.CoreData
import io.github.rwpp.config.DesktopWindowBounds
import io.github.rwpp.config.Settings
import io.github.rwpp.desktop.WindowsWindowPlacement
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.Args
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyArg
import kim.der.relaycn.asm.api.annotation.ModifyArgs
import kim.der.relaycn.asm.api.annotation.ModifyExpressionValue
import kim.der.relaycn.asm.api.annotation.ModifyVariable
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapOperation
import org.lwjgl.input.Cursor
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.Display
import org.lwjgl.opengl.DisplayMode
import org.newdawn.slick.AppGameContainer
import org.newdawn.slick.opengl.renderer.Renderer
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private val fullscreenRequestedAtLaunch = AtomicBoolean()
private var restoredWindowLocation = false
private var maximizedBoundsAtLaunch: DesktopWindowBounds? = null
private var windowedModeAtLaunch: DisplayMode? = null
private const val UNDECORATED = "org.lwjgl.opengl.Window.undecorated"
private val isWindows = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)

// Some Windows OpenGL drivers promote a borderless window that exactly matches the
// monitor to exclusive fullscreen, briefly blanking the display on focus changes.
private fun borderlessDisplayHeight(screenHeight: Int): Int =
    if (isWindows) screenHeight + 1 else screenHeight

interface DesktopWindowResolutionAccess {
    fun setStartupWindowWidth(value: Int)
    fun setStartupWindowHeight(value: Int)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object DesktopMouseEdgeScrollMixin {
    @WrapOperation(
        method = "update(F)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com.corrodinggames.rts.appFramework.GameViewInterface.isFullscreen()Z",
        ),
        require = 1,
    )
    fun allowFullscreenEdgeScroll(view: GameViewInterface, original: Operation<Boolean>): Boolean =
        original.call(view) && (appKoin.getOrNull<Settings>()?.mouseMoveView ?: true)
}

/** The launcher creates the Slick display before the engine loads its window preferences. */
@AsmMixin("com/corrodinggames/rts/java/MainLauncher")
object DesktopFullscreenLaunchMixin {
    private var restoredBounds: DesktopWindowBounds? = null
    private var noDisplay = false

    @ModifyVariable(
        method = "parseArguments([Ljava/lang/String;)V",
        at = At(InjectionPoint.HEAD),
        argsOnly = true,
        index = 1,
        require = 1,
    )
    fun restoreWindowSize(args: Array<String>): Array<String> {
        restoredBounds = null
        maximizedBoundsAtLaunch = null
        windowedModeAtLaunch = null
        noDisplay = args.any { it.trim().equals("-nodisplay", ignoreCase = true) }
        if (noDisplay) return args
        val data = appKoin.getOrNull<CoreData>() ?: return args
        val explicitWindowOptions = setOf("-width", "-height", "-fullscreen")
        if (args.none { it.trim().lowercase() in explicitWindowOptions }) {
            maximizedBoundsAtLaunch = data.windowsMaximizedWindowBounds
        }
        val bounds = data.desktopWindowBounds ?: return args
        if (bounds.width <= 0 || bounds.height <= 0) return args
        restoredBounds = bounds
        // The launcher takes the last occurrence, so explicit dimensions still take precedence.
        return arrayOf("-width", bounds.width.toString(), "-height", bounds.height.toString()) + args
    }

    @ModifyArgs(
        method = "parseArguments([Ljava/lang/String;)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com.corrodinggames.rts.java.SlickGameContainer.<init>(Lorg/newdawn/slick/Game;IIZ)V",
        ),
        require = 2,
    )
    fun configureStartupDisplay(args: Args) {
        val requestedFullscreen = args.get<Boolean>(3)
        fullscreenRequestedAtLaunch.set(requestedFullscreen && !noDisplay)
        args.set(3, false)
        if (noDisplay || (!requestedFullscreen && !savedFullscreenPreference())) return

        windowedModeAtLaunch = DisplayMode(args.get<Int>(1), args.get<Int>(2))
        val mode = Display.getDesktopDisplayMode()
        args.set(1, mode.width)
        args.set(2, borderlessDisplayHeight(mode.height))
        System.setProperty(UNDECORATED, "true")
        restoredBounds = null
        maximizedBoundsAtLaunch = null
    }

    @ModifyArg(
        method = "parseArguments([Ljava/lang/String;)V",
        index = 0,
        at = At(InjectionPoint.INVOKE, target = "org.lwjgl.opengl.Display.setResizable(Z)V"),
        require = 1,
    )
    fun restoreWindowLocation(resizable: Boolean): Boolean {
        val bounds = restoredBounds ?: return resizable
        restoredBounds = null
        val visible = runCatching {
            val window = Rectangle(bounds.x, bounds.y, bounds.width, bounds.height)
            GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any {
                it.defaultConfiguration.bounds.intersects(window)
            }
        }.getOrDefault(false)
        if (visible) {
            Display.setLocation(bounds.x, bounds.y)
            restoredWindowLocation = true
        }
        return resizable
    }

    // The native settings singleton is initialized after the first loading frame.
    private fun savedFullscreenPreference(): Boolean = runCatching {
        val file = File(FileLoader.convertAbstractPath("/SD/rustedWarfare/preferences.ini"))
        if (!file.isFile) return false
        val settings = IniFile(file.path)
        settings.getBoolean("settings", "slick2dFullScreen", false) ||
            settings.getBoolean("settings", "slick2dBorderless", false)
    }.getOrDefault(false)
}

/** Use Slick's native borderless branch so the AWT input window can take focus. */
@AsmMixin("com/corrodinggames/rts/java/SlickMainGame")
@AddInterface(interfaces = ["io/github/rwpp/mixin/desktop/DesktopWindowResolutionAccess"])
object DesktopBorderlessFullscreenMixin : DesktopWindowResolutionAccess {
    @Accessor("requestedWidth")
    override fun setStartupWindowWidth(value: Int): Unit = error("Replaced by ASM-Framework")

    @Accessor("requestedHeight")
    override fun setStartupWindowHeight(value: Int): Unit = error("Replaced by ASM-Framework")

    private val wasUndecorated = ThreadLocal.withInitial { false }
    private var windowedCursor: Cursor? = null
    private var usingSystemCursor = false

    @AsmInject(
        method = "init(Lorg/newdawn/slick/GameContainer;)V",
        target = InjectionPoint.HEAD,
        require = 1,
    )
    fun restoreStartupWindow() {
        val bounds = maximizedBoundsAtLaunch ?: return
        maximizedBoundsAtLaunch = null
        if (Display.isFullscreen() || java.lang.Boolean.getBoolean(UNDECORATED)) return
        if (!WindowsWindowPlacement.restoreMaximized(bounds)) return

        // LWJGL publishes the new client size during update. Set Slick's viewport
        // now because the loading screen draws before the game's resize handler runs.
        Display.processMessages()
        Display.update(false)
        val width = Display.getWidth()
        val height = Display.getHeight()
        val renderer = Renderer.get()
        renderer.initDisplay(width, height)
        renderer.enterOrtho(width, height)
    }

    @AsmInject(method = "init(Lorg/newdawn/slick/GameContainer;)V", target = InjectionPoint.RETURN, require = 1)
    fun initializeCursor() {
        windowedCursor = Mouse.getNativeCursor()
        usingSystemCursor = false
        updateFullscreenCursor()
    }

    @AsmInject(method = "applyResolution()V", target = InjectionPoint.RETURN, require = 1)
    fun updateFullscreenCursor() {
        if (!Mouse.isCreated()) return
        val fullscreen = Display.isFullscreen() || java.lang.Boolean.getBoolean(UNDECORATED)
        if (fullscreen && Mouse.isGrabbed()) Mouse.setGrabbed(false)
        if (fullscreen == usingSystemCursor) return
        // Let the window manager supply a visible pointer throughout fullscreen mode.
        Mouse.setNativeCursor(if (fullscreen) null else windowedCursor)
        usingSystemCursor = fullscreen
    }

    @AsmInject(method = "applyResolution()V", target = InjectionPoint.HEAD, require = 1)
    fun useBorderlessFullscreen(callback: CallbackInfo, self: Any) {
        wasUndecorated.set(java.lang.Boolean.getBoolean(UNDECORATED))
        val settings = runCatching { GameEngine.getInstance()?.settings }.getOrNull() ?: return
        val requestedAtLaunch = fullscreenRequestedAtLaunch.getAndSet(false)
        // Older preferences can select either flag. The desktop toggle writes both together.
        val fullscreen = requestedAtLaunch || settings.slick2dFullScreen || settings.slick2dBorderless
        settings.slick2dFullScreen = fullscreen
        settings.slick2dBorderless = fullscreen
        if (fullscreen) {
            settings.slick2dFullScreenResolution = "native"
        } else if (wasUndecorated.get()) {
            val mode = windowedModeAtLaunch ?: return
            windowedModeAtLaunch = null
            val display = self as DesktopWindowResolutionAccess
            display.setStartupWindowWidth(mode.width)
            display.setStartupWindowHeight(mode.height)
        }
    }

    @ModifyArg(
        method = "applyResolution()V",
        ordinal = 1,
        index = 2,
        at = At(InjectionPoint.INVOKE, target = "com.corrodinggames.rts.java.SlickGameContainer.setDisplayMode(IIZ)V"),
        require = 1,
    )
    fun avoidExclusiveFullscreen(@Suppress("UNUSED_PARAMETER") fullscreen: Boolean): Boolean = false

    @ModifyExpressionValue(
        method = "applyResolution()V",
        ordinal = 0,
        at = At(InjectionPoint.INVOKE, target = "com.corrodinggames.rts.java.SlickGameContainer.getScreenHeight()I"),
        require = 1,
    )
    fun keepFullscreenWindowComposited(screenHeight: Int): Int =
        borderlessDisplayHeight(screenHeight)

    @WrapOperation(
        method = "applyResolution()V",
        ordinal = 0,
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com.corrodinggames.rts.java.SlickGameContainer.setDisplayMode(IIZ)V",
        ),
        require = 1,
    )
    fun applyBorderlessWindow(
        container: AppGameContainer, width: Int, height: Int, fullscreen: Boolean, original: Operation<Unit>,
    ) {
        // LWJGL uses the configured location when it recreates the borderless display.
        if (restoredWindowLocation && Display.isCreated()) {
            Display.setLocation(-1, -1)
            restoredWindowLocation = false
        }
        // Slick skips equal-size windowed modes. LWJGL applies decoration when it creates the window.
        if (!wasUndecorated.get() && Display.isCreated() && !container.isFullscreen &&
            container.width == width && container.height == height
        ) {
            Display.setDisplayMode(Display.getDisplayMode())
        }
        original.call(container, width, height, fullscreen)
    }
}
