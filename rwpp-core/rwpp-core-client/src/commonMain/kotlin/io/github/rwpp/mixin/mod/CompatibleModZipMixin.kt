/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.mod

import io.github.rwpp.game.CompatibleModZipOpener
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipFile

private const val ZIP_FILE_READER = "com/corrodinggames/rts/gameFramework/utility/ZipFileReader"

/**
 * Routes native `.rwmod` archive opening through [CompatibleModZipOpener] so legacy non-UTF-8
 * archives and restricted zip entry names load cleanly on both JVM (JDK 17–25) and Android.
 */
@AsmMixin(ZIP_FILE_READER)
object CompatibleModZipMixin {
    @JvmStatic
    @Redirect(
        method = "<init>(Ljava/lang/String;Ljava/lang/String;)V",
        at = At(value = InjectionPoint.INVOKE, target = "java.util.zip.ZipFile.<init>(Ljava/lang/String;)V"),
        require = 1,
    )
    fun openSourceZip(path: String): ZipFile = CompatibleModZipOpener.openZipFile(path)

    @JvmStatic
    @AsmInject(
        method = "openZipFileFromStream(Ljava/io/InputStream;Ljava/nio/charset/Charset;)Ljava/util/zip/ZipFile;",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun openStreamedZip(callback: CallbackInfo, input: InputStream, charset: Charset?) {
        callback.setReturnValue(CompatibleModZipOpener.openZipFileFromStream(input, charset))
    }

    @JvmStatic
    @AsmInject(
        method = "openZipFileWithCharset(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/util/zip/ZipFile;",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun openZipWithCharset(callback: CallbackInfo, path: String, charset: Charset?) {
        callback.setReturnValue(CompatibleModZipOpener.openZipFileWithCharset(path, charset))
    }
}
