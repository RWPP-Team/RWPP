/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.java.JavaBitmap
import com.corrodinggames.rts.java.JavaCanvas
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.EXTTextureFilterAnisotropic
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL14
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL21
import org.lwjgl.opengl.GLContext
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.pow
import kotlin.math.roundToInt

private object OptInLiveFrameDumper {
    private val dumpDir: File? = System.getProperty("rwpp.debugFrameDumpDir")
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it).apply { mkdirs() } }
    val isEnabled: Boolean get() = dumpDir != null
    private val zoomSweepEnabled: Boolean = java.lang.Boolean.getBoolean("rwpp.debugZoomSweep")
    private val zoomSweepTargets = floatArrayOf(0.65f, 0.90f, 1.05f, 1.35f, 1.60f, 2.05f, 1.55f, 1.15f, 0.80f, 1.00f)
    private var zoomSweepStarted = false
    private val initialDelayNs: Long =
        ((System.getProperty("rwpp.debugFrameDelaySec")?.toDoubleOrNull() ?: 2.5) * 1_000_000_000.0).toLong()
    private var lastCaptureNs = 0L
    private var capturedCount = 0
    private const val MAX_CAPTURES = 10
    private const val INTERVAL_NS = 550_000_000L

    fun maybeApplyZoomSweep(engine: GameEngine) {
        if (!zoomSweepEnabled || dumpDir == null || capturedCount >= MAX_CAPTURES) return
        val now = System.nanoTime()
        if (lastCaptureNs == 0L || now < lastCaptureNs) return
        if (!zoomSweepStarted) {
            zoomSweepStarted = true
        }
        val targetZoom = zoomSweepTargets[capturedCount.coerceIn(0, zoomSweepTargets.lastIndex)]
        engine.userZoomFactor = targetZoom
        engine.zoomScale = targetZoom * engine.zoomDensityFactor.coerceAtLeast(0.5f)
    }

    fun maybeCapture(engine: GameEngine) {
        val dir = dumpDir ?: return
        if (capturedCount >= MAX_CAPTURES) return
        val now = System.nanoTime()
        if (lastCaptureNs == 0L) {
            lastCaptureNs = now + initialDelayNs
            return
        }
        val interval = if (zoomSweepEnabled) 220_000_000L else INTERVAL_NS
        if (now - lastCaptureNs < interval) return
        val access = engine as? NativeDesktopWorldAccess ?: return
        val base = access.rwppPostImage() ?: return
        val slickImage = (base.image?.loadedImage as? JavaBitmap)?.slickImage ?: return
        val tex = slickImage.texture ?: return
        val texId = tex.textureID
        val texW = tex.textureWidth
        val texH = tex.textureHeight
        val drawW = slickImage.width.coerceIn(1, texW)
        val drawH = slickImage.height.coerceIn(1, texH)
        if (texId <= 0 || texW <= 64 || texH <= 64) return
        lastCaptureNs = now
        val index = capturedCount++
        val zoomTag = if (zoomSweepEnabled) "_z${(engine.zoomScale * 100f).toInt()}" else ""
        runCatching {
            (base.nativePostGraphics() as? JavaCanvas)?.flushBitmap()
            val prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId)
            val buf = BufferUtils.createByteBuffer(texW * texH * 4)
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex)
            val img = BufferedImage(drawW, drawH, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until drawH) {
                val srcRow = y * texW * 4
                for (x in 0 until drawW) {
                    val o = srcRow + x * 4
                    val r = buf.get(o).toInt() and 0xFF
                    val g = buf.get(o + 1).toInt() and 0xFF
                    val b = buf.get(o + 2).toInt() and 0xFF
                    img.setRGB(x, y, (r shl 16) or (g shl 8) or b)
                }
            }
            val out = File(
                dir,
                "live_frame_${index.toString().padStart(2, '0')}${zoomTag}_p${WorldCombatParticles.activeParticleCount()}_d${WorldCombatParticles.activeGroundDecalCount()}.png",
            )
            ImageIO.write(img, "png", out)
            GameEngine.log("RWPP live frame captured via glGetTexImage: ${out.name} (${drawW}x${drawH}, tex=${texW}x${texH}, zoom=${engine.zoomScale})")
        }
        // Also capture the presented frontbuffer (post-shader + CAS + HUD) for full visual audit when debug dumping.
        if (index == 0 || index == 2 || index == 4 || index == 5) {
            runCatching {
                val prevFbo = GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER_BINDING)
                val prevReadBuf = GL11.glGetInteger(GL11.GL_READ_BUFFER)
                val prevPackAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT)
                val prevPackRowLen = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH)
                val vp = BufferUtils.createIntBuffer(16)
                GL11.glGetInteger(GL11.GL_VIEWPORT, vp)
                val fw = vp.get(2).coerceIn(1, 3840)
                val fh = vp.get(3).coerceIn(1, 2160)
                if (fw >= 200 && fh >= 200) {
                    try {
                        org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER, 0)
                        GL11.glReadBuffer(GL11.GL_FRONT)
                        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1)
                        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0)
                        val fbuf = BufferUtils.createByteBuffer(fw * fh * 4)
                        GL11.glReadPixels(0, 0, fw, fh, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, fbuf)
                        val fimg = BufferedImage(fw, fh, BufferedImage.TYPE_INT_RGB)
                        for (y in 0 until fh) {
                            val srcRow = (fh - 1 - y) * fw * 4
                            for (x in 0 until fw) {
                                val o = srcRow + x * 4
                                val r = fbuf.get(o).toInt() and 0xFF
                                val g = fbuf.get(o + 1).toInt() and 0xFF
                                val b = fbuf.get(o + 2).toInt() and 0xFF
                                fimg.setRGB(x, y, (r shl 16) or (g shl 8) or b)
                            }
                        }
                        val fout = File(dir, "final_frame_${index.toString().padStart(2, '0')}${zoomTag}.png")
                        ImageIO.write(fimg, "png", fout)
                        GameEngine.log("RWPP final presented frame captured: ${fout.name} (${fw}x${fh})")
                    } finally {
                        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevPackAlign)
                        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, prevPackRowLen)
                        GL11.glReadBuffer(prevReadBuf)
                        org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER, prevFbo)
                    }
                }
            }
        }
    }
}

internal actual fun configureSmoothVfxAtlasTexture(graphics: GraphicsEngine, texture: BitmapOrTexture) {
    (texture.loadedImage as? JavaBitmap)?.slickImage?.filter = org.newdawn.slick.Image.FILTER_LINEAR
    // Uploading a brand-new Slick texture via commitPixelData()/reloadFromImageData() invokes
    // InternalTextureLoader.getTexture() which binds the GL texture directly without updating
    // Slick's TextureImpl.lastBind cache. Unbind so the very next drawImage() binds cleanly!
    runCatching { org.newdawn.slick.opengl.TextureImpl.unbind() }
    (graphics as? JavaCanvas)?.let { jc ->
        runCatching {
            JavaCanvas.lastBoundGraphics = null
            jc.makeCurrent()
        }
    }
}

internal actual fun canShareVfxAtlasGraphics(cached: GraphicsEngine?, current: GraphicsEngine): Boolean =
    cached === current || (cached is JavaCanvas && current is JavaCanvas)

internal actual fun applyParticleTintPaint(
    paint: android.graphics.Paint,
    argb: Int,
    untinted: Boolean,
    androidFilterLookup: (Int) -> android.graphics.ColorFilter?,
) {
    // Desktop JavaCanvas multiplies vertex RGBA directly from paint.color without LightingColorFilter,
    // avoiding per-particle MODE_NORMAL <-> MODE_ADD glBlendFunc + vertex-buffer flushes!
    if (paint.colorFilter != null) paint.setColorFilter(null)
    val targetColor = if (untinted) ((argb and -0x1000000) or 0x00FFFFFF) else argb
    if (paint.color != targetColor) paint.setColor(targetColor)
}

internal actual fun loadHdTextureFromResource(graphics: GraphicsEngine?, resourcePath: String): BitmapOrTexture? {
    val stream = WorldHdTextures::class.java.classLoader?.getResourceAsStream(resourcePath) ?: return null
    val javaCanvas = graphics as? JavaCanvas
    // Flush any queued vertices before Slick uploads a new GL texture (critical inside FBOGraphics
    // console icon previews so InternalTextureLoader never corrupts Slick's TextureImpl.lastBind cache).
    runCatching { javaCanvas?.flushBitmap() }
    val loaded = try {
        stream.use { input ->
            val imageData = JavaCanvas.readImageDataFromStream(input)
            JavaCanvas.createBitmapFromImageData(imageData, null).apply {
                setName(resourcePath)
                PENDING_setFlagO(true)
                setKeepInGpuMemory(true)
            }
        }
    } finally {
        // InternalTextureLoader.getTexture() binds the freshly uploaded GL texture directly without
        // updating Slick's TextureImpl.lastBind cache; invalidate Slick's cache so the very next
        // drawImage() always binds its true texture and never draws a stale/white quad!
        runCatching { org.newdawn.slick.opengl.TextureImpl.unbind() }
        if (javaCanvas != null) {
            runCatching {
                JavaCanvas.lastBoundGraphics = null
                javaCanvas.makeCurrent()
            }
        }
    }
    if (loaded != null) {
        val isTileset = resourcePath.startsWith("rwpp/hd_tilesets/")
        enableCrispMipmapsForTexture(
            graphics = graphics,
            texture = loaded,
            maxMipLevel = if (isTileset) 2 else 4,
            preserveSilhouette = !isTileset &&
                !resourcePath.startsWith("rwpp/hd_heat/") &&
                !resourcePath.startsWith("rwpp/hd_emissive/"),
        )
    }
    return loaded
}

private var loggedMipDiagnostic = false
private var loggedMipError = false

/**
 * Uploads a complete, spec-compliant premultiplied-alpha mipmap pyramid (all levels down to 1x1)
 * onto a Slick2D OpenGL texture using its exact level-0 internal format, with silhouette-preserving
 * contrast sharpening on levels `1..maxMipLevel`.
 *
 * Restores all active texture unit, pixel pack/unpack, PBO, and 2D texture bindings without
 * disturbing any active FBO, and verifies `glGetError()` before enabling `GL_LINEAR_MIPMAP_LINEAR`
 * so a texture can never become mipmap-incomplete.
 */
internal actual fun enableCrispMipmapsForTexture(
    graphics: GraphicsEngine?,
    texture: BitmapOrTexture?,
    maxMipLevel: Int,
    preserveSilhouette: Boolean,
) {
    if (texture == null || maxMipLevel <= 0) return
    val javaBitmap = (texture.loadedImage as? JavaBitmap) ?: (texture as? JavaBitmap) ?: return
    val slickImage = javaBitmap.slickImage ?: return
    val glTex = slickImage.texture ?: return
    val texId = glTex.textureID
    val texW = glTex.textureWidth
    val texH = glTex.textureHeight
    if (texId <= 0 || texW < 32 || texH < 32) return
    // Only generate hardware mip chains for valid power-of-two textures (Slick pads textures to POT).
    if ((texW and (texW - 1)) != 0 || (texH and (texH - 1)) != 0) return

    val caps = runCatching { GLContext.getCapabilities() }.getOrNull() ?: return
    val javaCanvas = graphics as? JavaCanvas
    runCatching { javaCanvas?.flushBitmap() }
    // Synchronize JavaBitmap.filterMode = 1 (FILTER_LINEAR) BEFORE uploading mipmaps via the public
    // flag setter so JavaCanvas.java sees filterMode == 1 and never calls slickImage.setFilter(1)
    // to clobber our GL_LINEAR_MIPMAP_LINEAR minification state later!
    runCatching { javaBitmap.PENDING_setFlagO(true) }

    val prevActiveTex = runCatching { GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE) }.getOrDefault(GL13.GL_TEXTURE0)
    if (prevActiveTex != GL13.GL_TEXTURE0) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
    }
    val prevTex = runCatching { GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D) }.getOrDefault(0)
    val prevPackAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT)
    val prevUnpackAlign = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT)
    val prevPackRowLen = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH)
    val prevUnpackRowLen = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH)
    val prevPackSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS)
    val prevPackSkipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS)
    val prevUnpackSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS)
    val prevUnpackSkipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS)
    val prevPackPbo = if (caps.OpenGL21) GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING) else 0
    val prevUnpackPbo = if (caps.OpenGL21) GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) else 0

    try {
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // Drain any pre-existing GL error before our own verification checks.
        }
        if (caps.OpenGL21) {
            if (prevPackPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0)
            if (prevUnpackPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
        }
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1)
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1)
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0)
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0)
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0)
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0)
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0)
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0)

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId)
        val glW = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH)
        val glH = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT)
        val glInternalFmt = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT)
        if (OptInLiveFrameDumper.isEnabled && !loggedMipDiagnostic) {
            loggedMipDiagnostic = true
            GameEngine.log(
                "RWPP mipmap diag: texId=$texId slick=${texW}x$texH gl=${glW}x$glH " +
                    "internalFmt=0x${glInternalFmt.toString(16)} activeTex=0x${prevActiveTex.toString(16)} " +
                    "packPbo=$prevPackPbo unpackPbo=$prevUnpackPbo unpackRowLen=$prevUnpackRowLen",
            )
        }
        if (glW != texW || glH != texH || glInternalFmt == 0) {
            return
        }

        val level0 = BufferUtils.createByteBuffer(glW * glH * 4)
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, level0)
        val readErr = GL11.glGetError()
        if (readErr != GL11.GL_NO_ERROR) {
            if (!loggedMipError) {
                loggedMipError = true
                GameEngine.logWarning("RWPP mipmap glGetTexImage failed: texId=$texId ${glW}x$glH glErr=0x${readErr.toString(16)}")
            }
            return
        }

        var curW = glW
        var curH = glH
        var curRgba = ByteArray(curW * curH * 4)
        level0.get(curRgba)

        // Upload the COMPLETE mipmap pyramid all the way down to 1x1 with the exact level-0
        // internal format so every GPU driver considers the texture 100% mipmap-complete.
        var fullMaxLevel = 0
        var uploadFailed = false
        while (curW > 1 || curH > 1) {
            fullMaxLevel++
            val nextW = (curW shr 1).coerceAtLeast(1)
            val nextH = (curH shr 1).coerceAtLeast(1)
            val sharpen = preserveSilhouette && fullMaxLevel <= maxMipLevel && fullMaxLevel <= 3 && nextW >= 8 && nextH >= 8
            val nextRgba = downsampleMipLevelPremultiplied(
                src = curRgba,
                srcW = curW,
                srcH = curH,
                dstW = nextW,
                dstH = nextH,
                preserveSilhouette = sharpen,
            )
            val mipBuf = BufferUtils.createByteBuffer(nextRgba.size)
            mipBuf.put(nextRgba).flip()
            GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                fullMaxLevel,
                glInternalFmt,
                nextW,
                nextH,
                0,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                mipBuf,
            )
            val err = GL11.glGetError()
            if (err != GL11.GL_NO_ERROR) {
                uploadFailed = true
                if (!loggedMipError) {
                    loggedMipError = true
                    GameEngine.logWarning(
                        "RWPP mipmap upload failed: texId=$texId ${glW}x$glH fmt=0x${glInternalFmt.toString(16)} " +
                            "level=$fullMaxLevel (${nextW}x$nextH) glErr=0x${err.toString(16)}",
                    )
                }
                break
            }
            curRgba = nextRgba
            curW = nextW
            curH = nextH
        }

        if (!uploadFailed && fullMaxLevel > 0) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, fullMaxLevel)
            GL11.glTexParameterf(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LOD, maxMipLevel.coerceAtMost(fullMaxLevel).toFloat())
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            val paramErr = GL11.glGetError()
            if (paramErr != GL11.GL_NO_ERROR) {
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
                if (!loggedMipError) {
                    loggedMipError = true
                    GameEngine.logWarning("RWPP mipmap params failed: texId=$texId glErr=0x${paramErr.toString(16)}")
                }
            } else {
                if (caps.OpenGL14) {
                    runCatching {
                        GL11.glTexParameterf(
                            GL11.GL_TEXTURE_2D,
                            GL14.GL_TEXTURE_LOD_BIAS,
                            if (preserveSilhouette) -0.45f else -0.30f,
                        )
                    }
                }
                if (caps.GL_EXT_texture_filter_anisotropic) {
                    runCatching {
                        val maxAniso = GL11.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT)
                        GL11.glTexParameterf(
                            GL11.GL_TEXTURE_2D,
                            EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                            maxAniso.coerceIn(1f, 4f),
                        )
                    }
                }
                while (GL11.glGetError() != GL11.GL_NO_ERROR) {
                    // Clear optional LOD_BIAS / anisotropic errors if any driver rejects them.
                }
            }
        }
    } catch (_: Throwable) {
        // Safely degrade to standard linear filtering if current thread lacks GL context (e.g. unit tests).
        runCatching { GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR) }
    } finally {
        runCatching {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevPackAlign)
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevUnpackAlign)
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, prevPackRowLen)
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, prevUnpackRowLen)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, prevPackSkipRows)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, prevPackSkipPixels)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, prevUnpackSkipRows)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, prevUnpackSkipPixels)
            if (caps.OpenGL21) {
                if (prevPackPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackPbo)
                if (prevUnpackPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, prevUnpackPbo)
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex)
            if (prevActiveTex != GL13.GL_TEXTURE0) {
                GL13.glActiveTexture(prevActiveTex)
            }
        }
        runCatching { org.newdawn.slick.opengl.TextureImpl.unbind() }
    }
}

internal fun downsampleMipLevelPremultiplied(
    src: ByteArray,
    srcW: Int,
    srcH: Int,
    dstW: Int,
    dstH: Int,
    preserveSilhouette: Boolean,
): ByteArray {
    val raw = ByteArray(dstW * dstH * 4)
    for (y in 0 until dstH) {
        val sy = y shl 1
        val row0 = sy * srcW * 4
        val row1 = (sy + 1).coerceAtMost(srcH - 1) * srcW * 4
        val dstRow = y * dstW * 4
        for (x in 0 until dstW) {
            val sx = x shl 1
            val o00 = row0 + (sx shl 2)
            val o10 = row0 + ((sx + 1).coerceAtMost(srcW - 1) shl 2)
            val o01 = row1 + (sx shl 2)
            val o11 = row1 + ((sx + 1).coerceAtMost(srcW - 1) shl 2)

            val a00 = (src[o00 + 3].toInt() and 0xFF) / 255f
            val a10 = (src[o10 + 3].toInt() and 0xFF) / 255f
            val a01 = (src[o01 + 3].toInt() and 0xFF) / 255f
            val a11 = (src[o11 + 3].toInt() and 0xFF) / 255f
            val sumA = a00 + a10 + a01 + a11
            val outO = dstRow + (x shl 2)
            if (sumA <= 0.0001f) {
                raw[outO] = 0; raw[outO + 1] = 0; raw[outO + 2] = 0; raw[outO + 3] = 0
                continue
            }
            val invA = 1f / sumA
            val r = (
                (src[o00].toInt() and 0xFF) * a00 +
                    (src[o10].toInt() and 0xFF) * a10 +
                    (src[o01].toInt() and 0xFF) * a01 +
                    (src[o11].toInt() and 0xFF) * a11
                ) * invA
            val g = (
                (src[o00 + 1].toInt() and 0xFF) * a00 +
                    (src[o10 + 1].toInt() and 0xFF) * a10 +
                    (src[o01 + 1].toInt() and 0xFF) * a01 +
                    (src[o11 + 1].toInt() and 0xFF) * a11
                ) * invA
            val b = (
                (src[o00 + 2].toInt() and 0xFF) * a00 +
                    (src[o10 + 2].toInt() and 0xFF) * a10 +
                    (src[o01 + 2].toInt() and 0xFF) * a01 +
                    (src[o11 + 2].toInt() and 0xFF) * a11
                ) * invA
            var avgA = sumA * 0.25f
            var rf = r
            var gf = g
            var bf = b
            if (preserveSilhouette && avgA in 0.14f..0.90f) {
                // Keep zoomed-out sprite silhouette borders crisp and subtly grounded like vanilla's dark outline.
                avgA = avgA.pow(0.86f).coerceIn(0f, 1f)
                rf *= 0.88f
                gf *= 0.88f
                bf *= 0.88f
            }
            raw[outO] = rf.roundToInt().coerceIn(0, 255).toByte()
            raw[outO + 1] = gf.roundToInt().coerceIn(0, 255).toByte()
            raw[outO + 2] = bf.roundToInt().coerceIn(0, 255).toByte()
            raw[outO + 3] = (avgA * 255f).roundToInt().coerceIn(0, 255).toByte()
        }
    }
    if (!preserveSilhouette) return raw

    // Mild local unsharp contrast on opaque interior mip pixels so zoomed-out armor panels, turrets,
    // and team colors remain unmistakably readable without introducing bright ringing.
    val sharp = raw.copyOf()
    val strength = 0.24f
    for (y in 1 until dstH - 1) {
        val row = y * dstW * 4
        for (x in 1 until dstW - 1) {
            val o = row + (x shl 2)
            val a = raw[o + 3].toInt() and 0xFF
            if (a < 180) continue
            val oL = o - 4
            val oR = o + 4
            val oU = o - dstW * 4
            val oD = o + dstW * 4
            if ((raw[oL + 3].toInt() and 0xFF) < 150 ||
                (raw[oR + 3].toInt() and 0xFF) < 150 ||
                (raw[oU + 3].toInt() and 0xFF) < 150 ||
                (raw[oD + 3].toInt() and 0xFF) < 150
            ) {
                continue
            }
            for (ch in 0 until 3) {
                val c = raw[o + ch].toInt() and 0xFF
                val avg = (
                    (raw[oL + ch].toInt() and 0xFF) +
                        (raw[oR + ch].toInt() and 0xFF) +
                        (raw[oU + ch].toInt() and 0xFF) +
                        (raw[oD + ch].toInt() and 0xFF)
                    ) * 0.25f
                val delta = ((c - avg) * strength).coerceIn(-26f, 26f)
                sharp[o + ch] = (c + delta).roundToInt().coerceIn(0, 255).toByte()
            }
        }
    }
    return sharp
}

internal actual fun drawNativeWorldBackend(
    engine: GameEngine,
    canvas: Any?,
    frameDelta: Float,
    invokeNative: () -> Unit,
) {
    DesktopWorldProjectedShadows.beginDrawGame()
    try {
        try {
            OptInLiveFrameDumper.maybeApplyZoomSweep(engine)
            invokeNative()
            DesktopWorldPostShaderEnhancements.bindNativePostShader(engine)
            OptInLiveFrameDumper.maybeCapture(engine)
        } catch (exception: java.lang.reflect.InvocationTargetException) {
            throw exception.targetException
        }
    } finally {
        DesktopWorldProjectedShadows.endDrawGame()
    }
}

internal actual fun drawNativeMapBackend(
    map: NativeMap,
    frameDelta: Float,
    invokeNative: () -> Unit,
) {
    DesktopWorldTerrainMaterials.beginMap(map, frameDelta)
    invokeNative()
    GameEngine.getInstance()?.let { WorldCombatParticles.drawGroundDecals(it, frameDelta) }
    DesktopWorldProjectedShadows.drawVisible()
    GameEngine.getInstance()?.let { DesktopWorldUnitMaterials.drawVisible(it) }
}

internal actual fun replacesNativeProjectedShadowBackend(unit: OrderableUnit): Boolean =
    DesktopWorldProjectedShadows.replacesNative(unit)

internal actual fun trimWorldGraphicsBackendMemory(aggressive: Boolean) {
    WorldCombatParticles.clear()
}

internal actual fun isPaintAlreadySmooth(paint: android.graphics.Paint): Boolean = false

internal actual fun drawAndroidWrappedFastPath(
    graphics: GraphicsEngine,
    texture: BitmapOrTexture,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    paint: android.graphics.Paint?,
    offsetX: Float,
    offsetY: Float,
    spacingX: Int,
    spacingY: Int,
): Boolean = false
