package org.hp.jei_structures.debug;

import com.mojang.datafixers.util.Either;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.mixin.ServerChunkCacheAccessor;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

public final class DebugCaptureChunkTickets {

    public static final TicketType<ChunkPos> CAPTURE_TICKET = TicketType.create("jei_structures_capture", Comparator.comparingLong(ChunkPos::toLong));
    private static volatile long lastHasChunkDeniedLogMillis;
    public static final TicketType<ChunkPos> PLAYER_HOLD_TICKET = TicketType.create("jei_structures_player_hold", Comparator.comparingLong(ChunkPos::toLong));
    public static final TicketType<ChunkPos> LOCATE_TICKET = TicketType.create("jei_structures_locate", Comparator.comparingLong(ChunkPos::toLong), 1200);
    private static final long LOCATE_CHUNK_POLL_MILLIS = 50L;
    private static final Map<ResourceKey<Level>, LongSet> CAPTURED_CHUNKS = new HashMap<>();
    private static final Map<ResourceKey<Level>, Long2IntOpenHashMap> CAPTURE_TICKET_COUNTS = new HashMap<>();
    private static final Map<ResourceKey<Level>, Set<Long>> FEATURE_SKIPPED_CHUNKS = new ConcurrentHashMap<>();

    private DebugCaptureChunkTickets() {
    }

    public static void addCaptureTickets(ServerLevel level, List<ChunkPos> chunks) {
        ServerChunkCache chunkSource = level.getChunkSource();
        LongSet captured = CAPTURED_CHUNKS.computeIfAbsent(level.dimension(), ignored -> new LongOpenHashSet());
        Long2IntOpenHashMap counts = CAPTURE_TICKET_COUNTS.computeIfAbsent(level.dimension(), ignored -> new Long2IntOpenHashMap());
        for (ChunkPos chunkPos : chunks) {
            if (counts.addTo(chunkPos.toLong(), 1) == 0) {
                chunkSource.addRegionTicket(CAPTURE_TICKET, chunkPos, 0, chunkPos);
            }
            captured.add(chunkPos.toLong());
        }
    }

    public static void addPlayerHoldTicket(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().addRegionTicket(PLAYER_HOLD_TICKET, chunkPos, 0, chunkPos);
    }

    public static void removePlayerHoldTicket(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().removeRegionTicket(PLAYER_HOLD_TICKET, chunkPos, 0, chunkPos);
    }

    public static void removeCaptureTickets(ServerLevel level, List<ChunkPos> chunks) {
        ServerChunkCache chunkSource = level.getChunkSource();
        Long2IntOpenHashMap counts = CAPTURE_TICKET_COUNTS.get(level.dimension());
        if (counts == null) {
            return;
        }
        for (ChunkPos chunkPos : chunks) {
            long key = chunkPos.toLong();
            int count = counts.get(key);
            if (count <= 0) {
                continue;
            }
            if (count == 1) {
                counts.remove(key);
                chunkSource.removeRegionTicket(CAPTURE_TICKET, chunkPos, 0, chunkPos);
            } else {
                counts.put(key, count - 1);
            }
        }
    }

    public static int countReadyChunks(ServerLevel level, List<ChunkPos> chunks) {
        ServerChunkCache chunkSource = level.getChunkSource();
        int ready = 0;
        for (ChunkPos chunkPos : chunks) {
            if (chunkSource.getChunkNow(chunkPos.x, chunkPos.z) != null && level.areEntitiesLoaded(chunkPos.toLong())) {
                ready++;
            }
        }
        return ready;
    }

    public static void clearCapturedChunks() {
        CAPTURED_CHUNKS.clear();
        CAPTURE_TICKET_COUNTS.clear();
    }

    // 在服务器停止/退出存档后彻底清空所有区块记录，防止同进程切换存档时误跳过新存档的区块存盘。
    public static void resetOnServerStopped() {
        CAPTURED_CHUNKS.clear();
        CAPTURE_TICKET_COUNTS.clear();
        FEATURE_SKIPPED_CHUNKS.clear();
    }

    public static boolean isCapturedChunk(ServerLevel level, ChunkPos chunkPos) {
        LongSet captured = CAPTURED_CHUNKS.get(level.dimension());
        return captured != null && captured.contains(chunkPos.toLong());
    }

    public static void markFeatureSkippedChunk(ServerLevel level, ChunkPos chunkPos) {
        FEATURE_SKIPPED_CHUNKS.computeIfAbsent(level.dimension(), ignored -> ConcurrentHashMap.newKeySet()).add(chunkPos.toLong());
    }

    public static boolean isFeatureSkippedChunk(ServerLevel level, ChunkPos chunkPos) {
        Set<Long> skipped = FEATURE_SKIPPED_CHUNKS.get(level.dimension());
        return skipped != null && skipped.contains(chunkPos.toLong());
    }

    public static void logOffThreadHasChunkDenied(int x, int z) {
        long now = System.currentTimeMillis();
        if (now - lastHasChunkDeniedLogMillis < 1000L) {
            return;
        }
        lastHasChunkDeniedLogMillis = now;
        JeiStructures.LOGGER.info("[JEI_DEBUG] off-thread hasChunk denied for unfinished chunk=[{}, {}] thread={}", x, z, Thread.currentThread().getName());
    }

    public static void logMainThreadSyncLoad(ServerChunkCache chunkSource, int x, int z, ChunkStatus status, boolean requireChunk) {
        if (!requireChunk || status != ChunkStatus.FULL || !DebugCaptureOptimizationGuard.isCaptureActive()) {
            return;
        }
        ServerLevel level = chunkSource.level;
        if (!level.getServer().isSameThread() || chunkSource.getChunkNow(x, z) != null) {
            return;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(DebugCaptureOptimizationGuard.activePlayerId());
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        StringBuilder builder = new StringBuilder();
        for (int i = 2; i < Math.min(stack.length, 22); i++) {
            builder.append("\n\tat ").append(stack[i]);
        }
        JeiStructures.LOGGER.info(
                "[JEI_DEBUG] main thread sync chunk load chunk=[{}, {}] blockTicking={} playerChunk={}{}",
                x,
                z,
                level.shouldTickBlocksAt(ChunkPos.asLong(x, z)),
                player != null ? player.chunkPosition() : "none",
                builder
        );
    }

    public static void logUnreadyChunks(ServerLevel level, List<ChunkPos> chunks, String structureId) {
        ServerChunkCache chunkSource = level.getChunkSource();
        ServerChunkCacheAccessor accessor = (ServerChunkCacheAccessor) chunkSource;
        for (ChunkPos chunkPos : chunks) {
            boolean full = chunkSource.getChunkNow(chunkPos.x, chunkPos.z) != null;
            boolean entities = level.areEntitiesLoaded(chunkPos.toLong());
            if (full && entities) {
                continue;
            }
            ChunkHolder holder = accessor.jei_structures$getVisibleChunkIfPresent(chunkPos.toLong());
            StringBuilder statuses = new StringBuilder();
            String lastStatus = "none";
            int ticketLevel = -1;
            if (holder != null) {
                ticketLevel = holder.getTicketLevel();
                ChunkStatus last = holder.getLastAvailableStatus();
                lastStatus = last != null ? last.toString() : "none";
                for (ChunkStatus status : ChunkStatus.getStatusList()) {
                    CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> future = holder.getFutureIfPresentUnchecked(status);
                    if (future == ChunkHolder.UNLOADED_CHUNK_FUTURE) {
                        continue;
                    }
                    String state;
                    if (!future.isDone()) {
                        state = "pending";
                    } else if (future.isCompletedExceptionally()) {
                        state = "exception";
                    } else {
                        Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> either = future.getNow(null);
                        state = either != null && either.left().isPresent() ? "ok" : "fail:" + (either != null ? either.right().orElse(null) : "null");
                    }
                    statuses.append(' ').append(status).append('=').append(state);
                }
            }
            JeiStructures.LOGGER.info(
                    "[JEI_DEBUG] unready chunk structure={} chunk=[{}, {}] full={} entitiesLoaded={} holder={} ticketLevel={} lastStatus={} futures:{}",
                    structureId,
                    chunkPos.x,
                    chunkPos.z,
                    full,
                    entities,
                    holder != null,
                    ticketLevel,
                    lastStatus,
                    statuses
            );
        }
    }

    public static ChunkAccess getChunkForLocate(ServerChunkCache chunkSource, int x, int z, ChunkStatus status, boolean requireChunk) {
        ServerLevel level = chunkSource.level;
        MinecraftServer server = level.getServer();
        ChunkPos chunkPos = new ChunkPos(x, z);
        int ticketLevel = ChunkLevel.byStatus(status);
        ServerChunkCacheAccessor accessor = (ServerChunkCacheAccessor) chunkSource;
        CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> future = CompletableFuture
                .supplyAsync(() -> {
                    if (requireChunk) {
                        accessor.jei_structures$getDistanceManager().addTicket(LOCATE_TICKET, chunkPos, ticketLevel, chunkPos);
                    }
                    return accessor.jei_structures$getChunkFutureMainThread(x, z, status, requireChunk);
                }, server)
                .thenCompose(Function.identity());
        if (requireChunk) {
            future.whenComplete((result, throwable) -> server.execute(() -> accessor.jei_structures$getDistanceManager().removeTicket(LOCATE_TICKET, chunkPos, ticketLevel, chunkPos)));
        }
        long jeiDebugWaitStart = System.nanoTime();
        Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> result = awaitLocateFuture(future);
        DebugLocateControl.recordChunkWait(System.nanoTime() - jeiDebugWaitStart);
        ChunkAccess chunk = result.left().orElse(null);
        if (chunk == null && requireChunk) {
            throw new IllegalStateException("Chunk not there when requested: " + result.right().orElse(null));
        }
        return chunk;
    }

    private static <T> T awaitLocateFuture(CompletableFuture<T> future) {
        while (true) {
            DebugLocateControl.checkCancelled();
            try {
                return future.get(LOCATE_CHUNK_POLL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | InterruptedException ignored) {
            } catch (ExecutionException exception) {
                Throwable cause = exception.getCause() != null ? exception.getCause() : exception;
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new IllegalStateException(cause);
            }
        }
    }
}
