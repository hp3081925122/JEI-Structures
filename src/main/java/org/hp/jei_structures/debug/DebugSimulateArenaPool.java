package org.hp.jei_structures.debug;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.entity.PartEntity;
import org.hp.jei_structures.JeiStructures;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 管理模拟放置期间的区块内存快照与快速还原，通过原版 FriendlyByteBuf 序列化原地恢复，避免 PalettedContainer.copy 导致扩容句柄悬挂。
public final class DebugSimulateArenaPool {

    private final Map<ResourceKey<Level>, Map<Long, ChunkSnapshot>> snapshotsByLevel = new HashMap<>();
    private final Map<ResourceKey<Level>, Set<ChunkPos>> heldArenaChunksByLevel = new HashMap<>();

    // 为目标区块建立干净的原始快照（若尚未快照过），并先清空原有天然方块实体与结构引用。
    public void prepareAndSnapshotChunks(ServerLevel level, List<ChunkPos> chunks, boolean keepArenaTicket) {
        if (level == null || chunks == null || chunks.isEmpty()) {
            return;
        }
        Map<Long, ChunkSnapshot> levelSnapshots = snapshotsByLevel.computeIfAbsent(level.dimension(), ignored -> new HashMap<>());
        Set<ChunkPos> heldChunks = keepArenaTicket
                ? heldArenaChunksByLevel.computeIfAbsent(level.dimension(), ignored -> new HashSet<>())
                : null;
        List<ChunkPos> newlyHeld = keepArenaTicket ? new ArrayList<>() : null;
        for (ChunkPos chunkPos : chunks) {
            if (chunkPos == null) {
                continue;
            }
            if (keepArenaTicket && heldChunks.add(chunkPos)) {
                newlyHeld.add(chunkPos);
            }
            long key = chunkPos.toLong();
            if (levelSnapshots.containsKey(key)) {
                continue;
            }
            LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
            if (chunk == null) {
                continue;
            }
            // 清空试验场区块原本的天然方块实体与结构引用，避免污染后续结构采集结果。
            removeAllBlockEntitiesQuietly(chunk);
            chunk.setAllStarts(Map.of());
            chunk.setAllReferences(Map.of());
            levelSnapshots.put(key, captureSnapshot(chunk));
        }
        if (newlyHeld != null && !newlyHeld.isEmpty()) {
            DebugCaptureChunkTickets.addCaptureTickets(level, newlyHeld);
        }
    }

    // 清理包围盒附近所有非玩家实体（使用 discard 避免触发死亡掉落与死亡事件）。
    public void discardNonPlayerEntities(ServerLevel level, BoundingBox box, int inflate) {
        if (level == null || box == null) {
            return;
        }
        AABB bounds = new AABB(
                box.minX() - inflate,
                Math.max(box.minY() - inflate, level.getMinBuildHeight() - 32),
                box.minZ() - inflate,
                box.maxX() + 1.0D + inflate,
                Math.min(box.maxY() + 1.0D + inflate, level.getMaxBuildHeight() + 32),
                box.maxZ() + 1.0D + inflate
        );
        List<Entity> entities = level.getEntities((Entity) null, bounds, entity -> entity != null && !(entity instanceof Player));
        for (Entity entity : entities) {
            try {
                if (entity instanceof PartEntity<?> partEntity) {
                    Entity parent = partEntity.getParent();
                    if (parent != null && !(parent instanceof Player) && !parent.isRemoved()) {
                        parent.discard();
                    }
                }
                if (!entity.isRemoved()) {
                    entity.discard();
                }
            } catch (Exception exception) {
                JeiStructures.LOGGER.debug("Failed to discard simulated capture entity {}", entity, exception);
            }
        }
    }

    // 秒级还原被模拟放置改动过的区块：清实体、清计划刻、仅对真正发生方块写入的脏区块反序列化恢复，其余未改动区块仅清结构引用。
    public void restoreChunks(ServerLevel level, List<ChunkPos> chunks, BoundingBox box, boolean evictSnapshots) {
        restoreChunks(level, chunks, null, box, evictSnapshots);
    }

    public void restoreChunks(ServerLevel level, List<ChunkPos> chunks, LongSet dirtyChunkKeys, BoundingBox box, boolean evictSnapshots) {
        if (level == null) {
            return;
        }
        if (box != null) {
            discardNonPlayerEntities(level, box, 32);
            BoundingBox tickBox = box.inflatedBy(16);
            level.getBlockTicks().clearArea(tickBox);
            level.getFluidTicks().clearArea(tickBox);
        }
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        Map<Long, ChunkSnapshot> levelSnapshots = snapshotsByLevel.get(level.dimension());
        for (ChunkPos chunkPos : chunks) {
            if (chunkPos == null) {
                continue;
            }
            long key = chunkPos.toLong();
            boolean dirty = dirtyChunkKeys == null || dirtyChunkKeys.contains(key);
            LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
            if (chunk == null) {
                if (evictSnapshots && levelSnapshots != null) {
                    levelSnapshots.remove(key);
                }
                continue;
            }
            ChunkSnapshot snapshot = levelSnapshots != null ? levelSnapshots.get(key) : null;
            if (dirty) {
                removeAllBlockEntitiesQuietly(chunk);
                if (snapshot != null) {
                    applySnapshot(chunk, snapshot);
                } else {
                    chunk.setAllStarts(Map.of());
                    chunk.setAllReferences(Map.of());
                }
            } else {
                // 未写入方块的区块跳过区块段反序列化与重算，仅确保方块实体与结构引用干净。
                if (!chunk.getBlockEntities().isEmpty()) {
                    removeAllBlockEntitiesQuietly(chunk);
                }
                if (snapshot != null) {
                    restoreStructureMetadataOnly(chunk, snapshot);
                } else if (!chunk.getAllStarts().isEmpty() || !chunk.getAllReferences().isEmpty()) {
                    chunk.setAllStarts(Map.of());
                    chunk.setAllReferences(Map.of());
                }
            }
            if (evictSnapshots && levelSnapshots != null) {
                levelSnapshots.remove(key);
            }
            chunk.setUnsaved(false);
        }
    }

    // 释放某个维度持有的全部试验场常驻票据并清空其快照，避免内存累积。
    public void releaseDimension(ServerLevel level) {
        if (level == null) {
            return;
        }
        ResourceKey<Level> key = level.dimension();
        Set<ChunkPos> held = heldArenaChunksByLevel.remove(key);
        if (held != null && !held.isEmpty()) {
            DebugCaptureChunkTickets.removeCaptureTickets(level, new ArrayList<>(held));
        }
        snapshotsByLevel.remove(key);
    }

    // 会话结束时释放所有维度票据与快照。
    public void releaseAll(MinecraftServer server) {
        if (server != null) {
            for (Map.Entry<ResourceKey<Level>, Set<ChunkPos>> entry : new ArrayList<>(heldArenaChunksByLevel.entrySet())) {
                ServerLevel level = server.getLevel(entry.getKey());
                if (level != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    DebugCaptureChunkTickets.removeCaptureTickets(level, new ArrayList<>(entry.getValue()));
                }
            }
        }
        heldArenaChunksByLevel.clear();
        snapshotsByLevel.clear();
    }

    private static void removeAllBlockEntitiesQuietly(LevelChunk chunk) {
        if (chunk == null) {
            return;
        }
        List<BlockPos> positions = new ArrayList<>(chunk.getBlockEntities().keySet());
        for (BlockPos pos : positions) {
            try {
                chunk.removeBlockEntity(pos);
            } catch (Exception exception) {
                JeiStructures.LOGGER.debug("Failed to remove block entity at {} during arena restore", pos, exception);
            }
        }
        try {
            chunk.clearAllBlockEntities();
        } catch (Exception exception) {
            JeiStructures.LOGGER.debug("Failed to clear all block entities during arena restore", exception);
        }
    }

    private static ChunkSnapshot captureSnapshot(LevelChunk chunk) {
        LevelChunkSection[] sections = chunk.getSections();
        byte[][] serializedStates = new byte[sections.length][];
        for (int index = 0; index < sections.length; index++) {
            LevelChunkSection section = sections[index];
            if (section == null) {
                continue;
            }
            int size = Math.max(section.getStates().getSerializedSize(), 16);
            ByteBuf rawBuf = Unpooled.buffer(size);
            try {
                FriendlyByteBuf friendlyBuf = new FriendlyByteBuf(rawBuf);
                section.getStates().write(friendlyBuf);
                byte[] bytes = new byte[rawBuf.readableBytes()];
                rawBuf.readBytes(bytes);
                serializedStates[index] = bytes;
            } finally {
                rawBuf.release();
            }
        }
        Map<Heightmap.Types, long[]> copiedHeightmaps = new EnumMap<>(Heightmap.Types.class);
        for (Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copiedHeightmaps.put(entry.getKey(), entry.getValue().getRawData().clone());
            }
        }
        Map<Structure, StructureStart> copiedStarts = new HashMap<>(chunk.getAllStarts());
        Map<Structure, LongSet> copiedRefs = new HashMap<>();
        for (Map.Entry<Structure, LongSet> entry : chunk.getAllReferences().entrySet()) {
            copiedRefs.put(entry.getKey(), new LongOpenHashSet(entry.getValue()));
        }
        return new ChunkSnapshot(serializedStates, copiedHeightmaps, copiedStarts, copiedRefs);
    }

    private static void applySnapshot(LevelChunk chunk, ChunkSnapshot snapshot) {
        LevelChunkSection[] sections = chunk.getSections();
        int count = Math.min(sections.length, snapshot.serializedStates.length);
        for (int index = 0; index < count; index++) {
            byte[] savedBytes = snapshot.serializedStates[index];
            LevelChunkSection currentSection = sections[index];
            if (savedBytes != null && currentSection != null) {
                ByteBuf rawBuf = Unpooled.wrappedBuffer(savedBytes);
                try {
                    currentSection.getStates().read(new FriendlyByteBuf(rawBuf));
                    currentSection.recalcBlockCounts();
                } finally {
                    rawBuf.release();
                }
            }
        }
        for (Map.Entry<Heightmap.Types, long[]> entry : snapshot.heightmaps.entrySet()) {
            chunk.setHeightmap(entry.getKey(), entry.getValue().clone());
        }
        restoreStructureMetadataOnly(chunk, snapshot);
    }

    private static void restoreStructureMetadataOnly(LevelChunk chunk, ChunkSnapshot snapshot) {
        if (!chunk.getAllStarts().isEmpty() || !snapshot.starts.isEmpty()) {
            chunk.setAllStarts(snapshot.starts);
        }
        if (!chunk.getAllReferences().isEmpty() || !snapshot.references.isEmpty()) {
            Map<Structure, LongSet> restoredRefs = new HashMap<>();
            for (Map.Entry<Structure, LongSet> entry : snapshot.references.entrySet()) {
                restoredRefs.put(entry.getKey(), new LongOpenHashSet(entry.getValue()));
            }
            chunk.setAllReferences(restoredRefs);
        }
    }

    private record ChunkSnapshot(
            byte[][] serializedStates,
            Map<Heightmap.Types, long[]> heightmaps,
            Map<Structure, StructureStart> starts,
            Map<Structure, LongSet> references
    ) {
    }
}
