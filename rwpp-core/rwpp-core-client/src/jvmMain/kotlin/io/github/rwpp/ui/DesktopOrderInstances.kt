/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
package io.github.rwpp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.rwpp.graphics.AeroOrderKind
import io.github.rwpp.graphics.UnitSpriteBatch
import io.github.rwpp.graphics.WorldVisuals
import io.github.rwpp.graphics.clipAeroSegment
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.*
import kotlin.math.max

/** One instance per clipped order, using the exact same atlas as the Skia batch.
 * The primitive order within each instance matches AeroOrderBatch.add. */
internal object DesktopOrderInstances {
    private const val LIMIT = 32768
    private val enabled = !java.lang.Boolean.getBoolean("rwpp.orders.stock")
    private val data = BufferUtils.createFloatBuffer(LIMIT * 12)
    private var context: ContextCapabilities? = null
    private var program = 0
    private var vao = 0
    private var buffer = 0
    private var texture = 0
    private var phaseLocation = -1
    private var uploaded: AeroOrderBatch.Sheet? = null
    private lateinit var sheet: AeroOrderBatch.Sheet
    private var tint = 0
    private var density = 1f
    private var maxSteps = 0
    private var failed = false
    private var logged = false

    fun prepare(frame: WorldVisuals, atlas: AeroOrderBatch.Sheet, accent: Color,
                scale: Float, width: Int, height: Int): Boolean {
        if (!enabled || frame.orders.size !in 128..LIMIT || accent.alpha != 1f ||
            !frame.phase.isFinite() || !frame.camera.x.isFinite() || !frame.camera.y.isFinite()) return false
        val caps = GLContext.getCapabilities()
        if (!caps.OpenGL33) return false
        if (context !== caps) {
            context = caps
            program = 0
            uploaded = null
            failed = false
        }
        if (failed) return false
        data.clear()
        sheet = atlas
        tint = accent.toArgb()
        density = scale
        maxSteps = 0
        val sx = width / frame.width
        val sy = height / frame.height
        val zoom = frame.zoom
        if (sx <= 0f || sy <= 0f || zoom <= 0f || !sx.isFinite() || !sy.isFinite() || !zoom.isFinite()) return false
        val spacing = 32f * scale
        val extent = max(width, height) * 4f
        val camera = frame.camera
        for (order in frame.orders) {
            if (order.kind != AeroOrderKind.MOVE && order.kind != AeroOrderKind.ATTACK ||
                order.preview || order.step != 0 || order.count !in 1..16) return false
            val a = Offset((order.from.x - camera.x) * zoom * sx, (order.from.y - camera.y) * zoom * sy)
            val b = Offset((order.to.x - camera.x) * zoom * sx, (order.to.y - camera.y) * zoom * sy)
            val margin = max(spacing, order.radius * zoom * max(sx, sy))
            if (!margin.isFinite() || margin > extent) return false
            val bounds = Rect(-margin, -margin, width + margin, height + margin)
            val marker = bounds.contains(b)
            val start: Offset
            val delta: Offset
            if (marker && bounds.contains(a)) {
                start = a
                delta = b - a
            } else {
                val clipped = clipAeroSegment(a, b, bounds) ?: continue
                start = clipped.first
                delta = clipped.second - start
            }
            val length = delta.getDistance()
            val steps = if (length < 12f) 0 else (length / spacing).toInt().coerceIn(1, 100)
            // A single very long order should not multiply the vertex count for the entire batch.
            if (steps > 24 || !length.isFinite()) return false
            maxSteps = max(maxSteps, steps)
            val axis = if (length > .1f) delta / length else Offset(1f, 0f)
            data.put(start.x).put(start.y).put(delta.x).put(delta.y)
            data.put(axis.x).put(axis.y).put(steps.toFloat()).put(order.count.toFloat())
            data.put(b.x).put(b.y).put(if (marker) 1f else 0f).put(if (order.kind == AeroOrderKind.ATTACK) 1f else 0f)
        }
        data.flip()
        return true
    }

    private fun init() {
        program = UnitSpriteBatch.link(GL20.GL_VERTEX_SHADER to VERTEX, GL20.GL_FRAGMENT_SHADER to FRAGMENT)
        phaseLocation = GL20.glGetUniformLocation(program, "phase")
        vao = GL30.glGenVertexArrays()
        buffer = GL15.glGenBuffers()
        texture = GL11.glGenTextures()
        check(vao != 0 && buffer != 0 && texture != 0)
        GL30.glBindVertexArray(vao)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer)
        for (i in 0..2) {
            GL20.glVertexAttribPointer(i, 4, GL11.GL_FLOAT, false, 48, i * 16L)
            GL20.glEnableVertexAttribArray(i)
            GL33.glVertexAttribDivisor(i, 1)
        }
    }

    private fun upload() {
        val image = sheet.image
        val argb = IntArray(image.width * image.height)
        image.readPixels(argb)
        val pixels = BufferUtils.createByteBuffer(argb.size * 4)
        for (c in argb) {
            val alpha = c ushr 24
            for (shift in 16 downTo 0 step 8) pixels.put((((c ushr shift and 255) * alpha + 127) / 255).toByte())
            pixels.put(alpha.toByte())
        }
        pixels.flip()
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT)
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, image.width, image.height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels)
            check(GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH) == image.width)
        } finally {
            GL11.glPopClientAttrib()
        }
        val row = sheet.lines.first().height.toFloat()
        GL20.glUniform4f(GL20.glGetUniformLocation(program, "layoutPx"), row,
            sheet.diamond.width.toFloat(), sheet.labels.first().left.toFloat(), density)
        for (i in sheet.labels.indices) {
            GL20.glUniform2f(GL20.glGetUniformLocation(program, "labels[$i]"),
                sheet.labels[i].width.toFloat(), sheet.labelOffsets[i])
        }
        uploaded = sheet
    }

    /** Called inside beginWindowQuads, with the game viewport and clip installed. */
    fun draw(phase: Float): Boolean {
        if (!data.hasRemaining()) return true
        val oldVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)
        val oldBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING)
        val oldTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
        try {
            if (program == 0) init()
            GL20.glUseProgram(program)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
            if (uploaded !== sheet) upload()
            GL20.glUniform1f(phaseLocation, phase)
            GL20.glUniform3f(GL20.glGetUniformLocation(program, "accent"),
                (tint ushr 16 and 255) / 255f, (tint ushr 8 and 255) / 255f, (tint and 255) / 255f)
            GL30.glBindVertexArray(vao)
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer)
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, GL15.GL_STREAM_DRAW)
            GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA)
            val count = data.remaining() / 12
            GL31.glDrawArraysInstanced(GL11.GL_QUADS, 0, (3 + maxSteps) * 4, count)
            if (!logged) {
                logged = true
                println("RWPP order instances=$count maxSteps=$maxSteps")
            }
            return true
        } catch (failure: Exception) {
            failed = true
            System.err.println("RWPP order Skia fallback: ${failure.message}")
            return false
        } finally {
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTexture)
            GL30.glBindVertexArray(oldVao)
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, oldBuffer)
            GL20.glUseProgram(0)
        }
    }

    private const val VERTEX = """
        #version 330 compatibility
        layout(location=0) in vec4 segment;
        layout(location=1) in vec4 info;
        layout(location=2) in vec4 destination;
        uniform vec4 layoutPx;
        uniform vec2 labels[16];
        uniform float phase;
        uniform vec3 accent;
        uniform sampler2D atlas;
        out vec2 uv;
        flat out vec3 tint;
        void main() {
            int q = gl_VertexID / 4, v = gl_VertexID % 4;
            vec2 corner = vec2(v == 1 || v == 2 ? 1 : 0, v >= 2 ? 1 : 0);
            vec2 dir = info.xy, normal = vec2(-dir.y, dir.x);
            int steps = int(info.z), group = int(info.w) - 1;
            float row = layoutPx.x, side = layoutPx.y, d = layoutPx.w;
            float top = row * float(group);
            vec2 pos, tex;
            if (q == 0) {
                pos = segment.xy + segment.zw * corner.x + normal * ((corner.y - .5) * row);
                tex = vec2(2, top) + corner * vec2(4, row);
            } else if (q <= steps) {
                vec2 center = segment.xy + segment.zw * ((float(q-1) + phase) / info.z);
                pos = center + mat2(dir, normal) * ((corner - .5) * side);
                tex = vec2(8, top) + corner * side;
            } else if (q == steps + 1 && destination.z > 0.) {
                pos = destination.xy + (corner - .5) * side;
                tex = vec2(8 + side, 0) + corner * side;
            } else if (q == steps + 2 && group > 0) {
                vec2 size = vec2(labels[group].x, row);
                vec2 mid = segment.xy + .5 * segment.zw + normal * ((3. + 2. * sqrt(info.w)) * d);
                pos = mid - vec2(3. * d + 2., labels[group].y) + corner * size;
                tex = vec2(layoutPx.z, top) + corner * size;
            } else {
                gl_Position = vec4(-2.,-2.,0.,1.);
                return;
            }
            tint = destination.w > 0. ? vec3(255.,119.,92.) / 255. : accent;
            uv = tex / vec2(textureSize(atlas, 0));
            gl_Position = gl_ModelViewProjectionMatrix * vec4(pos,0.,1.);
        }
    """
    private const val FRAGMENT = """
        #version 330 compatibility
        uniform sampler2D atlas;
        in vec2 uv;
        flat in vec3 tint;
        out vec4 color;
        void main() { color = texture(atlas, uv) * vec4(tint, 1.); }
    """
}
