package io.github.rwpp.api.aoi.client.rwml

/** Scopes native presentation suppression to historical local replay on the calling thread. */
object ReplayPresentation {
    private val suppressed = ThreadLocal<Boolean>()

    val active: Boolean
        get() = suppressed.get() == true

    fun <T> suppress(block: () -> T): T {
        val previous = suppressed.get()
        suppressed.set(true)
        try {
            return block()
        } finally {
            if (previous == null) {
                suppressed.remove()
            } else {
                suppressed.set(previous)
            }
        }
    }
}
