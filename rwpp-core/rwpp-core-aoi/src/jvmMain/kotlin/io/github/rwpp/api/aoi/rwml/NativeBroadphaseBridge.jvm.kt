package io.github.rwpp.api.aoi.rwml

internal actual fun nativeArchiveEntry(): String? {
    val arch = when (System.getProperty("os.arch").lowercase()) {
        "amd64", "x86_64" -> "x86_64"
        "arm64", "aarch64" -> "aarch64"
        else -> return null
    }
    val os = System.getProperty("os.name").lowercase()
    return when {
        os.startsWith("windows") -> "native/windows-$arch/rwpp.dll"
        os.startsWith("linux") -> "native/linux-$arch/librwpp.so"
        os.startsWith("mac") -> "native/macos-$arch/librwpp.dylib"
        else -> null
    }
}
