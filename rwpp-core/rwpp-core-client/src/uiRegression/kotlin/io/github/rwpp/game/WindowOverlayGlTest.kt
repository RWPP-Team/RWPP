package io.github.rwpp.game

import io.github.rwpp.api.ui.host.beginWindowOverlay
import io.github.rwpp.api.ui.host.endWindowOverlay
import org.junit.Assume
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowOverlayGlTest {
    @Test
    fun foreignTextureCannotEraseOrTintWindowOverlay() {
        val path = listOfNotNull(
            System.getProperty("rwpp.lwjgl.nativePath"), System.getenv("RWPP_LWJGL_NATIVE_PATH"),
            "D:/steam/steamapps/common/Rusted Warfare"
        ).map(Path::of).firstOrNull { Files.isRegularFile(it.resolve("lwjgl64.dll")) }
        Assume.assumeTrue("Steam LWJGL native unavailable", path != null)
        val old = System.setProperty("org.lwjgl.librarypath", path.toString())
        try {
            val context = Pbuffer(16, 16, PixelFormat().withAlphaBits(8), null, null, ContextAttribs(3, 0))
            try {
                context.makeCurrent()
                GL11.glViewport(0, 0, 16, 16)
                GL13.glActiveTexture(GL13.GL_TEXTURE1)
                GL11.glEnable(GL11.GL_TEXTURE_2D)
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, GL11.glGenTextures())
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST)
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, BufferUtils.createByteBuffer(4))
                GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB)
                assertTrue(GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB))
                val srgb = beginWindowOverlay()
                try {
                    GL11.glColor4ub(64, 96, 32, -1)
                    GL11.glRectf(-1f, -1f, 1f, 1f)
                    val pixel = BufferUtils.createByteBuffer(4)
                    GL11.glReadPixels(8, 8, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel)
                    assertEquals(listOf(64, 96, 32, 255), List(4) { pixel[it].toInt() and 255 })
                    assertEquals(false, GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB))
                } finally {
                    endWindowOverlay(srgb)
                }
                assertEquals(GL13.GL_TEXTURE1, GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE))
                assertTrue(GL11.glIsEnabled(GL11.GL_TEXTURE_2D))
                assertTrue(GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB))
                assertEquals(GL11.GL_NO_ERROR, GL11.glGetError())
            } finally {
                context.destroy()
            }
        } finally {
            if (old == null) System.clearProperty("org.lwjgl.librarypath")
            else System.setProperty("org.lwjgl.librarypath", old)
        }
    }
}
