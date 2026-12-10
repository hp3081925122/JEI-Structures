package org.hp.jei_structures.debug;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

// 采集完成后提取的不可变结构外观快照：包含完整邻接表与剔除内部遮挡后的可见表面坐标。
public record DebugStructurePreviewSnapshot(
        String structureId,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ,
        Long2ObjectOpenHashMap<BlockState> fullBlocks,
        long[] surfacePositions,
        int downsampleStep,
        @Nullable Biome centerBiome
) {
    public boolean isEmpty() {
        return surfacePositions == null || surfacePositions.length == 0 || fullBlocks == null || fullBlocks.isEmpty();
    }
}
