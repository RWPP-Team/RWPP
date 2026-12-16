/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.performance

import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect
import org.newdawn.slick.Font
import java.util.BitSet
import java.util.WeakHashMap

/**
 * Replaces vanilla `FontKey`'s 30-entry `String[30]` ring buffer — which thrashes with a 0% hit
 * rate whenever a map/UI displays > 30 distinct non-ASCII (e.g. Chinese) strings, calling
 * `UnicodeFont.addGlyphs` + `loadGlyphs` + HarfBuzz/FreeType shaping hundreds of times per frame —
 * with an O(length) per-FontKey loaded-codepoint `BitSet(65536)`, plus a bounded per-Font string
 * width cache for centered/right-aligned `JavaCanvas.drawText`.
 */
internal object DesktopFontPerfCache {
    private const val MAX_WIDTH_ENTRIES_PER_FONT = 4096

    private class LoadedGlyphSet {
        val bmp = BitSet(65536)
        var supplementary: HashSet<Int>? = null

        fun containsAllNonLatin1(text: String): Boolean {
            val len = text.length
            var i = 0
            while (i < len) {
                val ch = text[i]
                val code = ch.code
                if (code > 255) {
                    if (Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(text[i + 1])) {
                        val cp = Character.toCodePoint(ch, text[i + 1])
                        val extra = supplementary
                        if (extra == null || !extra.contains(cp)) return false
                        i += 2
                        continue
                    }
                    if (!bmp.get(code)) return false
                }
                i++
            }
            return true
        }

        fun recordAllNonLatin1(text: String) {
            val len = text.length
            var i = 0
            while (i < len) {
                val ch = text[i]
                val code = ch.code
                if (code > 255) {
                    if (Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(text[i + 1])) {
                        val cp = Character.toCodePoint(ch, text[i + 1])
                        val extra = supplementary ?: HashSet<Int>(16).also { supplementary = it }
                        extra.add(cp)
                        i += 2
                        continue
                    }
                    bmp.set(code)
                }
                i++
            }
        }
    }

    // Single-slot hot cache + WeakHashMap avoids lock/lookup overhead on the GL render thread.
    private val glyphSets = WeakHashMap<Any, LoadedGlyphSet>(16)
    private var lastKey: Any? = null
    private var lastGlyphSet: LoadedGlyphSet? = null

    private val widthCaches = WeakHashMap<Font, HashMap<String, Int>>(16)
    private var lastFont: Font? = null
    private var lastWidthMap: HashMap<String, Int>? = null

    private fun glyphSetFor(fontKey: Any): LoadedGlyphSet {
        if (lastKey === fontKey) {
            lastGlyphSet?.let { return it }
        }
        val set = synchronized(glyphSets) {
            glyphSets.getOrPut(fontKey) { LoadedGlyphSet() }
        }
        lastKey = fontKey
        lastGlyphSet = set
        return set
    }

    fun hasAllGlyphs(fontKey: Any, text: String?): Boolean {
        if (text == null || text.isEmpty()) return true
        return glyphSetFor(fontKey).containsAllNonLatin1(text)
    }

    fun recordGlyphs(fontKey: Any, text: String?) {
        if (text == null || text.isEmpty()) return
        glyphSetFor(fontKey).recordAllNonLatin1(text)
    }

    fun cachedTextWidth(font: Font, text: String): Int {
        val map = if (lastFont === font && lastWidthMap != null) {
            lastWidthMap!!
        } else {
            val resolved = synchronized(widthCaches) {
                widthCaches.getOrPut(font) { HashMap(256) }
            }
            lastFont = font
            lastWidthMap = resolved
            resolved
        }
        map[text]?.let { return it }
        val width = font.getWidth(text)
        if (map.size >= MAX_WIDTH_ENTRIES_PER_FONT) {
            map.clear()
        }
        map[text] = width
        return width
    }
}

@AsmMixin("com/corrodinggames/rts/java/FontKey")
object NativeFontKeyCacheMixin {
    @AsmInject(
        method = "a(Ljava/lang/String;)Z",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun checkLoadedCodepoints(callback: CallbackInfo, self: Any, text: String?) {
        callback.setReturnValue(DesktopFontPerfCache.hasAllGlyphs(self, text))
    }

    @AsmInject(
        method = "b(Ljava/lang/String;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun recordLoadedCodepoints(callback: CallbackInfo, self: Any, text: String?) {
        DesktopFontPerfCache.recordGlyphs(self, text)
        callback.cancel()
    }
}

@AsmMixin("com/corrodinggames/rts/java/JavaCanvas")
object NativeJavaCanvasFontWidthMixin {
    @Redirect(
        method = "drawText(Ljava/lang/String;FFLandroid/graphics/Paint;)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "org/newdawn/slick/Font.getWidth(Ljava/lang/String;)I",
        ),
        require = 2,
    )
    fun getCachedTextWidth(font: Font, text: String): Int =
        DesktopFontPerfCache.cachedTextWidth(font, text)
}
