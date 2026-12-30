package org.hp.jei_structures.debug;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.LevelTicks;

import java.util.UUID;

public final class DebugCaptureTickFreeze {

    // 采集期服务端主循环步进节奏：正常 20TPS、轻量 5ms 等待后台线程、全速零睡眠冲刺。
    public enum TickPace {
        NORMAL,
        FAST_WAIT,
        SPRINT
    }

    private static volatile Thread frozenThread;
    private static volatile ServerLevel wakeLevel;
    private static volatile BoundingBox wakeBox;
    private static volatile LevelTicks<Block> wakeBlockTicks;
    private static volatile UUID protectedPlayerId;
    private static volatile TickPace tickPace = TickPace.NORMAL;
    private static ResourceLocation simulatedStructureId;
    private static boolean simulatedBlockChanged;
    private static boolean insideFilteredProcessBlockInfos;
    private static boolean trackingSimulatedDirtyChunks;
    private static final LongOpenHashSet SIMULATED_DIRTY_CHUNKS = new LongOpenHashSet();

    private DebugCaptureTickFreeze() {
    }

    public static void freeze(Thread serverThread) {
        frozenThread = serverThread;
    }

    public static void unfreeze() {
        exitWakeProbe();
        clearProtectedPlayer();
        tickPace = TickPace.NORMAL;
        simulatedStructureId = null;
        simulatedBlockChanged = false;
        insideFilteredProcessBlockInfos = false;
        trackingSimulatedDirtyChunks = false;
        SIMULATED_DIRTY_CHUNKS.clear();
        frozenThread = null;
    }

    public static boolean isFrozen() {
        Thread thread = frozenThread;
        return thread != null && thread.isAlive();
    }

    public static boolean isFrozenOnServerThread() {
        Thread thread = frozenThread;
        return thread != null && Thread.currentThread() == thread;
    }

    public static void setTickPace(TickPace pace) {
        tickPace = pace != null ? pace : TickPace.NORMAL;
    }

    public static TickPace getTickPaceOnServerThread() {
        return isFrozenOnServerThread() ? tickPace : TickPace.NORMAL;
    }

    // 标记当前正处于模拟结构 placeInChunk 批量写方块期间，屏蔽真实世界生成期本不执行的运行时寻路广播与 POI 写入。
    public static void setPlacingSimulatedStructure(ResourceLocation id) {
        simulatedStructureId = id;
    }

    public static boolean isPlacingSimulatedStructureOnServerThread() {
        return isFrozenOnServerThread() && simulatedStructureId != null;
    }

    public static boolean isSimulating(ResourceLocation id) {
        return isFrozenOnServerThread() && simulatedStructureId != null && simulatedStructureId.equals(id);
    }

    public static void recordSimulatedBlockChange() {
        if (isPlacingSimulatedStructureOnServerThread()) {
            simulatedBlockChanged = true;
        }
    }

    public static boolean hasSimulatedBlockChange() {
        return simulatedBlockChanged;
    }

    // 防止 StructureTemplate.processBlockInfos 前置包围盒裁切递归重入。
    public static boolean isInsideFilteredProcessBlockInfos() {
        return insideFilteredProcessBlockInfos;
    }

    public static void setInsideFilteredProcessBlockInfos(boolean inside) {
        insideFilteredProcessBlockInfos = inside;
    }

    // 开启模拟结构的脏区块追踪，仅对真正被写入过方块的区块执行快照还原。
    public static void beginSimulatedDirtyTracking() {
        SIMULATED_DIRTY_CHUNKS.clear();
        simulatedBlockChanged = false;
        trackingSimulatedDirtyChunks = true;
    }

    public static boolean isTrackingSimulatedDirtyChunksOnServerThread() {
        return trackingSimulatedDirtyChunks && isFrozenOnServerThread();
    }

    public static void markSimulatedDirtyChunk(long chunkPosLong) {
        if (trackingSimulatedDirtyChunks && isFrozenOnServerThread()) {
            SIMULATED_DIRTY_CHUNKS.add(chunkPosLong);
        }
    }

    public static LongSet consumeSimulatedDirtyChunks() {
        trackingSimulatedDirtyChunks = false;
        if (SIMULATED_DIRTY_CHUNKS.isEmpty()) {
            return LongSet.of();
        }
        LongOpenHashSet copy = new LongOpenHashSet(SIMULATED_DIRTY_CHUNKS);
        SIMULATED_DIRTY_CHUNKS.clear();
        return copy;
    }

    public static void clearSimulatedDirtyTracking() {
        trackingSimulatedDirtyChunks = false;
        SIMULATED_DIRTY_CHUNKS.clear();
    }

    // 进入模拟采集的局部唤醒窗口，仅放行目标结构包围盒内的时间、方块计划刻、方块实体与非自然实体。
    public static void enterWakeProbe(ServerLevel level, BoundingBox box) {
        wakeLevel = level;
        wakeBox = box;
        wakeBlockTicks = level != null ? level.getBlockTicks() : null;
    }

    // 退出局部唤醒窗口，恢复完全冻结。
    public static void exitWakeProbe() {
        wakeLevel = null;
        wakeBox = null;
        wakeBlockTicks = null;
    }

    // 设置受事件保护的采集玩家，允许临时切回生存模式触发敌对检测而不受到伤害。
    public static void setProtectedPlayer(UUID playerId) {
        protectedPlayerId = playerId;
    }

    public static void clearProtectedPlayer() {
        protectedPlayerId = null;
    }

    public static boolean isProtectedPlayer(Entity entity) {
        UUID id = protectedPlayerId;
        return id != null && entity instanceof Player player && id.equals(player.getUUID());
    }

    public static boolean shouldAllowTimeTick(ServerLevel level) {
        return level != null && level == wakeLevel;
    }

    public static boolean shouldAllowBlockEvents(ServerLevel level) {
        return level != null && level == wakeLevel;
    }

    public static boolean shouldAllowBlockTicks(LevelTicks<?> ticks) {
        return ticks != null && ticks == wakeBlockTicks;
    }

    public static boolean shouldAllowBlockEntityTick(Level level, BlockPos pos) {
        BoundingBox box = wakeBox;
        return level != null && level == wakeLevel && box != null && pos != null && box.isInside(pos);
    }

    public static boolean shouldCancelExplosion(Level level, Vec3 center) {
        BoundingBox box = wakeBox;
        if (level == null || level != wakeLevel || box == null || center == null) {
            return false;
        }
        return center.x >= box.minX() - 32.0D
                && center.x <= box.maxX() + 33.0D
                && center.y >= box.minY() - 32.0D
                && center.y <= box.maxY() + 33.0D
                && center.z >= box.minZ() - 32.0D
                && center.z <= box.maxZ() + 33.0D;
    }

    public static boolean isEntityFrozen(Entity entity) {
        if (!isFrozenOnServerThread()) {
            return false;
        }
        if (entity instanceof Player || hasPlayerPassenger(entity)) {
            return false;
        }
        ServerLevel targetLevel = wakeLevel;
        BoundingBox box = wakeBox;
        if (targetLevel != null && box != null && entity.level() == targetLevel && !StructureCaptureEntityFilter.isNaturalSpawn(entity)) {
            BlockPos pos = entity.blockPosition();
            if (box.isInside(pos)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasPlayerPassenger(Entity entity) {
        for (Entity passenger : entity.getIndirectPassengers()) {
            if (passenger instanceof Player) {
                return true;
            }
        }
        return false;
    }
}
