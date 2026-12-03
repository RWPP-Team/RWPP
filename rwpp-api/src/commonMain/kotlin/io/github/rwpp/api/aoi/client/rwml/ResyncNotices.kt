package io.github.rwpp.api.aoi.client.rwml

/** Reports transitions, with one notice pair per burst instead of one per component or retry. */
internal class ResyncNotices {
    private var pending = false
    private var announced = false
    private var lastStart = Long.MIN_VALUE

    fun update(waiting: Boolean, now: Long): String? {
        if (waiting == pending) return null
        pending = waiting
        if (waiting) {
            announced = lastStart == Long.MIN_VALUE || now - lastStart >= 5_000_000_000L
            if (!announced) return null
            lastStart = now
            return "veil.connection.resyncing"
        }
        if (!announced) return null
        announced = false
        return "veil.connection.resynced"
    }

    fun clear() {
        pending = false
        announced = false
        lastStart = Long.MIN_VALUE
    }
}
