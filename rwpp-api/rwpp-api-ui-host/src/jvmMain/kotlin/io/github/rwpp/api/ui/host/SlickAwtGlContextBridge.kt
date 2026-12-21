/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.host

import io.github.rwpp.api.ui.host.OffscreenComposeRenderer
import org.lwjgl.opengl.Display
import org.newdawn.slick.Input
import org.newdawn.slick.InputListener
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import javax.swing.SwingUtilities

/**
 * Runs Compose scene work on AWT's UI thread while borrowing Slick's existing GL context.
 * The bridge is created by Slick's render thread and never creates or reflects into a GL context.
 */
class SlickAwtGlContextBridge {
    private val ownerThread = Thread.currentThread()
    private val borrowedContext = ThreadLocal<Boolean>()

    /**
     * Runs non-GL Compose work (e.g. input hit-testing, frame preparation) on AWT's EDT without
     * releasing or re-binding Slick's OpenGL context, avoiding expensive `wglMakeCurrent` stalls.
     */
    fun <T> callOnAwt(action: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return action()
        check(Thread.currentThread() === ownerThread) {
            "Slick AWT dispatch must be initiated by its owner thread"
        }
        var result: Any? = null
        var failure: Throwable? = null
        try {
            SwingUtilities.invokeAndWait {
                try {
                    result = action()
                } catch (error: Throwable) {
                    failure = error
                }
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            failure = error
        } catch (error: InvocationTargetException) {
            failure = error.targetException ?: error
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    fun <T> call(action: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) {
            check(borrowedContext.get() == true) {
                "The AWT thread may access the Compose scene only while Slick's GL context is borrowed"
            }
            return action()
        }

        check(Thread.currentThread() === ownerThread) {
            "Slick GL context borrowing must be initiated by its owner thread"
        }

        var result: Any? = null
        var failure: Throwable? = null
        var interrupted = false
        var contextReleased = false
        val awtCallbackFinished = CountDownLatch(1)

        try {
            check(Display.isCurrent()) { "Slick's Display context is not current on its owner thread" }
            Display.releaseContext()
            contextReleased = true

            try {
                SwingUtilities.invokeAndWait {
                    var contextCurrent = false
                    try {
                        Display.makeCurrent()
                        contextCurrent = true
                        check(Display.isCurrent()) { "Slick's GL context was not current on AWT" }
                        borrowedContext.set(true)
                        result = action()
                    } catch (error: Throwable) {
                        failure = error
                    } finally {
                        borrowedContext.remove()
                        if (contextCurrent) {
                            try {
                                Display.releaseContext()
                            } catch (error: Throwable) {
                                failure = combineFailures(failure, error)
                            }
                        }
                        awtCallbackFinished.countDown()
                    }
                }
            } catch (error: InterruptedException) {
                interrupted = true
                // invokeAndWait may already have queued its callback. Do not restore the GL
                // context to Slick until that callback has released it on the AWT thread.
                while (true) {
                    try {
                        awtCallbackFinished.await()
                        break
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
                failure = combineFailures(failure, error)
            } catch (error: InvocationTargetException) {
                failure = combineFailures(failure, error.targetException ?: error)
            }
        } catch (error: Throwable) {
            failure = combineFailures(failure, error)
        } finally {
            if (contextReleased) {
                try {
                    Display.makeCurrent()
                    check(Display.isCurrent()) { "Slick's Display context was not restored to its owner thread" }
                } catch (error: Throwable) {
                    failure = combineFailures(failure, error)
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }

        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun combineFailures(current: Throwable?, next: Throwable): Throwable {
        if (current == null) return next
        current.addSuppressed(next)
        return current
    }
}

/** Slick dispatch is synchronous; consuming the native event on AWT preserves hit testing. */
class SlickAwtComposeInputListener(
    private val renderer: OffscreenComposeRenderer,
    private val bridge: SlickAwtGlContextBridge,
    private val onRequestFrame: () -> Unit = {},
) : InputListener by renderer {
    private var buttonsDown = 0
    private var nativeWorldDrag = false

    override fun mouseMoved(oldx: Int, oldy: Int, newx: Int, newy: Int) = bridge.callOnAwt {
        renderer.mouseMoved(oldx, oldy, newx, newy)
    }

    override fun mouseDragged(oldx: Int, oldy: Int, newx: Int, newy: Int) {
        // The press was hit-tested on the EDT. Slick delivers world movement directly to the
        // native listener, including when the selection reveals new HUD controls mid-gesture.
        if (nativeWorldDrag && renderer.canContinueWorldDrag()) return
        nativeWorldDrag = false
        bridge.callOnAwt {
            if (renderer.mouseDraggedConsumed(oldx, oldy, newx, newy)) onRequestFrame()
        }
    }

    override fun mousePressed(button: Int, x: Int, y: Int) {
        val world = renderer.inGameWorld()
        buttonsDown = buttonsDown or (1 shl button)
        val consumed = if (world) bridge.callOnAwt { renderer.mousePressedConsumed(button, x, y) }
            else bridge.call { renderer.mousePressedConsumed(button, x, y) }
        nativeWorldDrag = world && !consumed && buttonsDown == (1 shl button) &&
                (button == Input.MOUSE_LEFT_BUTTON || button == Input.MOUSE_RIGHT_BUTTON)
        if (!world || consumed) onRequestFrame()
    }

    override fun mouseReleased(button: Int, x: Int, y: Int) {
        buttonsDown = buttonsDown and (1 shl button).inv()
        nativeWorldDrag = false
        val world = renderer.inGameWorld()
        val consumed = if (world) bridge.callOnAwt { renderer.mouseReleasedConsumed(button, x, y) }
            else bridge.call { renderer.mouseReleasedConsumed(button, x, y) }
        if (!world || consumed) onRequestFrame()
    }

    override fun mouseWheelMoved(change: Int) = bridge.callOnAwt {
        if (renderer.mouseWheelMovedConsumed(change)) onRequestFrame()
    }

    override fun keyPressed(key: Int, c: Char) = bridge.call {
        renderer.keyPressed(key, c)
        onRequestFrame()
    }

    override fun keyReleased(key: Int, c: Char) = bridge.call {
        renderer.keyReleased(key, c)
        onRequestFrame()
    }
}
