package org.hp.jei_structures.client.preview;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.hp.jei_structures.debug.DebugStructurePreviewSnapshot;
import org.jetbrains.annotations.Nullable;

// 仅供 26.x 离屏结构外观烘焙使用的轻量虚拟世界视图：提供精确邻接方块、原版方向着色、固定全亮光照与群系染色。
final class PreviewBlockGetter implements BlockAndTintGetter {

    private static final int DEFAULT_FOLIAGE_TINT = 0x79C05A;

    private final Long2ObjectOpenHashMap<BlockState> blocks;
    private final @Nullable Biome centerBiome;
    private final int minY;
    private final int height;
    private final LevelLightEngine fallbackLightEngine;

    PreviewBlockGetter(DebugStructurePreviewSnapshot snapshot) {
        this.blocks = snapshot.fullBlocks();
        this.centerBiome = snapshot.centerBiome();
        this.minY = snapshot.minY() - 16;
        this.height = Math.max(64, (snapshot.maxY() - snapshot.minY()) + 33);
        Minecraft minecraft = Minecraft.getInstance();
        this.fallbackLightEngine = minecraft.level != null ? minecraft.level.getLightEngine() : LevelLightEngine.EMPTY;
    }

    @Override
    public CardinalLighting cardinalLighting() {
        return CardinalLighting.DEFAULT;
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return fallbackLightEngine;
    }

    @Override
    public int getBrightness(LightLayer lightType, BlockPos pos) {
        return 15;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int amount) {
        return 15;
    }

    @Override
    public boolean canSeeSky(BlockPos pos) {
        return true;
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver colorResolver) {
        if (centerBiome != null && colorResolver != null) {
            try {
                return colorResolver.getColor(centerBiome, pos.getX(), pos.getZ());
            } catch (Throwable ignored) {
            }
        }
        return DEFAULT_FOLIAGE_TINT;
    }

    @Override
    public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        BlockState state = blocks.get(pos.asLong());
        return state != null ? state : Blocks.AIR.defaultBlockState();
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        BlockState state = blocks.get(pos.asLong());
        return state != null ? state.getFluidState() : Fluids.EMPTY.defaultFluidState();
    }

    @Override
    public int getHeight() {
        return height;
    }

    @Override
    public int getMinY() {
        return minY;
    }
}
