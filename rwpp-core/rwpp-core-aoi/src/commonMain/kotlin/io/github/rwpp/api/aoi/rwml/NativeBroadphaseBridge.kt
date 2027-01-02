package io.github.rwpp.api.aoi.rwml

import io.github.rwpp.api.aoi.core.FogCompressor

/** A platform chooses its backend once. No per-frame size or timing heuristics. */
@Volatile
internal var nativeStages: NativeStages? = null
    private set

internal expect fun nativeArchiveEntry(): String?

@Synchronized
internal fun initializeNativeStages(extract: (String) -> java.nio.file.Path) {
    if (nativeStages != null) return
    try {
        val entry = nativeArchiveEntry() ?: error("Unsupported processor or OS")
        val path = extract(entry).toAbsolutePath().toString()
        System.load(path)
        check(NativeBroadphaseJni.abiVersion() == 2) { "Expected RWPP batch ABI 2" }
        nativeStages = EmbeddedStages
        println("RWPP native stages ABI 2 loaded from $path")
    } catch (error: LinkageError) {
        System.err.println("RWPP native stages unavailable: $error")
    } catch (error: Exception) {
        System.err.println("RWPP native stages unavailable: $error")
    }
}

internal interface NativeStages : FogCompressor {
    fun captureFog(grid: Array<ByteArray>, width: Int, height: Int): ByteArray
    fun components(ids: LongArray, edges: LongArray): IntArray
    fun expand(
        width: Int, height: Int, start: Int, budget: Int, terrain: ByteArray, buildings: ByteArray,
        distance: IntArray, toward: IntArray, heap: IntArray, position: IntArray,
        firstCost: IntArray, history: IntArray, state: IntArray,
    ): Int
    fun project(pairs: IntArray, count: Int, corrections: IntArray, units: Int): Boolean
    fun resolve(
        bodies: List<CombatCollisionBody>,
        wrapWidth: Float,
        wrapHeight: Float,
        cellSize: Float,
        capacity: Int,
    ): Set<Pair<Long, Long>>?
}

private object EmbeddedStages : NativeStages {
    override fun compress(cells: ByteArray, offset: Int, length: Int): ByteArray? =
        NativeBroadphaseJni.compress(cells, offset, length)

    override fun captureFog(grid: Array<ByteArray>, width: Int, height: Int): ByteArray {
        val cells = ByteArray(width * height)
        for (x in 0 until width) grid[x].copyInto(cells, x * height, 0, height)
        NativeBroadphaseJni.clampFog(cells)
        return cells
    }

    override fun components(ids: LongArray, edges: LongArray): IntArray =
        NativeBroadphaseJni.components(ids, edges)

    override fun expand(
        width: Int, height: Int, start: Int, budget: Int, terrain: ByteArray, buildings: ByteArray,
        distance: IntArray, toward: IntArray, heap: IntArray, position: IntArray,
        firstCost: IntArray, history: IntArray, state: IntArray,
    ) = NativeBroadphaseJni.expand(
        width, height, start, budget, terrain, buildings, distance, toward, heap, position, firstCost, history, state,
    )

    override fun project(pairs: IntArray, count: Int, corrections: IntArray, units: Int) =
        NativeBroadphaseJni.projectPairs(pairs, count, corrections, units)

    override fun resolve(
        bodies: List<CombatCollisionBody>,
        wrapWidth: Float,
        wrapHeight: Float,
        cellSize: Float,
        capacity: Int,
    ): Set<Pair<Long, Long>>? {
        val flat = NativeBroadphaseJni.query(
            bodies, wrapWidth, wrapHeight, cellSize, capacity,
        ) ?: return null
        return buildSet(flat.size / 2) {
            var index = 0
            while (index < flat.size) {
                add(flat[index] to flat[index + 1])
                index += 2
            }
        }
    }
}
