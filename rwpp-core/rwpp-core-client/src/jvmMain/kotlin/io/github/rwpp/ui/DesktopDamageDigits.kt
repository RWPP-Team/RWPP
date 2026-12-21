/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.unit.Density
import io.github.rwpp.game.hud.aeroDamageLabel
import io.github.rwpp.graphics.WorldVisuals
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.*
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage

/** Damage uses a fixed alphabet. Rasterize once on the EDT and project the quads with the native camera. */
internal object DesktopDamageDigits : AutoCloseable {
    private const val alphabet = "0123456789−."
    private const val cell = 48
    private const val width = 1024
    private const val height = 64
    private const val fontSize = 36
    private val advance = IntArray(alphabet.length)
    private val pixels by lazy {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            graphics.font = Font(Font.SANS_SERIF, Font.BOLD, fontSize)
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            for ((i, digit) in alphabet.withIndex()) {
                advance[i] = graphics.fontMetrics.charWidth(digit)
                val x = i * cell + (cell - advance[i]) / 2
                graphics.color = Color(0, 0, 0, 204)
                graphics.drawString(digit.toString(), x, 46)
                graphics.color = Color(255, 193, 139)
                graphics.drawString(digit.toString(), x, 43)
            }
        } finally {
            graphics.dispose()
        }
        val bytes = BufferUtils.createByteBuffer(width * height * 4)
        for (y in 0 until height) for (x in 0 until width) {
            val argb = image.getRGB(x, y)
            bytes.put((argb ushr 16).toByte()).put((argb ushr 8).toByte())
                .put(argb.toByte()).put((argb ushr 24).toByte())
        }
        bytes.flip()
        bytes
    }
    private var texture = 0
    private val labels = HashMap<Float, String>()

    fun prepare() { pixels }

    private fun bindTexture() {
        if (texture != 0) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
            return
        }
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT)
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0)
            texture = GL11.glGenTextures()
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels)
        } finally {
            GL11.glPopClientAttrib()
        }
    }

    fun draw(frame: WorldVisuals, scale: Density, sx: Float, sy: Float, clip: Int, screenHeight: Int) {
        val density = scale.density
        val ratio = 13f * density * scale.fontScale / fontSize
        GL11.glPushAttrib(GL11.GL_TEXTURE_BIT or GL11.GL_ENABLE_BIT)
        GL11.glMatrixMode(GL11.GL_TEXTURE)
        GL11.glPushMatrix()
        GL11.glLoadIdentity()
        try {
            GL11.glEnable(GL11.GL_TEXTURE_2D)
            GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE)
            bindTexture()
            GL11.glBegin(GL11.GL_QUADS)
            try {
                for (hit in frame.damageNumbers) {
                    val x = (hit.center.x - frame.camera.x) * frame.zoom * sx + hit.lane * 9f * density
                    val y = (hit.center.y - frame.camera.y) * frame.zoom * sy - hit.age * 32f * density
                    if (x !in -32f..(clip + 32f) || y !in -32f..(screenHeight + 32f) || !hit.amount.isFinite()) continue
                    if (labels.size >= 256) labels.clear()
                    val label = labels.getOrPut(hit.amount) { aeroDamageLabel(hit.amount) }
                    val fade = 1f - ((hit.age - 0.55f) / 0.45f).coerceIn(0f, 1f)
                    GL11.glColor4f(1f, 1f, 1f, fade)
                    var left = x - label.sumOf { advance[alphabet.indexOf(it)] } * ratio / 2f
                    val top = y - 52f * ratio
                    val bottom = top + height * ratio
                    for (digit in label) {
                        val index = alphabet.indexOf(digit)
                        val x0 = left - (cell - advance[index]) * ratio / 2f
                        val x1 = x0 + cell * ratio
                        val u0 = index * cell.toFloat() / width
                        val u1 = (index + 1) * cell.toFloat() / width
                        GL11.glTexCoord2f(u0, 0f)
                        GL11.glVertex2f(x0, top)
                        GL11.glTexCoord2f(u1, 0f)
                        GL11.glVertex2f(x1, top)
                        GL11.glTexCoord2f(u1, 1f)
                        GL11.glVertex2f(x1, bottom)
                        GL11.glTexCoord2f(u0, 1f)
                        GL11.glVertex2f(x0, bottom)
                        left += advance[index] * ratio
                    }
                }
            } finally {
                GL11.glEnd()
            }
        } finally {
            GL11.glPopMatrix()
            GL11.glMatrixMode(GL11.GL_MODELVIEW)
            GL11.glPopAttrib()
        }
    }

    override fun close() {
        if (texture != 0) GL11.glDeleteTextures(texture)
        texture = 0
        labels.clear()
    }
}
