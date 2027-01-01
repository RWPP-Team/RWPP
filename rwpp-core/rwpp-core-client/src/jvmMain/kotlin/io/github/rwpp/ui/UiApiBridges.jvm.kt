package io.github.rwpp.ui

internal actual fun requestClientTouchPauseMenu() = Unit

internal actual fun runOnPlatformRenderThread(action: () -> Unit) {
    DesktopComposeRuntime.postOnRenderThread(action)
}

internal actual fun requestExtensionIconFrame() {
    DesktopComposeRuntime.requestExtensionIconFrame()
}
