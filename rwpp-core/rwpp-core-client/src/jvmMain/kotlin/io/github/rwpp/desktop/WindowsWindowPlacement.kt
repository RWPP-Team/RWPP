/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.desktop

import io.github.rwpp.config.DesktopWindowBounds
import org.lwjgl.opengl.Display
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT

internal object WindowsWindowPlacement {
    private val isWindows = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)

    fun maximizedBounds(): DesktopWindowBounds? =
        if (isWindows) runCatching { User32.maximizedBounds() }.getOrNull() else null

    fun restoreMaximized(bounds: DesktopWindowBounds): Boolean =
        isWindows && bounds.width > 0 && bounds.height > 0 &&
            runCatching { User32.restoreMaximized(bounds) }.getOrDefault(false)
}

private object User32 {
    private const val SHOW_MAXIMIZED = 3
    private const val FLAGS = 1L
    private const val SHOW_COMMAND = 2L
    private const val NORMAL_LEFT = 7L
    private const val NORMAL_TOP = 8L
    private const val NORMAL_RIGHT = 9L
    private const val NORMAL_BOTTOM = 10L

    // WINDOWPLACEMENT consists of three UINTs, two POINTs, and a RECT.
    private val layout = MemoryLayout.sequenceLayout(11, JAVA_INT)
    private val user32 by lazy {
        SymbolLookup.libraryLookup("user32.dll", Arena.global())
    }
    private val getWindowPlacement by lazy { bind("GetWindowPlacement") }
    private val setWindowPlacement by lazy { bind("SetWindowPlacement") }

    fun maximizedBounds(): DesktopWindowBounds? = withPlacement { _, placement ->
        if (placement.getAtIndex(JAVA_INT, SHOW_COMMAND) != SHOW_MAXIMIZED) return@withPlacement null
        val x = placement.getAtIndex(JAVA_INT, NORMAL_LEFT)
        val y = placement.getAtIndex(JAVA_INT, NORMAL_TOP)
        val width = placement.getAtIndex(JAVA_INT, NORMAL_RIGHT) - x
        val height = placement.getAtIndex(JAVA_INT, NORMAL_BOTTOM) - y
        DesktopWindowBounds(x, y, width, height).takeIf { width > 0 && height > 0 }
    }

    fun restoreMaximized(bounds: DesktopWindowBounds): Boolean =
        withPlacement { window, placement ->
            // Preserve the workspace coordinates used by GetWindowPlacement.
            placement.setAtIndex(JAVA_INT, FLAGS, 0)
            placement.setAtIndex(JAVA_INT, SHOW_COMMAND, SHOW_MAXIMIZED)
            placement.setAtIndex(JAVA_INT, NORMAL_LEFT, bounds.x)
            placement.setAtIndex(JAVA_INT, NORMAL_TOP, bounds.y)
            placement.setAtIndex(JAVA_INT, NORMAL_RIGHT, bounds.x + bounds.width)
            placement.setAtIndex(JAVA_INT, NORMAL_BOTTOM, bounds.y + bounds.height)
            setWindowPlacement.invokeWithArguments(window, placement) != 0
        } ?: false

    private fun bind(name: String) = Linker.nativeLinker().downcallHandle(
        user32.find(name).orElseThrow(),
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
    )

    private fun <T> withPlacement(action: (MemorySegment, MemorySegment) -> T?): T? {
        if (!Display.isCreated()) return null
        // LWJGL 2 stores the handle on its platform implementation. Read it each time
        // because changing fullscreen mode can recreate the native window.
        val display = Display::class.java.getDeclaredField("display_impl")
            .apply { isAccessible = true }.get(null)
        val handle = display.javaClass.getDeclaredField("hwnd")
            .apply { isAccessible = true }.getLong(display)
        if (handle == 0L) return null
        val window = MemorySegment.ofAddress(handle)
        return Arena.ofConfined().use { arena ->
            val placement = arena.allocate(layout)
            placement.setAtIndex(JAVA_INT, 0L, layout.byteSize().toInt())
            if (getWindowPlacement.invokeWithArguments(window, placement) == 0) return null
            action(window, placement)
        }
    }
}
