package io.github.rwpp.api.aoi.rwml

import android.os.Build
import android.os.Process

internal actual fun nativeArchiveEntry(): String? {
    val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
    val abi = abis.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") } ?: return null
    return "native/android-$abi/librwpp.so"
}
