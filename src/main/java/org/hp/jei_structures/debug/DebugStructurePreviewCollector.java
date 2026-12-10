package org.hp.jei_structures.debug;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.hp.jei_structures.JeiStructures;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

// 采集阶段在服务端主线程顺手记录结构自身放置的方块，并完成 6 面遮挡剔除与超大型结构限额降采样。
public final class DebugStructurePreviewCollector {

    // 单结构原始写入方块上限，覆盖超大型模组城堡的同时避免异常无限占用堆内存。
    private static final int MAX_RECORDED_BLOCKS = 1_200_000;
    // 客户端离屏烘焙单帧目标可见方块上限，超出时自动按整数步长空间降采样以稳定渲染耗时。
    private static final int MAX_RENDER_SURFACE_BLOCKS = 42_000;
    // REAL_FALLBACK 扫描片段包围盒时的体素扫描上限。
    private static final int MAX_FALLBACK_SCAN_VOLUME = 1_000_000;

    private static final Set<Block> IGNORED_TECHNICAL_BLOCKS = Set.of(
            Blocks.AIR,
            Blocks.CAVE_AIR,
            Blocks.VOID_AIR,
            Blocks.STRUCTURE_VOID,
            Blocks.JIGSAW,
            Blocks.STRUCTURE_BLOCK,
            Blocks.BARRIER,
            Blocks.LIGHT
    );

    private static final Set<Block> FALLBACK_TERRAIN_BLOCKS = Set.of(
            Blocks.STONE,
            Blocks.DEEPSLATE,
            Blocks.DIRT,
            Blocks.GRASS_BLOCK,
            Blocks.PODZOL,
            Blocks.MYCELIUM,
            Blocks.COARSE_DIRT,
            Blocks.ROOTED_DIRT,
            Blocks.SAND,
            Blocks.RED_SAND,
            Blocks.GRAVEL,
            Blocks.SANDSTONE,
            Blocks.RED_SANDSTONE,
            Blocks.NETHERRACK,
            Blocks.SOUL_SAND,
            Blocks.SOUL_SOIL,
            Blocks.BASALT,
            Blocks.BLACKSTONE,
            Blocks.END_STONE,
            Blocks.BEDROCK,
            Blocks.GRANITE,
            Blocks.DIORITE,
            Blocks.ANDESITE,
            Blocks.TUFF,
            Blocks.WATER,
            Blocks.LAVA,
            Blocks.SNOW,
            Blocks.SNOW_BLOCK,
            Blocks.ICE,
            Blocks.PACKED_ICE,
            Blocks.BLUE_ICE
    );

    private static boolean recording;
    private static boolean truncated;
    private static final Long2ObjectOpenHashMap<BlockState> RECORDED_BLOCKS = new Long2ObjectOpenHashMap<>(2048);

    private DebugStructurePreviewCollector() {
    }

    public static void beginCapture() {
        RECORDED_BLOCKS.clear();
        truncated = false;
        recording = true;
    }

    public static void clear() {
        recording = false;
        truncated = false;
        RECORDED_BLOCKS.clear();
    }

    public static boolean isRecordingOnServerThread() {
        return recording && DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread();
    }

    // 拦截模拟放置期 LevelChunk.setBlockState 写入的方块：空气与技术方块移出集合，实体方块覆盖保留。
    public static void recordPlacedBlock(BlockPos pos, BlockState state) {
        if (!recording || pos == null || state == null) {
            return;
        }
        long key = pos.asLong();
        if (isIgnoredBlock(state)) {
            RECORDED_BLOCKS.remove(key);
            return;
        }
        if (RECORDED_BLOCKS.size() < MAX_RECORDED_BLOCKS || RECORDED_BLOCKS.containsKey(key)) {
            RECORDED_BLOCKS.put(key, state);
        } else {
            truncated = true;
        }
    }

    // 结束本次结构捕获并构建供客户端离屏烘焙的紧凑表面快照。
    public static @Nullable DebugStructurePreviewSnapshot finishAndBuildSnapshot(
            String structureId,
            ServerLevel level,
            @Nullable BoundingBox fallbackBox,
            @Nullable StructureStart start,
            boolean isSimulatedPlacement
    ) {
        recording = false;
        boolean wasTruncated = truncated;
        truncated = false;
        try {
            Long2ObjectOpenHashMap<BlockState> sourceBlocks;
            if (isSimulatedPlacement) {
                if (RECORDED_BLOCKS.isEmpty()) {
                    return null;
                }
                if (wasTruncated) {
                    JeiStructures.LOGGER.warn(
                            "Structure preview block capture hit limit {} for {}; preview may be partially truncated",
                            MAX_RECORDED_BLOCKS,
                            structureId
                    );
                }
                sourceBlocks = new Long2ObjectOpenHashMap<>(RECORDED_BLOCKS);
            } else {
                sourceBlocks = scanFallbackBlocks(level, start);
                if (sourceBlocks.isEmpty()) {
                    return null;
                }
            }
            return buildSnapshotFromBlocks(structureId, level, sourceBlocks, fallbackBox);
        } finally {
            RECORDED_BLOCKS.clear();
        }
    }

    private static @Nullable DebugStructurePreviewSnapshot buildSnapshotFromBlocks(
            String structureId,
            ServerLevel level,
            Long2ObjectOpenHashMap<BlockState> sourceBlocks,
            @Nullable BoundingBox fallbackBox
    ) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;

        for (Long2ObjectMap.Entry<BlockState> entry : sourceBlocks.long2ObjectEntrySet()) {
            long packed = entry.getLongKey();
            int x = BlockPos.getX(packed);
            int y = BlockPos.getY(packed);
            int z = BlockPos.getZ(packed);
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        if (minX > maxX) {
            return null;
        }

        // 先按 6 邻接实心不透明块剔除完全不可见的内部填充方块，同时保留完整邻接表确保 AO 与面剔除准确。
        LongArrayList visiblePositions = new LongArrayList(Math.min(sourceBlocks.size(), 16_384));
        for (Long2ObjectMap.Entry<BlockState> entry : sourceBlocks.long2ObjectEntrySet()) {
            long packed = entry.getLongKey();
            int x = BlockPos.getX(packed);
            int y = BlockPos.getY(packed);
            int z = BlockPos.getZ(packed);
            if (isFullyOccluded(sourceBlocks, x, y, z)) {
                continue;
            }
            visiblePositions.add(packed);
        }
        if (visiblePositions.isEmpty()) {
            return null;
        }

        // 获取结构中心群系用于草地/树叶/水体真实染色。
        BlockPos centerPos = fallbackBox != null
                ? fallbackBox.getCenter()
                : new BlockPos((minX + maxX) >> 1, (minY + maxY) >> 1, (minZ + maxZ) >> 1);
        Biome centerBiome = null;
        try {
            if (level != null) {
                centerBiome = level.getBiome(centerPos).value();
            }
        } catch (Throwable ignored) {
        }

        // 若剔除后表面方块仍超过单帧渲染预算（超大型地牢），按整数体素网格步长降采样以保证离屏烘焙秒级完成。
        if (visiblePositions.size() > MAX_RENDER_SURFACE_BLOCKS) {
            return downsampleSnapshot(structureId, sourceBlocks, visiblePositions, minX, minY, minZ, maxX, maxY, maxZ, centerBiome);
        }

        return new DebugStructurePreviewSnapshot(
                structureId,
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ,
                sourceBlocks,
                visiblePositions.toLongArray(),
                1,
                centerBiome
        );
    }

    private static DebugStructurePreviewSnapshot downsampleSnapshot(
            String structureId,
            Long2ObjectOpenHashMap<BlockState> sourceBlocks,
            LongArrayList visiblePositions,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            @Nullable Biome centerBiome
    ) {
        int step = 2;
        while (step < 8) {
            long est = visiblePositions.size() / ((long) step * step);
            if (est <= MAX_RENDER_SURFACE_BLOCKS) {
                break;
            }
            step++;
        }
        Long2ObjectOpenHashMap<BlockState> sampled = new Long2ObjectOpenHashMap<>(Math.min(visiblePositions.size() / 2, MAX_RENDER_SURFACE_BLOCKS));
        for (int i = 0; i < visiblePositions.size(); i++) {
            long packed = visiblePositions.getLong(i);
            BlockState state = sourceBlocks.get(packed);
            if (state == null) {
                continue;
            }
            int sx = Math.floorDiv(BlockPos.getX(packed) - minX, step);
            int sy = Math.floorDiv(BlockPos.getY(packed) - minY, step);
            int sz = Math.floorDiv(BlockPos.getZ(packed) - minZ, step);
            long cellKey = BlockPos.asLong(sx, sy, sz);
            // 优先保留非流体实心外观块，保证远看轮廓清晰。
            BlockState existing = sampled.get(cellKey);
            if (existing == null || (!existing.canOcclude() && state.canOcclude())) {
                sampled.put(cellKey, state);
            }
        }
        int sMinX = Integer.MAX_VALUE;
        int sMinY = Integer.MAX_VALUE;
        int sMinZ = Integer.MAX_VALUE;
        int sMaxX = Integer.MIN_VALUE;
        int sMaxY = Integer.MIN_VALUE;
        int sMaxZ = Integer.MIN_VALUE;
        LongArrayList sampledSurface = new LongArrayList(sampled.size());
        for (Long2ObjectMap.Entry<BlockState> entry : sampled.long2ObjectEntrySet()) {
            long packed = entry.getLongKey();
            int x = BlockPos.getX(packed);
            int y = BlockPos.getY(packed);
            int z = BlockPos.getZ(packed);
            if (x < sMinX) sMinX = x;
            if (y < sMinY) sMinY = y;
            if (z < sMinZ) sMinZ = z;
            if (x > sMaxX) sMaxX = x;
            if (y > sMaxY) sMaxY = y;
            if (z > sMaxZ) sMaxZ = z;
            if (!isFullyOccluded(sampled, x, y, z)) {
                sampledSurface.add(packed);
            }
        }
        return new DebugStructurePreviewSnapshot(
                structureId,
                sMinX,
                sMinY,
                sMinZ,
                sMaxX,
                sMaxY,
                sMaxZ,
                sampled,
                sampledSurface.toLongArray(),
                step,
                centerBiome
        );
    }

    private static Long2ObjectOpenHashMap<BlockState> scanFallbackBlocks(ServerLevel level, @Nullable StructureStart start) {
        Long2ObjectOpenHashMap<BlockState> blocks = new Long2ObjectOpenHashMap<>(1024);
        if (level == null || start == null || !start.isValid()) {
            return blocks;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int scanned = 0;
        for (StructurePiece piece : start.getPieces()) {
            if (piece == null) {
                continue;
            }
            BoundingBox pb = piece.getBoundingBox();
            int minY = Math.max(pb.minY(), level.getMinBuildHeight());
            int maxY = Math.min(pb.maxY(), level.getMaxBuildHeight() - 1);
            for (int x = pb.minX(); x <= pb.maxX(); x++) {
                for (int z = pb.minZ(); z <= pb.maxZ(); z++) {
                    LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                    if (chunk == null) {
                        continue;
                    }
                    for (int y = minY; y <= maxY; y++) {
                        if (++scanned > MAX_FALLBACK_SCAN_VOLUME || blocks.size() >= MAX_RECORDED_BLOCKS) {
                            return blocks;
                        }
                        cursor.set(x, y, z);
                        BlockState state = chunk.getBlockState(cursor);
                        if (isIgnoredBlock(state) || FALLBACK_TERRAIN_BLOCKS.contains(state.getBlock())) {
                            continue;
                        }
                        blocks.put(cursor.asLong(), state);
                    }
                }
            }
        }
        return blocks;
    }

    private static boolean isFullyOccluded(Long2ObjectOpenHashMap<BlockState> blocks, int x, int y, int z) {
        return isOpaqueFullCube(blocks.get(BlockPos.asLong(x + 1, y, z)))
                && isOpaqueFullCube(blocks.get(BlockPos.asLong(x - 1, y, z)))
                && isOpaqueFullCube(blocks.get(BlockPos.asLong(x, y + 1, z)))
                && isOpaqueFullCube(blocks.get(BlockPos.asLong(x, y - 1, z)))
                && isOpaqueFullCube(blocks.get(BlockPos.asLong(x, y, z + 1)))
                && isOpaqueFullCube(blocks.get(BlockPos.asLong(x, y, z - 1)));
    }

    private static boolean isOpaqueFullCube(@Nullable BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        return state.canOcclude() && state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    private static boolean isIgnoredBlock(BlockState state) {
        return state == null || state.isAir() || IGNORED_TECHNICAL_BLOCKS.contains(state.getBlock());
    }
}
