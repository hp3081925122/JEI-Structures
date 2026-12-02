package org.hp.jei_structures.tracker;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.neoforge.network.PacketDistributor;
import org.hp.jei_structures.data.StructureIndexCache;
import org.hp.jei_structures.data.StructureIndexCacheLoader;
import org.hp.jei_structures.debug.DebugCaptureOptimizationGuard;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.hp.jei_structures.network.CurrentStructurePayload;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class CurrentStructureTracker {

    private static final int CHECK_INTERVAL_TICKS = 20;
    private static final Map<UUID, String> LAST_SENT_STRUCTURE = new java.util.HashMap<>();
    private static List<TrackedStructure> cachedStructures = List.of();
    private static StructureIndexCache cachedSource;
    private static int tickCounter;

    private CurrentStructureTracker() {
    }

    // 退出或切换存档时清理玩家与结构缓存引用，避免旧服务端实例常驻内存。
    public static void resetOnServerStopped() {
        LAST_SENT_STRUCTURE.clear();
        cachedStructures = List.of();
        cachedSource = null;
        tickCounter = 0;
    }

    public static void tick(MinecraftServer server) {
        if (server == null || DebugCaptureOptimizationGuard.isCaptureActive() || DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            return;
        }
        tickCounter++;
        if (tickCounter < CHECK_INTERVAL_TICKS) {
            return;
        }
        tickCounter = 0;
        List<TrackedStructure> structures = getTrackedStructures(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            updatePlayer(player, structures);
        }
        LAST_SENT_STRUCTURE.keySet().removeIf(playerId -> server.getPlayerList().getPlayer(playerId) == null);
    }

    private static List<TrackedStructure> getTrackedStructures(MinecraftServer server) {
        StructureIndexCache cache = StructureIndexCacheLoader.load();
        if (cache == cachedSource) {
            return cachedStructures;
        }
        Registry<Structure> registry = server.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        List<TrackedStructure> structures = new ArrayList<>();
        for (StructureIndexCache.StructureEntry entry : cache.structures) {
            Identifier id = Identifier.tryParse(entry.structureId);
            if (id == null) {
                continue;
            }
            Structure structure = registry.get(id).map(reference -> reference.value()).orElse(null);
            if (structure != null) {
                structures.add(new TrackedStructure(entry.structureId, structure));
            }
        }
        cachedSource = cache;
        cachedStructures = List.copyOf(structures);
        return cachedStructures;
    }

    private static void updatePlayer(ServerPlayer player, List<TrackedStructure> structures) {
        if (player == null || !(player.level() instanceof ServerLevel level)) {
            return;
        }
        String previous = LAST_SENT_STRUCTURE.getOrDefault(player.getUUID(), "");
        String current = !level.structureManager().getAllStructuresAt(player.blockPosition()).isEmpty()
                ? findCurrentStructure(level, player, structures, previous)
                : "";
        if (!current.equals(previous)) {
            LAST_SENT_STRUCTURE.put(player.getUUID(), current);
            PacketDistributor.sendToPlayer(player, new CurrentStructurePayload(current));
        }
    }

    private static String findCurrentStructure(ServerLevel level, ServerPlayer player, List<TrackedStructure> structures, String previous) {
        for (TrackedStructure tracked : structures) {
            if (tracked.structureId().equals(previous) && contains(level, player, tracked.structure())) {
                return tracked.structureId();
            }
        }
        for (TrackedStructure tracked : structures) {
            if (contains(level, player, tracked.structure())) {
                return tracked.structureId();
            }
        }
        return "";
    }

    private static boolean contains(ServerLevel level, ServerPlayer player, Structure structure) {
        var pos = player.blockPosition();
        StructureStart start = level.structureManager().getStructureWithPieceAt(pos.getX(), pos.getY(), pos.getZ(), structure);
        return start != null && start.isValid();
    }

    private record TrackedStructure(String structureId, Structure structure) {
    }
}
