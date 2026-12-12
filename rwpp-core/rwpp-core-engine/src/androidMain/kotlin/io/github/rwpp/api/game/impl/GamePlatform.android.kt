/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.logging.logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

internal actual object GamePlatformHost {
    private const val GAME_ACTIVITY = "io.github.rwml.android.builtin.InGameActivity"
    private const val SCREEN_CLOSE_AWAIT_TIMEOUT_MS = 2_000L

    @Volatile
    private var retainedClosingActivity: WeakReference<Activity>? = null

    @Volatile
    private var retainedCustomCloseAck: CompletableDeferred<Boolean>? = null

    actual val generatedMapDirectory: String
        get() = File(requireNotNull(GameEngine.getInstance().context).filesDir, "rwml/maps").absolutePath
    actual val savedGameDirectory: String = "/SD/rustedWarfare/saves"

    actual fun listGameAssetDirectory(path: String): List<String> =
        GameEngine.getInstance().context.assets.list(path).orEmpty().toList()

    actual fun openGameAsset(path: String): InputStream = GameEngine.getInstance().context.assets.open(path)

    actual fun openGameScreen() = openGameScreenIf { true }

    actual fun openGameScreenIf(shouldOpen: () -> Boolean) {
        postToAndroidMain {
            if (!shouldOpen()) return@postToAndroidMain
            io.github.rwpp.api.game.AndroidGameScreens.open?.let { it(); return@postToAndroidMain }
            val engine = GameEngine.getInstance()
            val context = engine.currentActivity ?: engine.context ?: return@postToAndroidMain
            if (context.javaClass.name == GAME_ACTIVITY) return@postToAndroidMain
            val flags = if (context is Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
            context.startActivity(Intent().setClassName(context, GAME_ACTIVITY).addFlags(flags))
        }
    }

    actual fun closeGameScreen() = closeGameScreenIf { true }

    actual fun closeGameScreenIf(shouldClose: () -> Boolean) {
        postToAndroidMain {
            if (!shouldClose()) return@postToAndroidMain
            io.github.rwpp.api.game.AndroidGameScreens.close?.let { it(); return@postToAndroidMain }
            val activity = GameEngine.getInstance().currentActivity as? Activity ?: return@postToAndroidMain
            if (activity.javaClass.name == GAME_ACTIVITY) {
                activity.finish()
            }
        }
    }

    actual suspend fun closeGameScreenAndAwait(shouldClose: () -> Boolean): Boolean {
        val armed = AtomicBoolean(true)
        val completed = CompletableDeferred<Boolean>()
        var unregisterCallback: (() -> Unit)? = null
        postToAndroidMain {
            if (!armed.compareAndSet(true, false)) {
                completed.complete(false)
                return@postToAndroidMain
            }
            try {
                if (!shouldClose()) {
                    completed.complete(true)
                    return@postToAndroidMain
                }
                val retained = retainedClosingActivity?.get()?.takeIf { !it.isDestroyed }
                val current = (GameEngine.getInstance().currentActivity as? Activity)
                    ?.takeIf { it.javaClass.name == GAME_ACTIVITY && !it.isDestroyed }
                val targetActivity = retained ?: current
                val application = targetActivity?.application
                val customCloseAndAwait = io.github.rwpp.api.game.AndroidGameScreens.closeAndAwait
                val customClose = io.github.rwpp.api.game.AndroidGameScreens.close

                if (customCloseAndAwait != null) {
                    val existingAck = retainedCustomCloseAck
                    if (existingAck != null) {
                        existingAck.invokeOnCompletion { completed.complete(existingAck.getCompleted()) }
                    } else {
                        val ack = CompletableDeferred<Boolean>()
                        retainedCustomCloseAck = ack
                        val awaiting = customCloseAndAwait {
                            if (retainedCustomCloseAck === ack) retainedCustomCloseAck = null
                            ack.complete(true)
                            completed.complete(true)
                        }
                        if (!awaiting) {
                            if (retainedCustomCloseAck === ack) retainedCustomCloseAck = null
                            ack.complete(true)
                            completed.complete(true)
                        }
                    }
                } else if (targetActivity != null && application != null) {
                    retainedClosingActivity = WeakReference(targetActivity)
                    val callback = object : Application.ActivityLifecycleCallbacks {
                        private fun finishAck() {
                            application.unregisterActivityLifecycleCallbacks(this)
                            if (retainedClosingActivity?.get() === targetActivity) {
                                retainedClosingActivity = null
                            }
                            completed.complete(true)
                        }

                        override fun onActivityPostDestroyed(destroyed: Activity) {
                            if (destroyed === targetActivity) {
                                finishAck()
                            }
                        }

                        override fun onActivityDestroyed(destroyed: Activity) {
                            if (destroyed === targetActivity && Build.VERSION.SDK_INT < 29) {
                                // Post on main looper so onDestroy() finishes returning before acknowledgment.
                                Handler(Looper.getMainLooper()).post { finishAck() }
                            }
                        }

                        override fun onActivityCreated(a: Activity, s: Bundle?) = Unit
                        override fun onActivityStarted(a: Activity) = Unit
                        override fun onActivityResumed(a: Activity) = Unit
                        override fun onActivityPaused(a: Activity) = Unit
                        override fun onActivityStopped(a: Activity) = Unit
                        override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) = Unit
                    }
                    application.registerActivityLifecycleCallbacks(callback)
                    unregisterCallback = { application.unregisterActivityLifecycleCallbacks(callback) }
                    if (customClose != null) {
                        customClose()
                    } else if (!targetActivity.isFinishing) {
                        targetActivity.finish()
                    }
                    if (targetActivity.isDestroyed) {
                        application.unregisterActivityLifecycleCallbacks(callback)
                        if (retainedClosingActivity?.get() === targetActivity) {
                            retainedClosingActivity = null
                        }
                        completed.complete(true)
                    }
                } else if (customClose != null) {
                    // Legacy custom close without an explicit completion callback cannot verify async teardown.
                    customClose()
                    completed.complete(false)
                } else {
                    retainedClosingActivity = null
                    val stillActive = GameEngine.getInstance()?.gameLoopActive == true
                    completed.complete(!stillActive)
                }
            } catch (failure: Throwable) {
                logger().warn("Android game screen teardown failed", failure)
                completed.complete(false)
            }
        }
        val result = withTimeoutOrNull(SCREEN_CLOSE_AWAIT_TIMEOUT_MS) { completed.await() }
        if (result == null) {
            if (armed.compareAndSet(true, false)) {
                logger().warn("Timed out waiting for Android main looper to begin closing game screen")
                return false
            }
            val finalResult = withTimeoutOrNull(SCREEN_CLOSE_AWAIT_TIMEOUT_MS) { completed.await() }
            if (finalResult == null) {
                postToAndroidMain { unregisterCallback?.invoke() }
                logger().warn("Timed out waiting for Android InGameActivity teardown completion")
                return false
            }
            return finalResult
        }
        return result
    }

    private fun postToAndroidMain(action: () -> Unit) {
        val mainLooper = Looper.getMainLooper()
        if (Looper.myLooper() === mainLooper) {
            action()
        } else {
            Handler(mainLooper).post(action)
        }
    }

    actual fun continueGame() = openGameScreenIf { true }
}
