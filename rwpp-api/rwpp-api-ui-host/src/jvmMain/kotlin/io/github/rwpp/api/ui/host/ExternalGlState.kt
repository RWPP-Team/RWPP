/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.host

import org.lwjgl.opengl.*

/** GL attribute stacks omit modern bindings and matrix contents shared by Slick and Skia. */
class ExternalGlState : AutoCloseable {
    private val framebuffer = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING)
    private val readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
    private val renderbuffer = GL11.glGetInteger(GL30.GL_RENDERBUFFER_BINDING)
    private val program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
    private val vertexArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)
    private val arrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING)
    private val elementBuffer = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING)
    private val unpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
    private val packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING)
    private val activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
    private val matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE)
    private val hasSamplers = GLContext.getCapabilities().OpenGL33
    private val samplers = IntArray(8)

    init {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)
        GL11.glPushClientAttrib(-1)
        for (unit in samplers.indices) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit)
            if (hasSamplers) samplers[unit] = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING)
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        for (mode in intArrayOf(GL11.GL_TEXTURE, GL11.GL_PROJECTION, GL11.GL_MODELVIEW)) {
            GL11.glMatrixMode(mode)
            GL11.glPushMatrix()
        }
        GL13.glActiveTexture(activeTexture)
        GL11.glMatrixMode(matrixMode)
    }

    override fun close() {
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        for (mode in intArrayOf(GL11.GL_MODELVIEW, GL11.GL_PROJECTION, GL11.GL_TEXTURE)) {
            GL11.glMatrixMode(mode)
            GL11.glPopMatrix()
        }
        GL30.glBindVertexArray(vertexArray)
        // Draw/read buffer selectors belong to their FBO. Pop attributes only after restoring
        // the owner, otherwise GL_BACK from the window would be applied to Skia's offscreen FBO.
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer)
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer)
        GL11.glPopClientAttrib()
        GL11.glPopAttrib()
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, renderbuffer)
        GL20.glUseProgram(program)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arrayBuffer)
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elementBuffer)
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer)
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer)
        if (hasSamplers) for (unit in samplers.indices) GL33.glBindSampler(unit, samplers[unit])
        GL13.glActiveTexture(activeTexture)
        GL11.glMatrixMode(matrixMode)
    }
}

/**
 * Lightweight GL state guard for Skia passes that run at the end of a Slick frame
 * (immediately before window compositing and `Display.swapBuffers`).
 *
 * Avoids all 21 synchronous `glGetInteger` pipeline stalls, `GL_ALL_ATTRIB_BITS`, and heap
 * allocations while restoring every modern binding and fixed-function attribute Skia modifies
 * back to Slick's clean default window state.
 */
inline fun withWindowFixedFunctionGlState(hasOpenGL33: Boolean, block: () -> Unit) {
    val srgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB)
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT or GL11.GL_COLOR_BUFFER_BIT or GL11.GL_SCISSOR_BIT or
            GL11.GL_STENCIL_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT or GL11.GL_TEXTURE_BIT or
            GL11.GL_VIEWPORT_BIT or GL11.GL_CURRENT_BIT or GL11.GL_POLYGON_BIT or GL11.GL_PIXEL_MODE_BIT
    )
    GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT or GL11.GL_CLIENT_PIXEL_STORE_BIT)
    GL13.glActiveTexture(GL13.GL_TEXTURE0)
    GL11.glMatrixMode(GL11.GL_TEXTURE)
    GL11.glPushMatrix()
    GL11.glMatrixMode(GL11.GL_PROJECTION)
    GL11.glPushMatrix()
    GL11.glMatrixMode(GL11.GL_MODELVIEW)
    GL11.glPushMatrix()
    try {
        block()
    } finally {
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        GL11.glPopMatrix()
        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glPopMatrix()
        GL11.glMatrixMode(GL11.GL_TEXTURE)
        GL11.glPopMatrix()
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        GL30.glBindVertexArray(0)
        // Restore window FBO before popping attributes so GL_BACK applies to framebuffer 0.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0)
        GL11.glPopClientAttrib()
        GL11.glPopAttrib()
        if (srgb) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB)
        GL20.glUseProgram(0)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0)
        if (hasOpenGL33) {
            for (unit in 0..7) GL33.glBindSampler(unit, 0)
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL13.glClientActiveTexture(GL13.GL_TEXTURE0)
    }
}

private val fixedTextureUnits by lazy { GL11.glGetInteger(GL13.GL_MAX_TEXTURE_UNITS) }

/** Pair with endWindowOverlay. Some drivers omit framebuffer sRGB from the attribute stack. */
fun beginWindowOverlay(): Boolean {
    val srgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB)
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT or GL11.GL_COLOR_BUFFER_BIT or GL11.GL_SCISSOR_BIT or
            GL11.GL_TEXTURE_BIT or GL11.GL_VIEWPORT_BIT or GL11.GL_CURRENT_BIT or GL11.GL_POLYGON_BIT
    )
    GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB)
    // Fixed-function drawing multiplies the fragment by every enabled 2D texture stage.
    for (unit in 1 until fixedTextureUnits) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit)
        GL11.glDisable(GL11.GL_TEXTURE_2D)
    }
    GL13.glActiveTexture(GL13.GL_TEXTURE0)
    GL11.glDisable(GL11.GL_TEXTURE_2D)
    return srgb
}

fun endWindowOverlay(srgb: Boolean) {
    GL11.glPopAttrib()
    if (srgb) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB)
}
