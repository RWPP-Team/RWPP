package io.github.rwpp.api.game.impl

/** Transport ceilings apply independently of the optional room moderation rule. */
internal class RoomCommandBudget {
    private val ordinary = Bucket(burst = 48, perSecond = 40)
    private val recovery = Bucket(burst = 12, perSecond = 8)
    private val fullRecovery = Bucket(burst = 2, perSecond = 1)
    private val operations = Bucket(burst = 28, perSecond = 20)
    private val expanded = Bucket(burst = 64, perSecond = 40)

    fun ordinary(now: Long) = ordinary.take(now)
    fun recovery(now: Long, full: Boolean) = if (full) fullRecovery.take(now) else recovery.take(now)
    fun operation(now: Long) = operations.take(now)
    fun expanded(now: Long, commands: Int) = expanded.take(now, commands)

    internal class Bucket(private val burst: Int, private val perSecond: Int) {
        private var available = burst.toDouble()
        private var last: Long? = null

        fun take(now: Long, cost: Int = 1): Boolean {
            last?.let { previous ->
                if (now > previous) {
                    available = (available + (now - previous) * (perSecond / 1_000_000_000.0)).coerceAtMost(burst.toDouble())
                }
            }
            last = now
            if (available < cost) return false
            available -= cost
            return true
        }
    }
}
