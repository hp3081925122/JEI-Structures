package org.hp.jei_structures.client.preview;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.hp.jei_structures.debug.DebugStructurePreviewSnapshot;
import org.jetbrains.annotations.Nullable;

// 仅供离屏结构外观烘焙使用的轻量虚拟世界视图：提供精确邻接方块、固定全亮光照与群系染色。
@OnlyIn(Dist.CLIENT)
final class PreviewBlockGetter implements BlockAndTintGetter {

    private static final int DEFAULT_FOLIAGE_TINT = 0x79C05A;

    private final Long2ObjectOpenHashMap<BlockState> blocks;
    private final @Nullable Biome centerBiome;
    private final int minBuildHeight;
    private final int height;
    private final @Nullable LevelLightEngine fallbackLightEngine;

    PreviewBlockGetter(DebugStructurePreviewSnapshot snapshot) {
        this.blocks = snapshot.fullBlocks();
        this.centerBiome = snapshot.centerBiome();
        this.minBuildHeight = snapshot.minY() - 16;
        this.height = Math.max(64, (snapshot.maxY() - snapshot.minY()) + 33);
        Minecraft minecraft = Minecraft.getInstance();
        this.fallbackLightEngine = minecraft.level != null ? minecraft.level.getLightEngine() : null;
    }

    @Override
    public float getShade(Direction direction, boolean shade) {
        if (!shade) {
            return 1.0F;
        }
        return switch (direction) {
            case DOWN -> 0.5F;
            case UP -> 1.0F;
            case NORTH, SOUTH -> 0.8F;
            case WEST, EAST -> 0.6F;
        };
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
    public int getMinBuildHeight() {
        return minBuildHeight;
    }
}
