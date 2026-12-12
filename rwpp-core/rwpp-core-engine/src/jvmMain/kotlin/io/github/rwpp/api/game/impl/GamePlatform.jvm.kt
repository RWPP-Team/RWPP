/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.librocket.scripts.ScriptEngine
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.logging.logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

internal actual object GamePlatformHost {
    private const val SCREEN_CLOSE_AWAIT_TIMEOUT_MS = 2_000L

    actual val generatedMapDirectory: String = File("maps").absolutePath
    actual val savedGameDirectory: String = File("saves").absolutePath

    actual fun listGameAssetDirectory(path: String): List<String> =
        File("assets/$path").list()?.toList().orEmpty()

    actual fun openGameAsset(path: String): InputStream = File("assets/$path").inputStream()

    actual fun openGameScreen() = openGameScreenIf { true }

    actual fun openGameScreenIf(shouldOpen: () -> Boolean) {
        val scriptEngine = ScriptEngine.getInstance() ?: return
        scriptEngine.addRunnableToQueue(Runnable {
            if (shouldOpen()) {
                scriptEngine.root?.resumeNonMenu()
            }
        })
    }

    actual fun closeGameScreen() = closeGameScreenIf { true }

    actual fun closeGameScreenIf(shouldClose: () -> Boolean) {
        val scriptEngine = ScriptEngine.getInstance() ?: return
        // showMainMenu() triggers RWGameEngine.cleanUp() (Slick FBOGraphics/GL) and libRocket
        // document updates, so it must always run on the Slick render/script thread.
        scriptEngine.addRunnableToQueue(Runnable {
            if (shouldClose()) {
                scriptEngine.root?.showMainMenu()
            }
        })
    }

    actual suspend fun closeGameScreenAndAwait(shouldClose: () -> Boolean): Boolean {
        val scriptEngine = ScriptEngine.getInstance()
        if (scriptEngine == null) {
            return GameEngine.getInstance()?.gameLoopActive != true
        }
        val armed = AtomicBoolean(true)
        val completed = CompletableDeferred<Boolean>()
        scriptEngine.addRunnableToQueue(Runnable {
            if (!armed.compareAndSet(true, false)) {
                completed.complete(false)
                return@Runnable
            }
            var closed = false
            try {
                if (shouldClose()) {
                    val root = scriptEngine.root
                    if (root != null) {
                        root.showMainMenu()
                        closed = true
                    } else {
                        closed = GameEngine.getInstance()?.gameLoopActive != true
                    }
                } else {
                    closed = true
                }
            } catch (failure: Throwable) {
                logger().warn("Slick showMainMenu() failed during game screen teardown", failure)
            } finally {
                completed.complete(closed)
            }
        })
        val result = withTimeoutOrNull(SCREEN_CLOSE_AWAIT_TIMEOUT_MS) { completed.await() }
        if (result == null) {
            if (armed.compareAndSet(true, false)) {
                // Disarmed before the runnable started; it can never execute over a newer session.
                logger().warn("Timed out waiting for Slick render thread to close game screen")
                return false
            }
            // The runnable already claimed execution; wait for it to finish before releasing teardown ownership.
            return completed.await()
        }
        return result
    }

    actual fun continueGame() = openGameScreenIf { true }
}
