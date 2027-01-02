/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
package io.github.rwpp.graphics

import android.graphics.Paint
import com.corrodinggames.rts.game.units.land.Tank
import com.corrodinggames.rts.gameFramework.CommonUtils
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.UniquePaint
import com.corrodinggames.rts.java.JavaCanvas
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.*
import org.newdawn.slick.Color
import org.newdawn.slick.Graphics
import org.newdawn.slick.Image

internal actual fun beforeUnitDraw(obj: GameObject?) = UnitSpriteBatch.before(obj)

/**
 * Slick render thread only. Batch contiguous stock tank sprites in submission order.
 * The engine still chooses the frame, UV rectangle, tint and rotation of every sprite.
 */
internal object UnitSpriteBatch {
    private const val CAPACITY = 32768
    private val enabled = !java.lang.Boolean.getBoolean("rwpp.sprites.stock")
    private val allowCompute = !java.lang.Boolean.getBoolean("rwpp.sprites.direct")
    private const val FLOATS = 14
    private const val STRIDE = FLOATS * 4
    private val data = BufferUtils.createFloatBuffer(CAPACITY * FLOATS)
    private var scaleU = 0f
    private var scaleV = 0f
    private var previousAngle = 0f
    private var cosine = 1f
    private var sine = 0f
    private var transformLocation = -1
    private var runLength = 0
    private var context: ContextCapabilities? = null
    private var failed = false
    private var program = 0
    private var compute = 0
    private var vao = 0
    private var buffer = 0
    private var prepared = false
    private var canvas: JavaCanvas? = null
    private var bitmap: Any? = null
    private var filtered = false
    private var image: Image? = null
    private var logged = false
    private var submitted = 0L
    private var batches = 0L
    private var dispatches = 0L
    var active = false
        private set

    fun before(obj: GameObject?) {
        if (!enabled) return
        if (obj?.javaClass === Tank::class.java && obj.renderOrder != 0 && obj.renderOrder != 10) {
            // Mixed armies and small runs stay on the stock path.
            if (++runLength == 64) active = start()
        } else if (runLength != 0) {
            flush()
            runLength = 0
            active = false
            prepared = false
            canvas = null
            bitmap = null
            image = null
        }
    }

    private fun start(): Boolean {
        val caps = runCatching { GLContext.getCapabilities() }.getOrNull() ?: return false
        if (!caps.OpenGL33) return false
        if (caps !== context) {
            program = 0
            compute = 0
            vao = 0
            buffer = 0
            failed = false
            context = caps
        }
        if (failed) return false
        if (program != 0) return true
        try {
            program = link(GL20.GL_VERTEX_SHADER to VERTEX, GL20.GL_FRAGMENT_SHADER to FRAGMENT)
            transformLocation = GL20.glGetUniformLocation(program, "transformed")
            if (caps.OpenGL43 && allowCompute) {
                try {
                    compute = link(GL43.GL_COMPUTE_SHADER to COMPUTE)
                } catch (e: Exception) {
                    System.err.println("RWPP sprite compute unavailable: ${e.message}")
                }
            }
            vao = GL30.glGenVertexArrays()
            buffer = GL15.glGenBuffers()
            check(vao != 0 && buffer != 0)
            val previous = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)
            val previousBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING)
            try {
                GL30.glBindVertexArray(vao)
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer)
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, CAPACITY.toLong() * STRIDE, GL15.GL_STREAM_DRAW)
                check(GL15.glGetBufferParameteri(GL15.GL_ARRAY_BUFFER, GL15.GL_BUFFER_SIZE) >= CAPACITY * STRIDE)
                for (i in 0..3) {
                    GL20.glVertexAttribPointer(i, if (i == 3) 2 else 4, GL11.GL_FLOAT, false, STRIDE, i * 16L)
                    GL20.glEnableVertexAttribArray(i)
                    GL33.glVertexAttribDivisor(i, 1)
                }
            } finally {
                GL30.glBindVertexArray(previous)
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer)
            }
            return true
        } catch (e: Exception) {
            failed = true
            System.err.println("RWPP sprites unavailable: ${e.message}")
            return false
        }
    }

    fun prepare(self: Any, paint: Paint?, next: Any, texture: BitmapOrTexture?) {
        val filter = paint?.isAntiAlias == true
        prepared = (self as JavaCanvas).targetBitmap == null && paint?.colorFilter == null &&
            (paint as? UniquePaint)?.shader == null && texture?.shader == null
        if (!prepared || self !== canvas || bitmap !== next || filter != filtered) {
            // Flush before the native renderer changes blend mode, filter or shader.
            val tiny = data.position() in 1 until 8 * FLOATS
            flush()
            if (tiny) active = false
            canvas = self
            bitmap = next
            filtered = filter
        }
    }

    fun add(self: Any, next: Image, x: Float, y: Float, w: Float, h: Float,
            l: Float, t: Float, r: Float, b: Float, color: Color?, angle: Float): Boolean {
        if (!prepared || self !== canvas || JavaCanvas.currentShader != null || color == null) {
            flush()
            return false
        }
        val data = this.data
        if (image !== next || !data.hasRemaining()) flush()
        if (data.position() == 0) {
            image = next
            scaleU = next.textureWidth / next.width
            scaleV = next.textureHeight / next.height
        }
        val a = angle + 90f
        data.put(x).put(y).put(w * .5f).put(h * .5f)
        data.put(l * scaleU).put(t * scaleV).put((r - l) * scaleU).put((b - t) * scaleV)
        data.put(color.r).put(color.g).put(color.b).put(color.a)
        // Preserve the stock trigonometric table, including its quantization.
        if (previousAngle != a) {
            previousAngle = a
            cosine = if (a == 0f) 1f else CommonUtils.cos(a)
            sine = if (a == 0f) 0f else CommonUtils.sin(a)
        }
        data.put(cosine).put(sine)
        return true
    }

    private fun flush() {
        val count = data.position() / FLOATS
        if (count == 0) return
        val graphics = checkNotNull(canvas).slickGraphics
        Graphics.setCurrent(graphics)
        graphics.flushBuffer()
        checkNotNull(image).bind()
        val prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
        val prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)
        val prevBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING)
        try {
            GL30.glBindVertexArray(vao)
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer)
            data.flip()
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, GL15.GL_STREAM_DRAW)
            val useCompute = compute != 0 && count >= 2048
            if (useCompute) transform(count)
            GL20.glUseProgram(program)
            GL20.glUniform1i(transformLocation, if (useCompute) 1 else 0)
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_FAN, 0, 4, count)
            submitted += count
            batches++
            if (!logged && count >= 128) {
                logged = true
                println("RWPP tank sprites count=$count compute=$useCompute instanced=true")
            }
        } finally {
            data.clear()
            GL30.glBindVertexArray(prevVao)
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevBuffer)
            GL20.glUseProgram(prevProgram)
            graphics.color.bind()
        }
    }

    private fun transform(count: Int) {
        val target = GL43.GL_SHADER_STORAGE_BUFFER
        val old = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING)
        val binding = GL30.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 0)
        val offset = if (binding != 0) GL32.glGetInteger64(GL43.GL_SHADER_STORAGE_BUFFER_START, 0) else 0L
        val size = if (binding != 0) GL32.glGetInteger64(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 0) else 0L
        try {
            GL30.glBindBufferBase(target, 0, buffer)
            GL20.glUseProgram(compute)
            GL43.glDispatchCompute((count + 127) / 128, 1, 1)
            GL42.glMemoryBarrier(GL42.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT)
            dispatches++
        } finally {
            if (size > 0) GL30.glBindBufferRange(target, 0, binding, offset, size)
            else GL30.glBindBufferBase(target, 0, binding)
            GL15.glBindBuffer(target, old)
        }
    }

    fun close() {
        if (context != null && runCatching { GLContext.getCapabilities() }.getOrNull() === context) {
            if (vao != 0) GL30.glDeleteVertexArrays(vao)
            if (buffer != 0) GL15.glDeleteBuffers(buffer)
            if (program != 0) GL20.glDeleteProgram(program)
            if (compute != 0) GL20.glDeleteProgram(compute)
        }
        if (context != null) data.clear()
        context = null
        active = false
        runLength = 0
        canvas = null
        bitmap = null
        image = null
    }

    internal fun link(vararg sources: Pair<Int, String>): Int {
        val p = GL20.glCreateProgram()
        try {
            for ((type, source) in sources) {
                val shader = GL20.glCreateShader(type)
                try {
                    GL20.glShaderSource(shader, source)
                    GL20.glCompileShader(shader)
                    check(GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) != 0) {
                        GL20.glGetShaderInfoLog(shader, 2048)
                    }
                    GL20.glAttachShader(p, shader)
                } finally {
                    GL20.glDeleteShader(shader)
                }
            }
            GL20.glLinkProgram(p)
            check(GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) != 0) { GL20.glGetProgramInfoLog(p, 2048) }
            return p
        } catch (e: Exception) {
            GL20.glDeleteProgram(p)
            throw e
        }
    }

    private const val COMPUTE = """
        #version 430 core
        layout(local_size_x = 128) in;
        // vec2 alignment keeps the same 56-byte stride as the CPU and VAO.
        struct Sprite { vec2 center, size, uv0, uvSize, rg, ba, axes; };
        layout(std430, binding = 0) buffer Batch { Sprite sprites[]; };
        void main() {
            uint i = gl_GlobalInvocationID.x;
            if (i >= uint(sprites.length())) return;
            vec2 cs = sprites[i].axes;
            vec2 halfSize = sprites[i].size;
            sprites[i].size = cs * halfSize.x;
            sprites[i].axes = vec2(-cs.y, cs.x) * halfSize.y;
        }
    """
    private const val VERTEX = """
        #version 330 compatibility
        layout(location=0) in vec4 box;
        layout(location=1) in vec4 region;
        layout(location=2) in vec4 tint;
        layout(location=3) in vec2 axes;
        uniform bool transformed;
        out vec2 uv;
        flat out vec4 color;
        void main() {
            vec2 corner = vec2(gl_VertexID >= 2 ? 1 : 0, (gl_VertexID + 1) / 2 == 1 ? 1 : 0);
            vec2 signXY = 2.0 * corner - 1.0;
            vec2 dx = transformed ? box.zw : axes * box.z;
            vec2 dy = transformed ? axes : vec2(-axes.y, axes.x) * box.w;
            vec2 p = (dx * signXY.x + dy * signXY.y) + box.xy;
            gl_Position = gl_ModelViewProjectionMatrix * vec4(p, 0, 1);
            uv = region.xy + region.zw * corner;
            color = tint;
        }
    """
    private const val FRAGMENT = """
        #version 330 compatibility
        uniform sampler2D atlas;
        in vec2 uv;
        flat in vec4 color;
        out vec4 result;
        void main() { result = texture(atlas, uv) * color; }
    """
}
