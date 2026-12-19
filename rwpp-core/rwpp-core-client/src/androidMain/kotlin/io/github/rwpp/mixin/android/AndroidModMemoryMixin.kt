/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.TeamColorMode
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadataLoader
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import com.corrodinggames.rts.gameFramework.mod.Mod
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.coil.RwppImageLoader
import io.github.rwpp.game.NativeModLoadProgress
import io.github.rwpp.game.RuntimeHeapPressure
import io.github.rwpp.graphics.ActionImages
import kim.der.relaycn.asm.api.annotation.*
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicLong

private const val LOADER = "com/corrodinggames/rts/game/units/custom/CustomUnitMetadataLoader"

/**
 * Central Android memory trim & OOM pressure guard shared by mod loading, bitmap decoding, and
 * Android ComponentCallbacks2 low-memory notifications.
 */
internal object AndroidMemoryOptimizer {
    private val lastReclaimMs = AtomicLong(0L)
    private val matchPressure = RuntimeHeapPressure()

    fun trimCaches(aggressive: Boolean) {
        runCatching { RwppImageLoader.clearMemoryCache() }
        runCatching { if (aggressive) ActionImages.clear() else ActionImages.trimTo(32) }
        runCatching { WorldGraphicsBridge.trimMemory(aggressive = aggressive) }
    }

    fun reclaimDuringMatch() {
        val now = SystemClock.uptimeMillis()
        if (!matchPressure.shouldSample(now)) return
        val runtime = Runtime.getRuntime()
        val max = runtime.maxMemory()
        val used = runtime.totalMemory() - runtime.freeMemory()
        val reclaim = matchPressure.observe(now, max, used)
        if (reclaim == RuntimeHeapPressure.Reclaim.NONE) return
        val critical = reclaim == RuntimeHeapPressure.Reclaim.CRITICAL
        trimCaches(aggressive = critical)
        if (critical) System.gc()
        Log.i("RWPP", "Match heap trim ($reclaim): used=${used shr 20} MiB, limit=${max shr 20} MiB")
    }

    /** Proactively trims RWPP caches and triggers GC when Java heap headroom gets tight during large-mod decode. */
    fun reclaimBeforeDecodeIfTight() {
        val runtime = Runtime.getRuntime()
        val max = runtime.maxMemory()
        if (max <= 0L || max == Long.MAX_VALUE) return
        val used = runtime.totalMemory() - runtime.freeMemory()
        val freeHeadroom = max - used
        val threshold = maxOf(24L * 1024L * 1024L, (max * 16L) / 100L)
        if (freeHeadroom >= threshold) return
        val now = SystemClock.uptimeMillis()
        val prev = lastReclaimMs.get()
        if (now - prev < 1_200L) return
        if (!lastReclaimMs.compareAndSet(prev, now)) return
        trimCaches(aggressive = true)
        System.gc()
    }
}

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object AndroidMatchMemoryMixin {
    @AsmInject(method = "updateAllGame(F)V", target = InjectionPoint.HEAD, require = 1, allow = 1)
    fun beforeSimulation(callback: CallbackInfo, engine: Any, delta: Float) {
        if ((engine as GameEngine).map != null) AndroidMemoryOptimizer.reclaimDuringMatch()
    }
}

@AsmMixin(LOADER)
object AndroidModMemoryMixin {
    private val oomErrors by lazy {
        CustomUnitMetadataLoader::class.java.getDeclaredField("oomErrors").apply { isAccessible = true }
    }

    @ModifyExpressionValue(
        method = "loadAllUnits()V",
        at = At(
            InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/mod/ModManager.refreshModList()Ljava/util/ArrayList;",
        ),
        require = 1,
    )
    fun trimDisabledModAssets(mods: ArrayList<*>): ArrayList<*> {
        // Free RWPP menu/HUD/HD-sprite caches before loading large mods so Android starts with peak heap headroom.
        AndroidMemoryOptimizer.trimCaches(aggressive = true)
        val disabled = mods.filterIsInstance<Mod>().filter { it.disabled }
        evictModAssets(disabled)
        System.gc()
        return mods
    }

    @AsmInject(
        method = "loadAllUnits()V",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun sweepUnreferencedModAssets() {
        // Vanilla clears PENDING_boolean_v before reload and marks every referenced texture true during load,
        // but never sweeps unreferenced entries afterwards—reclaim stale bitmaps/sounds from removed/changed mods.
        var removedImages = 0
        val imageIter = CustomUnitMetadataLoader.imageCache.entries.iterator()
        while (imageIter.hasNext()) {
            val entry = imageIter.next() as Map.Entry<*, *>
            val tex = entry.value as? BitmapOrTexture
            if (tex == null || !tex.PENDING_boolean_v || tex.isErrorImage) {
                imageIter.remove()
                removedImages++
            }
        }
        var removedSounds = 0
        val soundIter = CustomUnitMetadataLoader.soundCache.entries.iterator()
        while (soundIter.hasNext()) {
            val entry = soundIter.next() as Map.Entry<*, *>
            val sound = entry.value as? SoundHandle
            if (sound == null || !sound.g) {
                soundIter.remove()
                removedSounds++
            }
        }
        if (removedImages > 0 || removedSounds > 0) {
            Log.i("RWPP", "Swept $removedImages unreferenced mod images and $removedSounds sounds after mod load")
        }
    }

    @WrapOperation(
        method = "loadAllUnits()V",
        at = At(
            InjectionPoint.INVOKE,
            target = "$LOADER.readAllCustomUnitConfigs(Ljava/lang/String;IZLcom/corrodinggames/rts/gameFramework/mod/Mod;Ljava/lang/String;Ljava/lang/String;)V",
        ),
        ordinal = -1,
        require = 3,
    )
    fun tolerateModMemoryPressure(
        path: String, depth: Int, userContent: Boolean, mod: Mod?, root: String, template: String?,
        original: Operation<Unit>,
    ) {
        if (mod == null || mod.disabled) {
            original.call(path, depth, userContent, mod, root, template)
            return
        }
        NativeModLoadProgress.modStarted(mod.getTitle() ?: mod.name.orEmpty())
        val before = oomErrors.getInt(null)
        try {
            original.call(path, depth, userContent, mod, root, template)
        } catch (failure: Throwable) {
            val cause = (failure as? InvocationTargetException)?.targetException ?: failure
            if (cause !is OutOfMemoryError) throw failure
            skipFailedMod(mod)
            return
        }
        // Native decoders can substitute an OOM image or swallow an OOM in the INI parser.
        if (oomErrors.getInt(null) > before) skipFailedMod(mod)
    }

    private fun skipFailedMod(mod: Mod) {
        mod.disabled = true
        mod.loadFailed = true
        val pending = CustomUnitMetadata.networkSyncedCustomUnits
        synchronized(pending) {
            pending.removeAll { (it as? CustomUnitMetadata)?.mod === mod }
        }
        evictModAssets(listOf(mod))
        AndroidMemoryOptimizer.trimCaches(aggressive = true)
        System.gc()
        val title = mod.getTitle() ?: mod.name.orEmpty()
        mod.errorMessage = runCatching { readI18n("rwpp.mod.memorySkipped", title) }
            .getOrNull()?.takeIf { it != "rwpp.mod.memorySkipped" } ?: "Not enough memory to load mod: $title"
        val runtime = Runtime.getRuntime()
        Log.w("RWPP", "Disabled mod after memory exhaustion: $title, Java heap cap=${runtime.maxMemory()}")
        if (!NativeModLoadProgress.failed(title)) {
            // Persist the disabled mod when the native startup loader recovered from a failed load.
            val engine = GameEngine.getInstance()
            engine.modManager.saveSelection()
            engine.settings.save()
        }
    }

    private fun evictModAssets(mods: List<Mod>): Boolean {
        val prefixes = mods.flatMap { mod -> listOfNotNull(mod.sourceFolder, mod.sourcePathRaw) }
            .map { it.replace('\\', '/').trimEnd('/') + "/" }.toSet()
        fun fromDisabledMod(key: Any?): Boolean {
            if (prefixes.isEmpty()) return false
            val source = (key as? String)?.substringAfter(']')?.replace('\\', '/') ?: return false
            return prefixes.any(source::startsWith)
        }
        val images = CustomUnitMetadataLoader.imageCache.entries.removeAll {
            val entry = it as Map.Entry<*, *>
            (entry.value as? BitmapOrTexture)?.isErrorImage == true || fromDisabledMod(entry.key)
        }
        val sounds = CustomUnitMetadataLoader.soundCache.entries.removeAll { fromDisabledMod((it as Map.Entry<*, *>).key) }
        return images || sounds
    }
}

/**
 * Fixes a major vanilla Android Java-heap leak: BitmapOrTextureLazyColoring.colorImage() calls
 * sourceImage.ensurePixelData() (allocating int[w*h] on Java heap) and ends with a no-op
 * sourceImage.PENDING_noop_q(), never releasing sourceImage.pixelData. Disposing it immediately
 * cuts per-sprite Java heap usage in half for every lazily team-colored unit & mod sprite.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/render/BitmapOrTextureLazyColoring")
object AndroidLazyColoringLeakFixMixin {
    @WrapOperation(
        method = "colorImage(Z)V",
        at = At(
            InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/render/BitmapOrTexture.PENDING_noop_q()V",
        ),
        require = 1,
    )
    fun releaseSourcePixelDataAfterColoring(source: BitmapOrTexture, original: Operation<Unit>) {
        original.call(source)
        source.disposePixelData()
    }
}

/**
 * Forces lazy per-team variant allocation on Android instead of eagerly cloning 9 full ARGB_8888
 * copies per sprite at startup (eliminates 468+ unused vanilla copies + defeats disableModLazyLoad OOMs).
 */
@AsmMixin("com/corrodinggames/rts/game/Team")
object AndroidLazyTeamColorMixin {
    @WrapOperation(
        method = "getTeamColorVariants(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Lcom/corrodinggames/rts/game/TeamColorMode;Z)[Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
        at = At(
            InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/game/Team.createTeamColorVariantsEager(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Lcom/corrodinggames/rts/game/TeamColorMode;)[Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
        ),
        require = 1,
    )
    fun preferLazyVariantsOnAndroid(
        source: BitmapOrTexture,
        mode: TeamColorMode,
        original: Operation<Array<BitmapOrTexture>>,
    ): Array<BitmapOrTexture> {
        if (!GameEngine.isDesktopPlatform && !source.isErrorImage) {
            return Team.createTeamColorVariants(source, mode)
        }
        return original.call(source, mode)
    }
}

/**
 * Guards Android BitmapFactory.decodeStream during large-mod loading by proactively reclaiming RWPP
 * caches before heap exhaustion and retrying resettable streams once after aggressive GC on OOM.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/render/GraphicsEngineAndroid")
object AndroidBitmapDecodeOomMixin {
    @WrapOperation(
        method = "loadImageFromStream(Ljava/io/InputStream;Z)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
        at = At(
            InjectionPoint.INVOKE,
            target = "android/graphics/BitmapFactory.decodeStream(Ljava/io/InputStream;Landroid/graphics/Rect;Landroid/graphics/BitmapFactory\$Options;)Landroid/graphics/Bitmap;",
        ),
        require = 1,
    )
    fun decodeWithMemoryPressureGuard(
        stream: InputStream?,
        outPadding: Rect?,
        options: BitmapFactory.Options?,
        original: Operation<Bitmap?>,
    ): Bitmap? {
        AndroidMemoryOptimizer.reclaimBeforeDecodeIfTight()
        val canReset = stream != null && stream.markSupported()
        if (canReset) {
            runCatching { stream!!.mark(2 * 1024 * 1024) }
        }
        return try {
            original.call(stream, outPadding, options)
        } catch (oom: OutOfMemoryError) {
            AndroidMemoryOptimizer.trimCaches(aggressive = true)
            System.gc()
            if (canReset) {
                val resetOk = runCatching { stream!!.reset(); true }.getOrDefault(false)
                if (resetOk) {
                    return original.call(stream, outPadding, options)
                }
            }
            throw oom
        }
    }
}
