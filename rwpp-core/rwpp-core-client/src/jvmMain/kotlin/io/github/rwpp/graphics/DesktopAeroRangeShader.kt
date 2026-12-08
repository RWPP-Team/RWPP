/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.*
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor

/** Rasterize a union into a single-channel GPU mask, then shade its boundary in the window. */
internal class DesktopAeroRangeShader : AutoCloseable {
    private data class Crop(val x: Int, val y: Int, val width: Int, val height: Int)
    private data class MaskKey(
        val group: AeroRangeGroup, val camera: Offset, val scale: Offset,
        val width: Int, val height: Int, val clipWidth: Int, val band: Float,
    )

    private var circles = BufferUtils.createFloatBuffer(256)
    private var supported: Boolean? = null
    private var maskProgram: Program? = null
    private var edgeProgram: Program? = null
    private var vao = 0
    private var instances = 0
    private var texture = 0
    private var depth = 0
    private var framebuffer = 0
    private var textureWidth = 0
    private var textureHeight = 0
    private var maskKey: MaskKey? = null
    private var maskCrop: Crop? = null

    fun draw(frame: WorldVisuals, density: Float, width: Int, height: Int, gameWidth: Float): Boolean {
        val available = supported ?: GLContext.getCapabilities().OpenGL33.also { supported = it }
        if (!available) return false
        if (frame.width <= 0f || frame.height <= 0f || frame.zoom <= 0f || !frame.zoom.isFinite()) return true
        val scale = Offset(frame.zoom * width / frame.width, frame.zoom * height / frame.height)
        if (!scale.x.isFinite() || !scale.y.isFinite() || scale.x <= 0f || scale.y <= 0f ||
            !frame.camera.x.isFinite() || !frame.camera.y.isFinite()
        ) return true
        val clipWidth = ceil(gameWidth).toInt().coerceIn(0, width)
        if (clipWidth == 0) return true
        val halfStroke = density * if (frame.detailedRangeStyle) 0.7f else 0.5f
        val strokeAlpha = if (frame.detailedRangeStyle) 0.8f else 0.76f
        val band = maxOf(3f, halfStroke + 2f)
        val maxRadius = maxOf(width, height) * AERO_RANGE_MAX_PROJECTED_RADIUS_FACTOR
        initialize()
        setGlState()
        for (group in frame.ranges) {
            val cached = maskKey
            val canReuse = cached != null && cached.group === group && cached.camera == frame.camera &&
                cached.scale == scale && cached.width == width && cached.height == height &&
                cached.clipWidth == clipWidth && cached.band == band
            val crop = if (canReuse) maskCrop else {
                val visible = collect(group.circles, frame.camera, scale, maxRadius, clipWidth, height, band)
                if (visible != null) renderMask(visible, band)
                maskKey = MaskKey(group, frame.camera, scale, width, height, clipWidth, band)
                maskCrop = visible
                visible
            } ?: continue
            composite(crop, clipWidth, height, band, halfStroke, group.color.toArgb(), strokeAlpha)
        }
        return true
    }

    private fun collect(
        source: List<AeroRangeCircle>, camera: Offset, scale: Offset, maxRadius: Float,
        width: Int, height: Int, band: Float,
    ): Crop? {
        val required = source.size * 4
        if (circles.capacity() < required) circles = BufferUtils.createFloatBuffer(maxOf(required, circles.capacity() * 2))
        circles.clear()
        val pad = ceil(band + 1f).toInt()
        var left = width.toFloat()
        var bottom = height.toFloat()
        var right = 0f
        var top = 0f
        for (circle in source) {
            if (!circle.hasUsableBounds()) continue
            val rx = circle.radius * scale.x
            val ry = circle.radius * scale.y
            if (rx > maxRadius || ry > maxRadius || rx <= 0f || ry <= 0f) continue
            val x = (circle.center.x - camera.x) * scale.x
            val y = height - (circle.center.y - camera.y) * scale.y
            if (!x.isFinite() || !y.isFinite() || x + rx + pad <= 0f || x - rx - pad >= width ||
                y + ry + pad <= 0f || y - ry - pad >= height
            ) continue
            circles.put(x).put(y).put(rx).put(ry)
            left = minOf(left, x - rx - pad)
            bottom = minOf(bottom, y - ry - pad)
            right = maxOf(right, x + rx + pad)
            top = maxOf(top, y + ry + pad)
        }
        circles.flip()
        if (!circles.hasRemaining()) return null
        // Keep a halo outside the window so clipping a filled area cannot create a false outline.
        val x = floor(left).toInt().coerceAtLeast(-pad)
        val y = floor(bottom).toInt().coerceAtLeast(-pad)
        return Crop(x, y, ceil(right).toInt().coerceAtMost(width + pad) - x,
            ceil(top).toInt().coerceAtMost(height + pad) - y)
    }

    private fun initialize() {
        if (maskProgram != null) return
        maskProgram = Program(MASK_VERTEX, MASK_FRAGMENT, listOf("origin", "extent", "band", "interior"))
        edgeProgram = Program(EDGE_VERTEX, EDGE_FRAGMENT, listOf("mask", "origin", "texel", "limit", "band", "halfStroke", "ink"))
        vao = GL30.glGenVertexArrays()
        instances = GL15.glGenBuffers()
        texture = GL11.glGenTextures()
        depth = GL30.glGenRenderbuffers()
        framebuffer = GL30.glGenFramebuffers()
        GL30.glBindVertexArray(vao)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instances)
        GL20.glVertexAttribPointer(0, 4, GL11.GL_FLOAT, false, 0, 0L)
        GL20.glEnableVertexAttribArray(0)
        GL33.glVertexAttribDivisor(0, 1)
    }

    private fun setGlState() {
        GL30.glBindVertexArray(vao)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL33.glBindSampler(0, 0)
        GL11.glDisable(GL11.GL_STENCIL_TEST)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GL11.glDisable(GL11.GL_ALPHA_TEST)
        GL11.glDisable(GL11.GL_COLOR_LOGIC_OP)
        GL11.glDisable(GL11.GL_DITHER)
        GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB)
        GL11.glColorMask(true, true, true, true)
        GL11.glEnable(GL11.GL_SCISSOR_TEST)
    }

    private fun prepareTexture(width: Int, height: Int) {
        if (textureWidth >= width && textureHeight >= height) return
        textureWidth = maxOf(textureWidth, (width + 63) / 64 * 64)
        textureHeight = maxOf(textureHeight, (height + 63) / 64 * 64)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8, textureWidth, textureHeight, 0,
            GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, null as ByteBuffer?)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0)
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depth)
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24, textureWidth, textureHeight)
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL30.GL_RENDERBUFFER, depth)
        check(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE) {
            "Cannot allocate the attack range mask"
        }
    }

    private fun renderMask(crop: Crop, band: Float) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer)
        prepareTexture(crop.width, crop.height)
        GL11.glViewport(0, 0, crop.width, crop.height)
        GL11.glScissor(0, 0, crop.width, crop.height)
        GL11.glEnable(GL11.GL_DEPTH_TEST)
        GL11.glDepthFunc(GL11.GL_LESS)
        GL11.glDepthRange(0.0, 1.0)
        GL11.glDepthMask(true)
        GL11.glClearDepth(1.0)
        GL11.glClearColor(0f, 0f, 0f, 0f)
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT)

        val program = checkNotNull(maskProgram)
        GL20.glUseProgram(program.id)
        GL20.glUniform2f(program["origin"], crop.x.toFloat(), crop.y.toFloat())
        GL20.glUniform2f(program["extent"], crop.width.toFloat(), crop.height.toFloat())
        GL20.glUniform1f(program["band"], band)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instances)
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, circles, GL15.GL_STREAM_DRAW)
        val count = circles.remaining() / 4

        // Conservative interior octagons are already saturated in the distance mask. The depth
        // test skips them in the expensive pass and amortizes heavily overlapping unit blobs.
        GL11.glDisable(GL11.GL_BLEND)
        GL20.glUniform1i(program["interior"], 1)
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_FAN, 0, 10, count)
        GL11.glDepthMask(false)
        GL11.glEnable(GL11.GL_BLEND)
        GL14.glBlendEquation(GL14.GL_MAX)
        GL20.glUniform1i(program["interior"], 0)
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, count)
    }

    private fun composite(crop: Crop, clipWidth: Int, height: Int, band: Float, halfStroke: Float, color: Int, alpha: Float) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
        GL11.glViewport(crop.x, crop.y, crop.width, crop.height)
        GL11.glScissor(0, 0, clipWidth, height)
        GL11.glDisable(GL11.GL_DEPTH_TEST)
        GL11.glEnable(GL11.GL_BLEND)
        GL14.glBlendEquation(GL14.GL_FUNC_ADD)
        GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA)
        val program = checkNotNull(edgeProgram)
        GL20.glUseProgram(program.id)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
        GL20.glUniform1i(program["mask"], 0)
        GL20.glUniform2f(program["origin"], crop.x.toFloat(), crop.y.toFloat())
        GL20.glUniform2f(program["texel"], 1f / textureWidth, 1f / textureHeight)
        GL20.glUniform2f(program["limit"], crop.width - 0.5f, crop.height - 0.5f)
        GL20.glUniform1f(program["band"], band)
        GL20.glUniform1f(program["halfStroke"], halfStroke)
        GL20.glUniform4f(program["ink"], (color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f,
            (color and 255) / 255f, (color ushr 24) / 255f * alpha)
        GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun close() {
        maskProgram?.close(); maskProgram = null
        edgeProgram?.close(); edgeProgram = null
        if (vao != 0) GL30.glDeleteVertexArrays(vao)
        if (instances != 0) GL15.glDeleteBuffers(instances)
        if (texture != 0) GL11.glDeleteTextures(texture)
        if (depth != 0) GL30.glDeleteRenderbuffers(depth)
        if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer)
        vao = 0; instances = 0; texture = 0; depth = 0; framebuffer = 0
        textureWidth = 0; textureHeight = 0
        maskKey = null; maskCrop = null; supported = null
    }

    private class Program(vertex: String, fragment: String, names: List<String>) : AutoCloseable {
        val id = GL20.glCreateProgram()
        private val uniforms: Map<String, Int>

        init {
            try {
                attach(GL20.GL_VERTEX_SHADER, vertex)
                attach(GL20.GL_FRAGMENT_SHADER, fragment)
                GL20.glLinkProgram(id)
                check(GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) != 0) { GL20.glGetProgramInfoLog(id, 4096) }
                uniforms = names.associateWith { GL20.glGetUniformLocation(id, it) }
            } catch (failure: Exception) {
                GL20.glDeleteProgram(id)
                throw failure
            }
        }

        private fun attach(kind: Int, source: String) {
            val shader = GL20.glCreateShader(kind)
            try {
                GL20.glShaderSource(shader, source)
                GL20.glCompileShader(shader)
                check(GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) != 0) { GL20.glGetShaderInfoLog(shader, 4096) }
                GL20.glAttachShader(id, shader)
            } finally {
                GL20.glDeleteShader(shader)
            }
        }

        operator fun get(name: String): Int = uniforms.getValue(name)
        override fun close() = GL20.glDeleteProgram(id)
    }

    private companion object {
        val MASK_VERTEX = """
            #version 330 core
            layout(location = 0) in vec4 instance;
            uniform vec2 origin, extent;
            uniform float band;
            uniform int interior;
            flat out vec4 circle;
            const vec2 quad[4] = vec2[4](vec2(-1,-1), vec2(1,-1), vec2(-1,1), vec2(1,1));
            const float diagonal = 0.70710678118;
            const vec2 octagon[10] = vec2[10](vec2(0), vec2(1,0), vec2(diagonal,diagonal), vec2(0,1),
                vec2(-diagonal,diagonal), vec2(-1,0), vec2(-diagonal,-diagonal), vec2(0,-1), vec2(diagonal,-diagonal), vec2(1,0));
            void main() {
                circle = vec4(instance.xy - origin, instance.zw);
                vec2 p;
                if (interior != 0) {
                    float minRadius = min(circle.z, circle.w);
                    float shrink = max(1.0 - (band + 1.0) / minRadius, 0.0);
                    p = circle.xy + octagon[gl_VertexID] * circle.zw * shrink;
                } else {
                    p = circle.xy + quad[gl_VertexID] * (circle.zw + vec2(band + 1.0));
                }
                gl_Position = vec4(p / extent * 2.0 - 1.0, interior != 0 ? 0.0 : 0.5, 1.0);
            }
        """.trimIndent()

        val MASK_FRAGMENT = """
            #version 330 core
            flat in vec4 circle;
            uniform float band;
            uniform int interior;
            out float value;
            void main() {
                if (interior != 0) {
                    value = 1.0;
                } else {
                    vec2 relative = (gl_FragCoord.xy - circle.xy) / circle.zw;
                    float radial = length(relative);
                    float gradient = length(relative / circle.zw) / max(radial, 0.0001);
                    float distance = (1.0 - radial) / max(gradient, 1.0 / max(circle.z, circle.w));
                    value = clamp(0.5 + distance * (0.5 / band), 0.0, 1.0);
                }
            }
        """.trimIndent()

        val EDGE_VERTEX = """
            #version 330 core
            const vec2 quad[4] = vec2[4](vec2(-1,-1), vec2(1,-1), vec2(-1,1), vec2(1,1));
            void main() { gl_Position = vec4(quad[gl_VertexID], 0, 1); }
        """.trimIndent()

        val EDGE_FRAGMENT = """
            #version 330 core
            uniform sampler2D mask;
            uniform vec2 origin, texel, limit;
            uniform float band, halfStroke;
            uniform vec4 ink;
            out vec4 color;
            float distanceAt(vec2 p) {
                return (texture(mask, clamp(p, vec2(0.5), limit) * texel).r - 0.5) * (2.0 * band);
            }
            void main() {
                vec2 p = gl_FragCoord.xy - origin;
                float d = distanceAt(p);
                float fill = clamp(d + 0.5, 0.0, 1.0) * 0.025;
                float outer = clamp(d + halfStroke + 0.5, 0.0, 1.0);
                float inner = clamp(d - halfStroke + 0.5, 0.0, 1.0);
                if (outer > 0.0 && inner < 1.0) {
                    // Erode the union locally. A circle's own interior edge cannot become a seam.
                    vec2 axis = vec2(halfStroke, 0.0);
                    vec2 diag = vec2(halfStroke * 0.70710678);
                    float nearest = min(d, min(distanceAt(p + axis), distanceAt(p - axis)));
                    nearest = min(nearest, min(distanceAt(p + axis.yx), distanceAt(p - axis.yx)));
                    nearest = min(nearest, min(distanceAt(p + diag), distanceAt(p - diag)));
                    nearest = min(nearest, min(distanceAt(p + vec2(diag.x, -diag.y)), distanceAt(p - vec2(diag.x, -diag.y))));
                    inner = clamp(nearest + 0.5, 0.0, 1.0);
                }
                float line = clamp(outer - inner, 0.0, 1.0) * ink.a;
                float alpha = line + (1.0 - line) * fill;
                color = vec4(ink.rgb * alpha, alpha);
            }
        """.trimIndent()
    }
}
