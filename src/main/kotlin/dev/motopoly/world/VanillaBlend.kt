package dev.motopoly.world

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.blending.Blender
import net.minecraft.world.level.levelgen.blending.BlendingData
import java.util.Optional

/**
 * A vanilla [Blender] that treats the chunks around a selection as already generated, so vanilla's
 * own noise step bends new terrain to meet their heights. Built through reflection into private
 * vanilla constructors: expect it to need fixing after a Minecraft update.
 */
object VanillaBlend {
    // Blending data keeps one height every four blocks along a chunk's edges, five points per side.
    private const val EDGE = 4
    private const val COLUMNS = 16
    private const val NO_VALUE = Float.MAX_VALUE

    /**
     * @param grid     current surface around the selection
     * @param isNew    whether the chunk is being generated (it intersects the selection)
     * @param minSection lowest section of the world, [sections] its section count
     */
    fun around(grid: SurfaceGrid, isNew: (cx: Int, cz: Int) -> Boolean, minSection: Int, sections: Int): Blender {
        val dataType = BlendingData::class.java
        val newData = dataType.getDeclaredConstructor(Int::class.java, Int::class.java, Optional::class.java)
            .apply { isAccessible = true }
        fun index(name: String) = dataType.getDeclaredMethod(name, Int::class.java, Int::class.java).apply { isAccessible = true }
        val inside = index("getInsideIndex")
        val outside = index("getOutsideIndex")

        val old = Long2ObjectOpenHashMap<BlendingData>()
        for (cx in (grid.originX shr 4)..((grid.originX + grid.width - 1) shr 4)) {
            for (cz in (grid.originZ shr 4)..((grid.originZ + grid.depth - 1) shr 4)) {
                if (isNew(cx, cz)) continue
                val heights = FloatArray(COLUMNS) { NO_VALUE }
                var known = false
                for (qz in 0..EDGE) {
                    for (qx in 0..EDGE) {
                        if (qx != 0 && qz != 0 && qx != EDGE && qz != EDGE) continue
                        val x = (cx shl 4) + minOf(qx * 4, 15) - grid.originX
                        val z = (cz shl 4) + minOf(qz * 4, 15) - grid.originZ
                        if (x !in 0 until grid.width || z !in 0 until grid.depth) continue
                        val method = if (qx == EDGE || qz == EDGE) outside else inside
                        heights[method.invoke(null, qx, qz) as Int] = grid.heights[z * grid.width + x].toFloat()
                        known = true
                    }
                }
                if (known) old.put(ChunkPos.pack(cx, cz), newData.newInstance(minSection, minSection + sections, Optional.of(heights)))
            }
        }
        val constructor = Blender::class.java.declaredConstructors.single { it.parameterCount == 3 }.apply { isAccessible = true }
        return constructor.newInstance(old, Long2ObjectOpenHashMap<BlendingData>(), null) as Blender
    }
}
