package io.github.rwpp.api.aoi.rwml

/** Keep the JNI names and primitive layouts identical on ART and the desktop JVM. */
internal object NativeBroadphaseJni {
    @JvmStatic external fun abiVersion(): Int
    @JvmStatic external fun projectPairs(pairs: IntArray, count: Int, corrections: IntArray, units: Int): Boolean
    @JvmStatic external fun clampFog(cells: ByteArray)
    @JvmStatic external fun components(ids: LongArray, edges: LongArray): IntArray
    @JvmStatic external fun compress(cells: ByteArray, offset: Int, length: Int): ByteArray?
    @JvmStatic external fun expand(
        width: Int, height: Int, start: Int, budget: Int, terrain: ByteArray, buildings: ByteArray,
        distance: IntArray, toward: IntArray, heap: IntArray, position: IntArray,
        firstCost: IntArray, history: IntArray, state: IntArray,
    ): Int
    @JvmStatic private external fun queryBatch(
        count: Int, ids: LongArray, xs: FloatArray, ys: FloatArray, radii: FloatArray,
        layers: IntArray, sources: IntArray, interact: LongArray,
        wrapWidth: Float, wrapHeight: Float, cellSize: Float, capacity: Int,
    ): LongArray?

    private class Scratch(size: Int) {
        val ids = LongArray(size)
        val interact = LongArray(size)
        val xs = FloatArray(size)
        val ys = FloatArray(size)
        val radii = FloatArray(size)
        val layers = IntArray(size)
        val sources = IntArray(size)
    }
    private val scratch = ThreadLocal<Scratch>()

    fun query(
        bodies: List<CombatCollisionBody>, wrapWidth: Float, wrapHeight: Float, cellSize: Float, capacity: Int,
    ): LongArray? {
        val count = bodies.size
        if (count !in 1..1_048_576 || capacity !in 1..4_000_000) return null
        val old = scratch.get()
        val buffer = if (old != null && old.ids.size >= count) old else {
            Scratch(maxOf(count, (old?.ids?.size ?: 32) * 2)).also(scratch::set)
        }
        with(buffer) {
            bodies.forEachIndexed { i, body ->
                ids[i] = body.id
                xs[i] = body.x
                ys[i] = body.y
                radii[i] = body.radius
                layers[i] = body.collisionLayer
                sources[i] = if (body.canReceiveOrders) 1 else 0
                interact[i] = body.interactTargetId ?: 0L
            }
            return queryBatch(count, ids, xs, ys, radii, layers, sources, interact,
                wrapWidth, wrapHeight, cellSize, capacity)
        }
    }
}
