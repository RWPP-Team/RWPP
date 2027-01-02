package io.github.rwpp.ui

import android.graphics.Rect
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.actions.SpecialActionCategory
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.game.units.custom.actions.CustomActionConfig
import com.corrodinggames.rts.game.units.custom.actions.ExtraAction
import com.corrodinggames.rts.game.units.custom.actions.ExtraActionActionType
import com.corrodinggames.rts.game.units.land.Tank
import io.github.rwpp.graphics.hudIconRequest
import io.github.rwpp.graphics.renderNativeHudIcon
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.java.JavaBitmap
import com.corrodinggames.rts.java.JavaCanvas
import io.github.rwpp.graphics.ActionImages
import io.github.rwpp.graphics.HudIconKey
import io.github.rwpp.graphics.HudIconRequest
import io.github.rwpp.graphics.releaseNativeHudTarget
import io.github.rwpp.graphics.withNativeHudCanvas
import io.github.rwpp.graphics.WorldTextureFrame
import io.github.rwpp.mixin.graphics.WorldMapTextureFilterMixin
import org.junit.Assume
import org.lwjgl.opengl.ContextAttribs
import org.lwjgl.opengl.Pbuffer
import org.lwjgl.opengl.PixelFormat
import org.newdawn.slick.Graphics
import kotlin.test.*

/** Real native GPU pixels, not the retired raster proxy or original-asset reconstruction. */
class NativeHudImagesGlTest {
    @Test
    fun gpuOnlyIconsKeepOrientationAndSurviveSourceDisposalAndNextNativeDraw() {
        val nativeDir = listOfNotNull(
            System.getProperty("rwpp.lwjgl.nativePath"),
            System.getenv("RWPP_LWJGL_NATIVE_PATH"), "D:/steam/steamapps/common/Rusted Warfare"
        )
            .map(java.nio.file.Path::of).firstOrNull { java.nio.file.Files.isRegularFile(it.resolve("lwjgl64.dll")) }
        Assume.assumeTrue("Steam LWJGL native unavailable", nativeDir != null)
        val oldPath = System.getProperty("org.lwjgl.librarypath")
        System.setProperty("org.lwjgl.librarypath", nativeDir!!.toString())
        val context = Pbuffer(128, 128, PixelFormat().withAlphaBits(8), null, null, ContextAttribs(3, 0))
        val singleton = GameEngine::class.java.getDeclaredField("al").apply { isAccessible = true }
        val previous = singleton.get(null)
        val nativeFields = listOf("currentCanvas", "lastBoundGraphics", "currentShader").map {
            JavaCanvas::class.java.getDeclaredField(it).apply { isAccessible = true }
        }
        val nativeValues = nativeFields.map { it.get(null) }
        var renderer: JavaCanvas? = null
        var texture: com.corrodinggames.rts.gameFramework.render.BitmapOrTexture? = null
        try {
            context.makeCurrent()
            JavaCanvas.currentShader = null; JavaCanvas.lastBoundGraphics = null
            val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
                .get(null) as sun.misc.Unsafe
            val engine = unsafe.allocateInstance(RWGameEngine::class.java) as RWGameEngine
            GameEngine::class.java.getField("renderLock").apply { isAccessible = true }.set(engine, Any())
            renderer = JavaCanvas().apply { width = 128; height = 128; slickGraphics = Graphics(128, 128) }
            engine.graphics = renderer
            singleton.set(null, engine)
            texture = renderer.createImage(4, 4, true)
            val source = renderer.createBitmapCanvas(texture)
            source.drawColor(0xff2040e0.toInt())
            source.drawRect(Rect(0, 0, 4, 2), android.graphics.Paint().apply { color = 0xffe04020.toInt() })
            source.flushBitmap()
            source.PENDING_noop_q()
            renderer.makeCurrent()
            texture.disposePixelData()
            // This generated texture has no asset path, CPU buffer or retained team-color provenance.
            assertNull(texture.pixelData)
            assertTrue(texture is JavaBitmap)
            val image = synchronized(engine.renderLock) {
                withNativeHudCanvas { canvas ->
                    canvas.drawImage(texture, Rect(0, 0, 4, 4), android.graphics.RectF(0f, 0f, 96f, 96f), null)
                }
            }
            val pixels = IntArray(96 * 96)
            image.readPixels(pixels)
            assertEquals(0xffe04020.toInt(), pixels[20 * 96 + 48], "top must remain red after GPU readback")
            assertEquals(0xff2040e0.toInt(), pixels[76 * 96 + 48], "bottom must remain blue after GPU readback")
            // Compare the native renderer and RWPP redirect using the same two-colour atlas.
            val tile = texture
            val paint = com.corrodinggames.rts.gameFramework.render.UniquePaint().apply { setFilterBitmap(false) }
            val src = Rect(0, 0, 4, 2)
            val dst = android.graphics.RectF(0f, 0f, 96f, 96f)
            fun tilePixels(redirect: Boolean): IntArray = synchronized(engine.renderLock) {
                val result = withNativeHudCanvas { canvas ->
                    if (redirect) {
                        WorldTextureFrame.draw(WorldTextureFrame.useSmoothing(requested = true, multiplayer = true)) {
                            WorldMapTextureFilterMixin.drawMapTile(canvas, tile, src, dst, paint)
                        }
                    } else canvas.drawImage(tile, src, dst, paint)
                }
                IntArray(96 * 96).also { result.readPixels(it) }
            }
            val vanilla = tilePixels(false)
            assertEquals(0xffe04020.toInt(), vanilla[48 * 96 + 48])
            assertContentEquals(vanilla, tilePixels(true), "Multiplayer tile edges must match native sampling")
            val emblem = System.getenv("RWPP_TEST_EMBLEM")?.let { path ->
                java.io.File(path).inputStream().use {
                    JavaCanvas.createBitmapFromImageData(JavaCanvas.readImageDataFromStream(it), path)
                        .also { bitmap -> bitmap.disposePixelData() }
                }
            } ?: tile
            try {
                val building = (unsafe.allocateInstance(CustomUnitMetadata::class.java) as CustomUnitMetadata).apply {
                    isBuilding = true
                    total_frames = 1
                    this.image = emblem
                }
                val config = CustomActionConfig().apply {
                    aiUse = ExtraActionActionType.upgrade
                    convertTo = "faction"
                    convertToUnit = CustomUnitMetadata.createResolvedUnitReference(building)
                    displayType = SpecialActionCategory.rally
                }
                val owner = (unsafe.allocateInstance(Tank::class.java) as Tank).apply {
                    team = com.corrodinggames.rts.game.Team.blankPlayer
                }
                val action = ExtraAction(config, config.convertToUnit)
                val request = action.hudIconRequest(owner)
                assertSame(emblem, request.icon)
                assertSame(emblem, ExtraAction(config, null).hudIconRequest(owner).icon)
                val rendered = synchronized(engine.renderLock) { renderNativeHudIcon(request) }
                val output = IntArray(96 * 96)
                rendered.readPixels(output)
                assertTrue(output.count { it ushr 24 > 0 } > 500)
                assertEquals(0, output.first() ushr 24)
                if (emblem !== tile) {
                    val png = javax.imageio.ImageIO.read(java.io.File(System.getenv("RWPP_TEST_EMBLEM")))
                    val center = png.getRGB(png.width / 2, png.height / 2)
                    val actual = output[48 * 96 + 48]
                    assertEquals(center ushr 24, actual ushr 24, "Keep the original emblem alpha")
                    for (shift in listOf(0, 8, 16)) {
                        val delta = ((center ushr shift) and 255) - ((actual ushr shift) and 255)
                        assertTrue(kotlin.math.abs(delta) <= 2, "Allow only premultiplication rounding")
                    }
                    println("Emblem alpha: ${center ushr 24} -> ${actual ushr 24}")
                }
                ActionImages.clear()
                assertNull(ActionImages.request(request, visible = true))
                synchronized(engine.renderLock) {
                    ActionImages.renderPending()
                    org.lwjgl.opengl.GL11.glFinish()
                    ActionImages.renderPending()
                }
                val cached = IntArray(output.size)
                assertNotNull(ActionImages.request(request)).readPixels(cached)
                assertContentEquals(output, cached)
                building.total_frames = 2
                assertNull(action.hudIconRequest(owner).icon)
                config.iconImage = tile
                assertSame(tile, action.hudIconRequest(owner).icon)
            } finally {
                if (emblem !== tile) emblem.disposeBitmap()
            }
            assertSame(renderer, engine.graphics)
            val key = HudIconKey(JavaBitmap::class.java, "native-readback", 0, 1, 0, 0, 0,
                texture.id, texture.version, 0, 0, 4, 4, -1, 0, 0, 0, 0, 0, 0)
            val request = HudIconRequest(key, null, null, com.corrodinggames.rts.game.Team.blankPlayer, texture, null)
            ActionImages.clear()
            assertNull(ActionImages.request(request, visible = true))
            synchronized(engine.renderLock) {
                ActionImages.renderPending()
                if (org.lwjgl.opengl.GLContext.getCapabilities().OpenGL32) {
                    assertNull(ActionImages.request(request), "An in-flight image must not be published yet")
                    org.lwjgl.opengl.GL11.glFinish()
                    ActionImages.renderPending()
                }
            }
            assertNotNull(ActionImages.request(request)).readPixels(pixels)
            assertEquals(0xffe04020.toInt(), pixels[20 * 96 + 48])
            assertEquals(0xff2040e0.toInt(), pixels[76 * 96 + 48])
            assertEquals(0, org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL21.GL_PIXEL_PACK_BUFFER_BINDING))
            val cleared = synchronized(engine.renderLock) { withNativeHudCanvas { } }
            cleared.readPixels(pixels)
            assertTrue(pixels.all { it == 0 }, "Reusing the icon framebuffer must clear both color and alpha")
            val failure = assertFailsWith<IllegalStateException> {
                synchronized(engine.renderLock) { withNativeHudCanvas { error("native draw failure") } }
            }
            assertEquals("native draw failure", failure.message)
            assertSame(renderer, engine.graphics, "even a failed preview must restore the game's renderer")
            val next = synchronized(engine.renderLock) { withNativeHudCanvas { it.drawColor(0xff10c040.toInt()) } }
            val nextPixels = IntArray(96 * 96); next.readPixels(nextPixels)
            assertTrue(nextPixels.all { it == 0xff10c040.toInt() })
            texture.disposeBitmap(); texture = null
            image.readPixels(pixels)
            assertEquals(
                0xffe04020.toInt(),
                pixels[20 * 96 + 48],
                "Compose owns its pixels after native target/source release"
            )
        } finally {
            releaseNativeHudTarget()
            ActionImages.clear()
            texture?.disposeBitmap()
            singleton.set(null, previous)
            nativeFields.zip(nativeValues).forEach { (field, value) -> field.set(null, value) }
            context.destroy()
            if (oldPath == null) System.clearProperty("org.lwjgl.librarypath") else System.setProperty(
                "org.lwjgl.librarypath",
                oldPath
            )
        }
    }
}
