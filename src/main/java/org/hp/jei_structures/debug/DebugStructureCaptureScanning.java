package org.hp.jei_structures.debug;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DebugStructureCaptureScanning {

    private DebugStructureCaptureScanning() {
    }

    public static MobSampleResult captureLivingEntities(ServerLevelContext context, BoundingBox box, Set<String> mobIds, boolean discard) {
        return captureLivingEntities(context, box, mobIds, discard, null);
    }

    public static MobSampleResult captureLivingEntities(ServerLevelContext context, BoundingBox box, Set<String> mobIds, boolean discard, java.util.function.Predicate<LivingEntity> extraFilter) {
        if (context == null || context.level() == null || box == null || mobIds == null) {
            return new MobSampleResult(0, 0, mobIds != null ? mobIds.size() : 0);
        }
        int before = mobIds.size();
        int sampled = 0;
        AABB bounds = new AABB(
                box.minX(),
                box.minY(),
                box.minZ(),
                box.maxX() + 1.0D,
                box.maxY() + 1.0D,
                box.maxZ() + 1.0D
        );
        List<LivingEntity> entities = context.level().getEntitiesOfClass(
                LivingEntity.class,
                bounds,
                entity -> entity != null
                        && entity.isAlive()
                        && !(entity instanceof ArmorStand)
                        && !StructureCaptureEntityFilter.isNaturalSpawn(entity)
                        && !context.playerPredicate().test(entity)
                        && (extraFilter == null || extraFilter.test(entity))
        );
        for (LivingEntity entity : entities) {
            sampled++;
            ResourceLocation entityId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            if (entityId != null) {
                mobIds.add(entityId.toString());
            }
            if (discard && entity.isAlive()) {
                entity.discard();
            }
        }
        int after = mobIds.size();
        return new MobSampleResult(sampled, Math.max(after - before, 0), after);
    }

    public static List<BlockPos> collectLootPositions(net.minecraft.server.level.ServerLevel level, BoundingBox box, List<ChunkPos> placeChunks) {
        if (level == null || box == null || placeChunks == null || placeChunks.isEmpty()) {
            return List.of();
        }
        List<BlockPos> positions = new ArrayList<>();
        for (ChunkPos chunkPos : placeChunks) {
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
                BlockPos pos = entry.getKey();
                if (pos != null && box.isInside(pos)) {
                    positions.add(pos.immutable());
                }
            }
        }
        return List.copyOf(positions);
    }

    public static String readLootTable(net.minecraft.nbt.CompoundTag nbt) {
        List<String> lootTables = readLootTables(nbt);
        return lootTables.isEmpty() ? "" : lootTables.getFirst();
    }

    // 兼容原版箱子/刷怪笼/试炼刷怪笼/宝库及常见模组方块实体的战利品表字段读取。
    public static List<String> readLootTables(net.minecraft.nbt.CompoundTag nbt) {
        if (nbt == null) {
            return List.of();
        }
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        addLootTableIfPresent(result, nbt, "LootTable");
        addLootTableIfPresent(result, nbt, "loot_table");
        if (nbt.contains("config", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            net.minecraft.nbt.CompoundTag config = nbt.getCompound("config");
            addLootTableIfPresent(result, config, "loot_table");
        }
        readTrialSpawnerConfigLootTables(result, nbt, "normal_config");
        readTrialSpawnerConfigLootTables(result, nbt, "ominous_config");
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    private static void readTrialSpawnerConfigLootTables(Set<String> target, net.minecraft.nbt.CompoundTag nbt, String configKey) {
        if (!nbt.contains(configKey, net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            return;
        }
        net.minecraft.nbt.CompoundTag config = nbt.getCompound(configKey);
        if (config.contains("loot_tables_to_eject", net.minecraft.nbt.Tag.TAG_LIST)) {
            net.minecraft.nbt.ListTag list = config.getList("loot_tables_to_eject", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                net.minecraft.nbt.CompoundTag entry = list.getCompound(i);
                addLootTableIfPresent(target, entry, "data");
            }
        }
        addLootTableIfPresent(target, config, "items_to_drop_when_ominous");
    }

    private static void addLootTableIfPresent(Set<String> target, net.minecraft.nbt.CompoundTag tag, String key) {
        if (tag != null && tag.contains(key, net.minecraft.nbt.Tag.TAG_STRING)) {
            String value = tag.getString(key).trim();
            if (!value.isBlank()) {
                target.add(value);
            }
        }
    }

    public record MobSampleResult(int sampledLivingCount, int newMobCount, int totalMobCount) {
    }

    public record ServerLevelContext(net.minecraft.server.level.ServerLevel level, java.util.function.Predicate<LivingEntity> playerPredicate) {
    }
}
