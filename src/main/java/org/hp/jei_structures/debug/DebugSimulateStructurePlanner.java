package org.hp.jei_structures.debug;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.hp.jei_structures.JeiStructures;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

// 通过固定试验场锚点与纯数学群系采样快速生成 StructureStart，跳过全图结构集定位搜索。
public final class DebugSimulateStructurePlanner {

    private static final int END_ARENA_CHUNK_X = 80;
    private static final int END_ARENA_CHUNK_Z = 0;
    private static final int BIOME_SAMPLE_STEP_BLOCKS = 64;
    private static final int BIOME_SAMPLE_MAX_RING = 96;
    private static final int BIOME_SAMPLE_MAX_CANDIDATES = 8;
    private static final long BIOME_SAMPLE_TIME_BUDGET_MILLIS = 2500L;

    private static final int[][] ARENA_OFFSETS = {
            {0, 0},
            {2, 0},
            {0, 2},
            {-2, 0},
            {0, -2}
    };

    private static final int[][] FAR_ANCHOR_CHUNKS = {
            {96, 0},
            {144, 144},
            {-144, 144},
            {0, -144},
            {220, -120}
    };

    private DebugSimulateStructurePlanner() {
    }

    public enum PlanSource {
        ARENA_DIRECT,
        FAR_ANCHOR,
        BIOME_SAMPLED,
        REAL_FALLBACK
    }

    public record PlanResult(StructureStart structureStart, PlanSource source, long elapsedMillis, String failureReason) {

        public boolean isSuccess() {
            return structureStart != null && structureStart.isValid();
        }
    }

    // 计算某维度的固定试验场中心区块。
    public static ChunkPos resolveArenaCenter(ServerLevel level) {
        if (Level.END.equals(level.dimension())) {
            return new ChunkPos(END_ARENA_CHUNK_X, END_ARENA_CHUNK_Z);
        }
        BlockPos spawnPos = level.getRespawnData().pos();
        return ChunkPos.containing(spawnPos);
    }

    // 按三级策略快速规划一个有效的 StructureStart（全程纯数学计算，不加载新区块）。
    public static PlanResult planStructureStart(ServerLevel level, Identifier structureId, Structure structure, ChunkPos arenaCenter, long seedSalt) {
        long startNanos = System.nanoTime();
        if (level == null || structure == null) {
            return new PlanResult(null, null, 0L, "invalid_level_or_structure");
        }
        Holder<Structure> structureHolder = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).wrapAsHolder(structure);
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        BiomeSource biomeSource = generator.getBiomeSource();
        RandomState randomState = level.getChunkSource().randomState();
        // MC 26.3 中 Climate.Sampler 带局部缓存，按单次规划任务独立创建以保证工作线程安全。
        Climate.Sampler climateSampler = randomState.createClimateSampler(SamplerContext.builder().enableCaches().build());
        long baseSeed = level.getSeed() + seedSalt * 0x9E3779B97F4A7C15L;

        // 第 1 级：在固定试验场中心附近直接尝试生成（放宽群系谓词，复用试验场区块免地形生成）。
        for (int index = 0; index < ARENA_OFFSETS.length; index++) {
            ChunkPos candidate = new ChunkPos(arenaCenter.x() + ARENA_OFFSETS[index][0], arenaCenter.z() + ARENA_OFFSETS[index][1]);
            StructureStart start = tryGenerate(level, generator, biomeSource, climateSampler, randomState, structureHolder, structure, baseSeed + index * 31L, candidate, biome -> true);
            if (start != null && start.isValid()) {
                return new PlanResult(start, PlanSource.ARENA_DIRECT, elapsedMillis(startNanos), "");
            }
        }

        // 第 2 级 A：尝试若干远距固定锚点，避开检查离原点过近的 Boss/外岛结构限制。
        for (int index = 0; index < FAR_ANCHOR_CHUNKS.length; index++) {
            ChunkPos candidate = new ChunkPos(arenaCenter.x() + FAR_ANCHOR_CHUNKS[index][0], arenaCenter.z() + FAR_ANCHOR_CHUNKS[index][1]);
            StructureStart start = tryGenerate(level, generator, biomeSource, climateSampler, randomState, structureHolder, structure, baseSeed + (index + 17L) * 131L, candidate, biome -> true);
            if (start != null && start.isValid()) {
                return new PlanResult(start, PlanSource.FAR_ANCHOR, elapsedMillis(startNanos), "");
            }
        }

        // 第 2 级 B：纯数学螺旋采样满足该结构群系条件的坐标，覆盖依赖真实群系或地形高度的结构。
        HolderSet<Biome> allowedBiomes = structure.biomes();
        if (allowedBiomes != null && allowedBiomes.size() > 0 && hasAnyPossibleBiome(biomeSource, allowedBiomes)) {
            List<ChunkPos> biomeChunks = sampleMatchingBiomeChunks(level, biomeSource, climateSampler, arenaCenter, allowedBiomes);
            for (int index = 0; index < biomeChunks.size(); index++) {
                ChunkPos candidate = biomeChunks.get(index);
                StructureStart start = tryGenerate(level, generator, biomeSource, climateSampler, randomState, structureHolder, structure, baseSeed + index * 97L, candidate, biome -> true);
                if (start != null && start.isValid()) {
                    return new PlanResult(start, PlanSource.BIOME_SAMPLED, elapsedMillis(startNanos), "");
                }
                start = tryGenerate(level, generator, biomeSource, climateSampler, randomState, structureHolder, structure, baseSeed + (index + 31L) * 257L, candidate, allowedBiomes::contains);
                if (start != null && start.isValid()) {
                    return new PlanResult(start, PlanSource.BIOME_SAMPLED, elapsedMillis(startNanos), "");
                }
            }
        }

        return new PlanResult(null, null, elapsedMillis(startNanos), "simulated_generate_invalid");
    }

    // 在指定坐标处以新种子重随一次结构起点，用于多次 Roll 合并随机拼图变体。
    public static StructureStart rerollAtChunk(ServerLevel level, Structure structure, ChunkPos chunkPos, long seedSalt) {
        if (level == null || structure == null || chunkPos == null) {
            return null;
        }
        Holder<Structure> structureHolder = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).wrapAsHolder(structure);
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        BiomeSource biomeSource = generator.getBiomeSource();
        RandomState randomState = level.getChunkSource().randomState();
        Climate.Sampler climateSampler = randomState.createClimateSampler(SamplerContext.builder().enableCaches().build());
        long seed = level.getSeed() + seedSalt * 0x9E3779B97F4A7C15L;
        StructureStart start = tryGenerate(level, generator, biomeSource, climateSampler, randomState, structureHolder, structure, seed, chunkPos, biome -> true);
        return start != null && start.isValid() ? start : null;
    }

    private static StructureStart tryGenerate(
            ServerLevel level,
            ChunkGenerator generator,
            BiomeSource biomeSource,
            Climate.Sampler climateSampler,
            RandomState randomState,
            Holder<Structure> structureHolder,
            Structure structure,
            long seed,
            ChunkPos chunkPos,
            Predicate<Holder<Biome>> biomePredicate
    ) {
        try {
            return structure.generate(
                    structureHolder,
                    level.dimension(),
                    level.registryAccess(),
                    generator,
                    biomeSource,
                    climateSampler,
                    randomState,
                    level.getStructureTemplateManager(),
                    seed,
                    chunkPos,
                    0,
                    level,
                    biomePredicate
            );
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.debug("Simulated structure generate threw at chunk={} error={}", chunkPos, throwable.toString());
            return null;
        }
    }

    private static boolean hasAnyPossibleBiome(BiomeSource biomeSource, HolderSet<Biome> allowedBiomes) {
        for (Holder<Biome> holder : biomeSource.possibleBiomes()) {
            if (allowedBiomes.contains(holder)) {
                return true;
            }
        }
        return false;
    }

    private static List<ChunkPos> sampleMatchingBiomeChunks(
            ServerLevel level,
            BiomeSource biomeSource,
            Climate.Sampler sampler,
            ChunkPos originChunk,
            HolderSet<Biome> allowedBiomes
    ) {
        List<ChunkPos> result = new ArrayList<>();
        Set<Long> seenRegions = new HashSet<>();
        int minY = level.getMinY() + 8;
        int maxY = level.getMaxY() - 8;
        int[] sampleYs = buildSampleYs(level, minY, maxY);
        int originX = originChunk.getMiddleBlockX();
        int originZ = originChunk.getMiddleBlockZ();
        long deadline = System.currentTimeMillis() + BIOME_SAMPLE_TIME_BUDGET_MILLIS;
        BiomeResolver biomeResolver = biomeSource.createResolver(sampler);

        for (int ring = 0; ring <= BIOME_SAMPLE_MAX_RING && result.size() < BIOME_SAMPLE_MAX_CANDIDATES; ring++) {
            if (System.currentTimeMillis() > deadline) {
                break;
            }
            for (int dx = -ring; dx <= ring && result.size() < BIOME_SAMPLE_MAX_CANDIDATES; dx++) {
                for (int dz = -ring; dz <= ring && result.size() < BIOME_SAMPLE_MAX_CANDIDATES; dz++) {
                    if (ring > 0 && Math.abs(dx) != ring && Math.abs(dz) != ring) {
                        continue;
                    }
                    int blockX = originX + dx * BIOME_SAMPLE_STEP_BLOCKS;
                    int blockZ = originZ + dz * BIOME_SAMPLE_STEP_BLOCKS;
                    int qx = QuartPos.fromBlock(blockX);
                    int qz = QuartPos.fromBlock(blockZ);
                    boolean matched = false;
                    for (int y : sampleYs) {
                        Holder<Biome> biome = biomeResolver.getNoiseBiome(qx, QuartPos.fromBlock(y), qz);
                        if (allowedBiomes.contains(biome)) {
                            matched = true;
                            break;
                        }
                    }
                    if (!matched) {
                        continue;
                    }
                    // 按 4 区块区域去重，尽量挑出地形分散的候选点。
                    long regionKey = ChunkPos.pack(blockX >> 6, blockZ >> 6);
                    if (seenRegions.add(regionKey)) {
                        result.add(new ChunkPos(blockX >> 4, blockZ >> 4));
                    }
                }
            }
        }
        return result;
    }

    private static int[] buildSampleYs(ServerLevel level, int minY, int maxY) {
        if (Level.NETHER.equals(level.dimension())) {
            return new int[]{
                    Mth.clamp(64, minY, maxY),
                    Mth.clamp(36, minY, maxY),
                    Mth.clamp(96, minY, maxY)
            };
        }
        return new int[]{
                Mth.clamp(64, minY, maxY),
                Mth.clamp(-24, minY, maxY),
                Mth.clamp(112, minY, maxY)
        };
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max((System.nanoTime() - startNanos) / 1_000_000L, 0L);
    }
}
