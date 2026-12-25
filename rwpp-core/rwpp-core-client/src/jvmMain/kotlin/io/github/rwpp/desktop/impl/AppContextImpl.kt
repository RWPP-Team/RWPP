/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.desktop.impl

import com.corrodinggames.librocket.scripts.ScriptEngine
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.AppContext
import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.config.CoreData
import io.github.rwpp.config.DesktopWindowBounds
import io.github.rwpp.desktop.WindowsWindowPlacement
import io.github.rwpp.impl.BaseAppContextImpl
import org.koin.core.annotation.Single
import org.koin.core.component.get
import org.lwjgl.opengl.Display
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlin.concurrent.thread
import kotlin.system.exitProcess

@Single([AppContext::class])
class AppContextImpl : BaseAppContextImpl() {
    private val exitActions = mutableListOf<() -> Unit>()

    override fun onExit(action: () -> Unit) {
        exitActions.add(action)
    }

    override fun isAndroid(): Boolean = false

    override fun isDesktop(): Boolean = true
    override fun externalStoragePath(path: String): String {
        return (System.getProperty("user.dir") + "/$path").replace("\\", "/")
    }

    private fun showTopMostFileDialog(
        title: String,
        mode: Int,
        configure: (FileDialog) -> Unit = {},
    ): Pair<String, String>? {
        val owner = Frame().apply {
            isUndecorated = true
            isAlwaysOnTop = true
            setSize(1, 1)
            setLocationRelativeTo(null)
            runCatching { opacity = 0f }
            isVisible = true
            toFront()
        }
        val dialog = FileDialog(owner, title, mode).apply {
            isAlwaysOnTop = true
            configure(this)
        }
        return try {
            dialog.isVisible = true
            val directory = dialog.directory ?: return null
            val fileName = dialog.file ?: return null
            directory to fileName
        } finally {
            dialog.dispose()
            owner.dispose()
        }
    }

    override fun openFileChooser(onChooseFile: (File) -> Unit) {
        thread(isDaemon = true) {
            val (directory, fileName) = showTopMostFileDialog("选择文件", FileDialog.LOAD) ?: return@thread
            onChooseFile(File(directory, fileName))
        }
    }

    override fun shareFile(
        name: String,
        sourcePath: String,
        openSource: () -> java.io.InputStream,
        onResult: (Result<Unit>) -> Unit
    ) {
        thread(isDaemon = true) {
            val (directory, chosen) = showTopMostFileDialog(
                io.github.rwpp.api.i18n.readI18n("rwpp.replay.saveCopy"),
                FileDialog.SAVE,
            ) {
                it.file = name
            } ?: return@thread
            val result = runCatching {
                val destination = File(directory, chosen)
                require(destination.canonicalFile != File(sourcePath).canonicalFile) { "Choose a different file for the exported replay" }
                val temporary = File.createTempFile("rwpp-replay-", ".tmp")
                try {
                    openSource().use { input -> temporary.outputStream().use { input.copyTo(it) } }
                    temporary.inputStream().use { input -> destination.outputStream().use { input.copyTo(it) } }
                    Unit
                } finally {
                    temporary.delete()
                }
            }
            onResult(result)
        }
    }

    override fun exit() {
        try {
            val engine = runCatching { GameEngine.getInstance() }.getOrNull()
            runCatching {
                val settings = engine?.settings
                if (Display.isCreated() && Display.isVisible() && !Display.isFullscreen() &&
                    !java.lang.Boolean.getBoolean("org.lwjgl.opengl.Window.undecorated") &&
                    settings?.slick2dFullScreen != true && settings?.slick2dBorderless != true
                ) {
                    val data = get<CoreData>()
                    val maximizedBounds = WindowsWindowPlacement.maximizedBounds()
                    data.windowsMaximizedWindowBounds = maximizedBounds
                    val width = Display.getWidth()
                    val height = Display.getHeight()
                    if (maximizedBounds == null && width > 0 && height > 0) {
                        data.desktopWindowBounds = DesktopWindowBounds(Display.getX(), Display.getY(), width, height)
                    }
                }
            }
            runCatching {
                val replay = engine?.replayEngine
                if (replay != null && replay.isRecordingReplay) replay.stop()
            }
            runCatching {
                engine?.settings?.apply {
                    numLoadsSinceRunningGameOrNormalExit = 0
                    numIncompleteLoadAttempts = 0
                }
            }
            runCatching { get<ConfigIO>().saveAllConfig() }
            exitActions.toList().forEach { action -> runCatching(action) }
            if (engine != null) runCatching { ScriptEngine.getInstance().root.exit() }
        } finally {
            // The host owns the process lifetime. Always terminate it even if a
            // partially initialized engine or an extension shutdown hook fails.
            exitProcess(0)
        }
    }
}
