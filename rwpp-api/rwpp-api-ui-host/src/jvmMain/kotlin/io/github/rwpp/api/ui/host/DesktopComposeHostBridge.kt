package io.github.rwpp.api.ui.host

interface DesktopComposeHostBridge {
    fun onFrameTick() = Unit
    fun isGameplayActive(): Boolean = false
    fun hasExternalMouseCapture(): Boolean = false
    fun isBackKeyRoutable(): Boolean = false
    fun blocksGameWorldInput(): Boolean = false
    fun allowsNativeOverlayHotkeys(): Boolean = false

    companion object {
        val NoOp = object : DesktopComposeHostBridge {}
    }
}
