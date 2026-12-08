package io.github.rwpp.api.ui.coil

object CoilFallbackImages {
    @Volatile
    var missingMapBytes: (suspend () -> ByteArray)? = null
}
