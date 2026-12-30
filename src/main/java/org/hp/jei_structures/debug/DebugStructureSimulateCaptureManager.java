package org.hp.jei_structures.debug;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerConfig;
import net.minecraft.world.level.block.entity.vault.VaultBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.SpawnData;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.util.random.WeightedEntry;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickContainerAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import org.hp.jei_structures.data.ItemStackSnapshotHelper;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.config.JeiStructuresConfig;
import org.hp.jei_structures.data.LootTableItemResolver;
import org.hp.jei_structures.data.StoredItemNbtReader;
import org.hp.jei_structures.data.StructureBindingPaths;
import org.hp.jei_structures.data.StructureIndexCache;
import org.hp.jei_structures.data.StructureIndexPaths;
import org.hp.jei_structures.debug.DebugSimulateStructurePlanner.PlanResult;
import org.hp.jei_structures.debug.DebugSimulateStructurePlanner.PlanSource;
import org.hp.jei_structures.debug.DebugStructureCaptureTargets.StructureTarget;
import org.hp.jei_structures.export.StructureIndexExporter;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

// 模拟结构放置与局部唤醒采集管理器：免全图定位、复用试验场区块、定向唤醒延迟刷怪 Boss。
public final class DebugStructureSimulateCaptureManager {

    private static final DateTimeFormatter RUN_ID_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final int FALLBACK_LOCATE_RADIUS = 100;
    private static final int PROBE_CLUSTER_RADIUS = 6;
    private static final int QUICK_CENTER_PROBE_TICKS = 2;
    private static final int NORMAL_TRIGGER_PROBE_TICKS = 8;
    private static final long PROGRESS_LOG_INTERVAL_MILLIS = 5_000L;
    private static final int MAX_PROBES_PER_HIGH_TRIGGER_TYPE = 6;
    private static final int MAX_PROBES_PER_NORMAL_TRIGGER_TYPE = 2;
    private static final int MIN_TICKS_BEFORE_EARLY_STOP = 4;
    private static final int EARLY_STOP_TAIL_TICKS = 2;
    private static final long PLACE_TICK_BUDGET_NANOS = 40_000_000L;

    // 已知不含刷怪/Boss唤醒逻辑的原版方块实体，探针巡游时可跳过以提速。
    private static final Set<String> PASSIVE_VANILLA_BLOCK_ENTITIES = Set.of(
            "minecraft:chest",
            "minecraft:trapped_chest",
            "minecraft:barrel",
            "minecraft:ender_chest",
            "minecraft:shulker_box",
            "minecraft:furnace",
            "minecraft:blast_furnace",
            "minecraft:smoker",
            "minecraft:hopper",
            "minecraft:dropper",
            "minecraft:dispenser",
            "minecraft:brewing_stand",
            "minecraft:sign",
            "minecraft:hanging_sign",
            "minecraft:bed",
            "minecraft:banner",
            "minecraft:lectern",
            "minecraft:chiseled_bookshelf",
            "minecraft:decorated_pot",
            "minecraft:jukebox",
            "minecraft:campfire",
            "minecraft:beehive",
            "minecraft:bell",
            "minecraft:daylight_detector",
            "minecraft:comparator",
            "minecraft:skull",
            "minecraft:enchanting_table",
            "minecraft:beacon",
            "minecraft:conduit",
            "minecraft:brushable_block",
            "minecraft:structure_block",
            "minecraft:jigsaw",
            "minecraft:mob_spawner",
            "minecraft:trial_spawner",
            "minecraft:vault",
            "minecraft:sculk_sensor",
            "minecraft:calibrated_sculk_sensor",
            "minecraft:sculk_shrieker",
            "minecraft:sculk_catalyst",
            "minecraft:piston",
            "minecraft:end_gateway",
            "minecraft:end_portal"
    );

    // 刷怪笼/机关方块中不应计入生物清单的非生物实体 ID。
    private static final Set<String> NON_MOB_SPAWNER_ENTITIES = Set.of(
            "minecraft:player",
            "minecraft:armor_stand",
            "minecraft:item_frame",
            "minecraft:glow_item_frame",
            "minecraft:painting",
            "minecraft:item",
            "minecraft:end_crystal",
            "minecraft:area_effect_cloud",
            "minecraft:minecart",
            "minecraft:chest_minecart",
            "minecraft:hopper_minecart",
            "minecraft:furnace_minecart",
            "minecraft:tnt_minecart",
            "minecraft:command_block_minecart",
            "minecraft:spawner_minecart",
            "minecraft:boat",
            "minecraft:chest_boat",
            "minecraft:falling_block",
            "minecraft:tnt",
            "minecraft:experience_orb",
            "minecraft:firework_rocket",
            "minecraft:lightning_bolt",
            "minecraft:evoker_fangs",
            "minecraft:arrow",
            "minecraft:spectral_arrow",
            "minecraft:trident",
            "minecraft:potion",
            "minecraft:snowball",
            "minecraft:egg",
            "minecraft:ender_pearl"
    );

    // 明显不含延迟刷怪逻辑的纯装饰方块路径关键词，过滤模组装饰方块触发的无意义计划刻。
    private static final List<String> PASSIVE_TICK_BLOCK_KEYWORDS = List.of(
            "pillar", "stairs", "slab", "wall", "fence", "door", "trapdoor",
            "pane", "glass", "leaves", "torch", "lantern", "lamp", "candle",
            "chain", "carpet", "banner", "button", "pressure_plate", "vine",
            "kelp", "seagrass", "coral", "water", "lava", "sand", "gravel"
    );

    private static volatile Session activeSession;

    private DebugStructureSimulateCaptureManager() {
    }

    public static synchronized DebugStructureCaptureTypes.StartResult startAll(ServerPlayer player, ResourceLocation dimensionId, boolean skipReported, String excludedNamespace, ResourceLocation excludedDimensionId) throws Exception {
        return startInternal(player, null, null, dimensionId, skipReported, excludedNamespace, excludedDimensionId);
    }

    public static synchronized DebugStructureCaptureTypes.StartResult startByNamespace(ServerPlayer player, String namespace, ResourceLocation dimensionId, boolean skipReported) throws Exception {
        return startInternal(player, null, namespace, dimensionId, skipReported, null, null);
    }

    public static synchronized DebugStructureCaptureTypes.StartResult startSingle(ServerPlayer player, ResourceLocation structureId, ResourceLocation dimensionId) throws Exception {
        return startInternal(player, structureId, null, dimensionId, false, null, null);
    }

    private static DebugStructureCaptureTypes.StartResult startInternal(
            ServerPlayer player,
            ResourceLocation singleId,
            String namespace,
            ResourceLocation dimensionId,
            boolean skipReported,
            String excludedNamespace,
            ResourceLocation excludedDimensionId
    ) throws Exception {
        if (activeSession != null) {
            return DebugStructureCaptureTypes.StartResult.busy();
        }
        MinecraftServer server = player.getServer();
        if (server == null) {
            return DebugStructureCaptureTypes.StartResult.empty();
        }
        List<StructureTarget> targets = DebugStructureCaptureTargets.buildTargets(server, singleId, namespace, dimensionId, skipReported, excludedNamespace, excludedDimensionId);
        if (targets.isEmpty()) {
            return singleId != null ? DebugStructureCaptureTypes.StartResult.missing(singleId) : DebugStructureCaptureTypes.StartResult.empty();
        }
        activeSession = new Session(player, targets);
        return DebugStructureCaptureTypes.StartResult.started(activeSession.outputRoot, targets.size());
    }

    public static synchronized DebugStructureCaptureTypes.StatusSnapshot getStatus() {
        if (activeSession == null) {
            return DebugStructureCaptureTypes.StatusSnapshot.idle();
        }
        return activeSession.createStatusSnapshot();
    }

    public static synchronized DebugStructureCaptureTypes.StopResult requestStop() {
        if (activeSession == null) {
            return DebugStructureCaptureTypes.StopResult.idle();
        }
        activeSession.stopRequested = true;
        return DebugStructureCaptureTypes.StopResult.active(activeSession.outputRoot);
    }

    // 采集主循环仅在服务端线程执行，禁止在整个 tick/收尾等待期持有类锁，避免单人服与客户端渲染线程互锁。
    public static void tick(MinecraftServer server) {
        Session session = activeSession;
        if (session == null) {
            return;
        }
        try {
            if (session.tick(server)) {
                synchronized (DebugStructureSimulateCaptureManager.class) {
                    if (activeSession == session) {
                        activeSession = null;
                    }
                }
            }
        } catch (Exception exception) {
            JeiStructures.LOGGER.error("Simulated structure capture failed while ticking", exception);
            try {
                session.fail(exception);
            } catch (Exception nested) {
                JeiStructures.LOGGER.error("Simulated structure capture failed while cleaning up", nested);
            } finally {
                synchronized (DebugStructureSimulateCaptureManager.class) {
                    if (activeSession == session) {
                        activeSession = null;
                    }
                }
            }
        }
    }

    // 仅处理服务端世界实体加入事件；客户端事件在加锁前直接返回，避免跨维切图时渲染线程竞争类锁。
    public static void recordJoinedEntity(Entity entity, Level level) {
        if (level == null || level.isClientSide()) {
            return;
        }
        Session session = activeSession;
        if (session == null) {
            return;
        }
        session.recordJoinedEntity(entity, level);
    }

    // 服务器停止时兜底清理未结束的采集会话与工作线程，避免跨存档残留全局状态。
    public static synchronized void onServerStopped() {
        Session session = activeSession;
        activeSession = null;
        if (session != null) {
            try {
                DebugStructurePreviewCollector.clear();
                StructurePreviewBakeBridge.cancelSession();
                session.cancelAsyncTasks();
                session.workerExecutor.shutdownNow();
            } catch (Exception exception) {
                JeiStructures.LOGGER.warn("Failed to shut down simulated capture worker pool on server stop", exception);
            }
        }
    }

    private enum Phase {
        START_DIMENSION("jei_structures.command.debug_capture.phase.prepare_capture"),
        PLAN_DIMENSION("jei_structures.command.debug_capture.phase.sim_plan"),
        FALLBACK_LOCATE("jei_structures.command.debug_capture.phase.locate_dimension"),
        PREPARE_ITEM("jei_structures.command.debug_capture.phase.prepare_capture"),
        LOAD_CHUNKS("jei_structures.command.debug_capture.phase.load_chunks"),
        PLACE_AND_INITIAL_SCAN("jei_structures.command.debug_capture.phase.sim_place"),
        WAKE_PROBE("jei_structures.command.debug_capture.phase.sim_wake"),
        CLEANUP_AND_WRITE("jei_structures.command.debug_capture.phase.write");

        private final String translationKey;

        Phase(String translationKey) {
            this.translationKey = translationKey;
        }
    }

    private static final class Session {
        private final MinecraftServer server;
        private final UUID playerId;
        private final ResourceKey<Level> playerLevelKey;
        private final BlockPos baseOrigin;
        private final float baseYaw;
        private final float basePitch;
        private final GameType originalGameMode;
        private final boolean playerWasInvulnerable;
        private final boolean playerWasNoGravity;
        private final Difficulty originalDifficulty;
        private final boolean switchedDifficulty;
        private final long sessionStartMillis;
        private final Path outputRoot;
        private final Path structureToMobsRoot;
        private final Path structureLootBindingsRoot;
        private final List<StructureTarget> targets;
        private final List<ResourceKey<Level>> orderedDimensions;
        private final LootTableItemResolver lootResolver;
        private final ExecutorService workerExecutor;
        private final int maxWorkers;
        private final int rollsPerStructure;
        private final int wakeProbeTicks;
        private final int maxProbePoints;
        private final boolean fallbackEnabled;
        private final DebugSimulateArenaPool arenaPool = new DebugSimulateArenaPool();

        private final List<DebugStructureCaptureExport.FailureEntryData> failures = new ArrayList<>();
        private final LinkedHashSet<String> completedStructureIds = new LinkedHashSet<>();
        private final LinkedHashSet<String> failedStructureIds = new LinkedHashSet<>();
        private final Map<PlanSource, Integer> successCountBySource = new EnumMap<>(PlanSource.class);
        private final Map<String, List<String>> wakeDiscoveredMobsByStructure = new LinkedHashMap<>();

        private final Map<UUID, AsyncTaskHandle> activePlanTasks = new LinkedHashMap<>();
        private final Map<UUID, AsyncLocateHandle> activeFallbackTasks = new LinkedHashMap<>();
        private final Deque<PlannedCapture> arenaQueue = new ArrayDeque<>();
        private final Deque<PlannedCapture> externalQueue = new ArrayDeque<>();
        private final Deque<StructureTarget> fallbackLocateQueue = new ArrayDeque<>();
        private final Set<String> chunkTimeoutRetriedIds = new HashSet<>();

        private ServerLevel playerHoldLevel;
        private ChunkPos playerHoldChunk;
        private ServerLevel previousPlayerHoldLevel;
        private ChunkPos previousPlayerHoldChunk;
        private boolean frozeTicks;
        private boolean recordingJoinedEntities;

        private Phase currentPhase = Phase.START_DIMENSION;
        private ResourceKey<Level> currentDimensionKey;
        private ServerLevel currentDimensionLevel;
        private ChunkPos currentArenaCenter;
        private List<StructureTarget> currentDimensionTargets = List.of();
        private int currentDimensionIndex = -1;
        private int nextPlanIndex;
        private int plannedCompleted;
        private int plannedSucceeded;
        private int fallbackTotal;
        private int fallbackCompleted;
        private int fallbackSucceeded;
        private int dimensionCaptureTotal;
        private int dimensionCaptureCompleted;

        private PlannedCapture currentPlanned;
        private AttemptState currentAttempt;
        private long currentStructureStartMillis;
        private long phaseStartMillis;
        private long lastPlanLogMillis;

        private long planMillis;
        private long fallbackLocateMillis;
        private long loadChunksMillis;
        private long placeAndScanMillis;
        private long wakeProbeMillis;
        private long cleanupAndWriteMillis;
        private long autoExportMillis;
        private int bakedPreviewCount;
        private boolean previewSessionFlushed;
        private Path exportedCachePath;
        private boolean autoExportSucceeded;

        private boolean stopRequested;
        private boolean stoppedEarly;
        private boolean cleanedUp;

        private Session(ServerPlayer player, List<StructureTarget> targets) throws Exception {
            this.server = player.getServer();
            this.playerId = player.getUUID();
            this.playerLevelKey = player.serverLevel().dimension();
            this.baseOrigin = player.blockPosition().immutable();
            this.baseYaw = player.getYRot();
            this.basePitch = player.getXRot();
            this.originalGameMode = player.gameMode.getGameModeForPlayer();
            this.playerWasInvulnerable = player.isInvulnerable();
            this.playerWasNoGravity = player.isNoGravity();
            this.originalDifficulty = server.getWorldData().getDifficulty();
            if (this.originalDifficulty == Difficulty.PEACEFUL && JeiStructuresConfig.simTemporaryNormalDifficulty()) {
                server.setDifficulty(Difficulty.NORMAL, true);
                this.switchedDifficulty = true;
                JeiStructures.LOGGER.info("[JEI_SIM] Temporarily switched world difficulty from PEACEFUL to NORMAL for boss spawning.");
            } else {
                this.switchedDifficulty = false;
            }
            this.sessionStartMillis = System.currentTimeMillis();
            this.targets = List.copyOf(targets);
            this.orderedDimensions = collectOrderedDimensions(this.server, this.targets);
            // 直接写入 exports 批次目录，完成后自动合并导出为最终可用的 structure_index.cache。
            this.outputRoot = StructureBindingPaths.getExportRunRoot("capture_" + createRunId());
            this.structureToMobsRoot = outputRoot.resolve("structure_to_mobs");
            this.structureLootBindingsRoot = outputRoot.resolve("structure_loot_bindings");
            Files.createDirectories(this.structureToMobsRoot);
            Files.createDirectories(this.structureLootBindingsRoot);
            Files.createDirectories(this.outputRoot);
            ServerLevel lootContextLevel = server.overworld() != null ? server.overworld() : server.getAllLevels().iterator().next();
            this.lootResolver = new LootTableItemResolver(server.getResourceManager(), server.registryAccess().registryOrThrow(Registries.ITEM), server.registryAccess(), lootContextLevel);
            this.maxWorkers = JeiStructuresConfig.captureLocateThreads();
            this.workerExecutor = createWorkerExecutor(this.maxWorkers);
            this.rollsPerStructure = JeiStructuresConfig.simRollsPerStructure();
            this.wakeProbeTicks = JeiStructuresConfig.simWakeProbeTicks();
            this.maxProbePoints = JeiStructuresConfig.simMaxProbePoints();
            this.fallbackEnabled = JeiStructuresConfig.simFallbackToRealLocate();

            player.setInvulnerable(true);
            player.setNoGravity(true);
            player.setDeltaMovement(Vec3.ZERO);
            player.fallDistance = 0.0F;
            DebugCaptureTickFreeze.setProtectedPlayer(this.playerId);
            StructurePreviewBakeBridge.beginSession();
            DebugCaptureChunkTickets.clearCapturedChunks();
            DebugCaptureOptimizationGuard.enable(this.playerId);
            DebugStructureCheckConcurrency.enable();
            DebugCaptureStallWatchdog.start(server.getRunningThread());
            if (!DebugCaptureTickFreeze.isFrozen()) {
                DebugCaptureTickFreeze.freeze(server.getRunningThread());
                this.frozeTicks = true;
            }
            DebugCaptureTickFreeze.setTickPace(DebugCaptureTickFreeze.TickPace.SPRINT);
            this.phaseStartMillis = System.currentTimeMillis();
            this.lastPlanLogMillis = this.phaseStartMillis;
            JeiStructures.LOGGER.info(
                    "[JEI_SIM] Session started: targets={}, dimensions={}, workers={}, wakeProbeTicks={}, maxProbePoints={}, rolls={}, fallback={}, output={}",
                    targets.size(),
                    orderedDimensions.size(),
                    maxWorkers,
                    wakeProbeTicks,
                    maxProbePoints,
                    rollsPerStructure,
                    fallbackEnabled,
                    outputRoot
            );
        }

        private static ExecutorService createWorkerExecutor(int threadCount) {
            AtomicInteger nextId = new AtomicInteger(1);
            ThreadFactory factory = runnable -> {
                Thread thread = new Thread(runnable, "jei-structures-sim-worker-" + nextId.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            };
            return Executors.newFixedThreadPool(threadCount, factory);
        }

        private boolean tick(MinecraftServer server) throws Exception {
            if (server == null) {
                return true;
            }
            if (stopRequested) {
                stoppedEarly = completedStructureIds.size() < targets.size();
                finish();
                return true;
            }
            pinCapturePlayerMotion();
            return switch (currentPhase) {
                case START_DIMENSION -> tickStartDimension();
                case PLAN_DIMENSION -> tickPlanDimension();
                case FALLBACK_LOCATE -> tickFallbackLocate();
                case PREPARE_ITEM -> tickPrepareItem();
                case LOAD_CHUNKS -> tickLoadChunks();
                case PLACE_AND_INITIAL_SCAN -> tickPlaceAndInitialScan();
                case WAKE_PROBE -> tickWakeProbe();
                case CLEANUP_AND_WRITE -> tickCleanupAndWrite();
            };
        }

        private boolean tickStartDimension() throws Exception {
            // 释放上一个维度的试验场区块与票据。
            if (currentDimensionLevel != null) {
                arenaPool.releaseDimension(currentDimensionLevel);
            }
            cancelAsyncTasks();
            releaseQueuedExternalTickets();
            arenaQueue.clear();
            externalQueue.clear();
            fallbackLocateQueue.clear();
            currentPlanned = null;
            currentAttempt = null;

            while (++currentDimensionIndex < orderedDimensions.size()) {
                currentDimensionKey = orderedDimensions.get(currentDimensionIndex);
                ServerLevel level = server.getLevel(currentDimensionKey);
                if (level == null) {
                    continue;
                }
                List<StructureTarget> dimTargets = collectDimensionTargets(currentDimensionKey);
                if (dimTargets.isEmpty()) {
                    continue;
                }
                currentDimensionLevel = level;
                currentArenaCenter = DebugSimulateStructurePlanner.resolveArenaCenter(level);
                currentDimensionTargets = dimTargets;
                nextPlanIndex = 0;
                plannedCompleted = 0;
                plannedSucceeded = 0;
                fallbackTotal = 0;
                fallbackCompleted = 0;
                fallbackSucceeded = 0;
                dimensionCaptureTotal = 0;
                dimensionCaptureCompleted = 0;
                JeiStructures.LOGGER.info(
                        "[JEI_SIM] Starting dimension {}/{}: {} targets={} arenaCenter={}",
                        currentDimensionIndex + 1,
                        orderedDimensions.size(),
                        currentDimensionKey.location(),
                        dimTargets.size(),
                        currentArenaCenter
                );
                sendPlayerMessage("jei_structures.command.debug_capture.progress.sim_plan_start",
                        currentDimensionKey.location(),
                        currentDimensionIndex + 1,
                        orderedDimensions.size(),
                        dimTargets.size(),
                        completedStructureIds.size(),
                        targets.size());
                enterPhase(Phase.PLAN_DIMENSION);
                return false;
            }

            currentDimensionKey = null;
            currentDimensionLevel = null;
            finish();
            return true;
        }

        private boolean tickPlanDimension() {
            submitPlanTasks();
            long now = System.currentTimeMillis();
            if (now - lastPlanLogMillis >= PROGRESS_LOG_INTERVAL_MILLIS && !activePlanTasks.isEmpty()) {
                lastPlanLogMillis = now;
                JeiStructures.LOGGER.info(
                        "[JEI_SIM] Planning dimension {}: completed={}/{} succeeded={} active={}",
                        currentDimensionKey.location(),
                        plannedCompleted,
                        currentDimensionTargets.size(),
                        plannedSucceeded,
                        activePlanTasks.size()
                );
            }
            if (plannedCompleted < currentDimensionTargets.size() || !activePlanTasks.isEmpty()) {
                return false;
            }

            JeiStructures.LOGGER.info(
                    "[JEI_SIM] Dimension {} planning finished: total={} arena={} external={} fallbackPending={}",
                    currentDimensionKey.location(),
                    currentDimensionTargets.size(),
                    arenaQueue.size(),
                    externalQueue.size(),
                    fallbackLocateQueue.size()
            );

            // 只要外部队列已有结构，立即预挂区块票据，把区块加载与后续定位/试验场采集重叠。
            prefetchExternalQueues();

            if (fallbackEnabled && !fallbackLocateQueue.isEmpty()) {
                fallbackTotal = fallbackLocateQueue.size();
                fallbackCompleted = 0;
                fallbackSucceeded = 0;
                enterPhase(Phase.FALLBACK_LOCATE);
                return false;
            }

            dimensionCaptureTotal = arenaQueue.size() + externalQueue.size();
            dimensionCaptureCompleted = 0;
            if (dimensionCaptureTotal == 0) {
                enterPhase(Phase.START_DIMENSION);
                return false;
            }
            enterPhase(Phase.PREPARE_ITEM);
            return false;
        }

        private void submitPlanTasks() {
            while (activePlanTasks.size() < maxWorkers && nextPlanIndex < currentDimensionTargets.size()) {
                StructureTarget target = currentDimensionTargets.get(nextPlanIndex++);
                String id = target.structureId().toString();
                if (completedStructureIds.contains(id) || failedStructureIds.contains(id)) {
                    plannedCompleted++;
                    continue;
                }
                UUID taskId = UUID.randomUUID();
                ServerLevel level = currentDimensionLevel;
                ChunkPos arenaCenter = currentArenaCenter;
                Future<?> future = workerExecutor.submit(() -> {
                    PlanResult result = DebugSimulateStructurePlanner.planStructureStart(level, target.structureId(), target.structure(), arenaCenter, 0L);
                    server.execute(() -> acceptPlanResult(taskId, target, level, result));
                });
                activePlanTasks.put(taskId, new AsyncTaskHandle(taskId, target, future));
            }
        }

        private void acceptPlanResult(UUID taskId, StructureTarget target, ServerLevel level, PlanResult result) {
            if (activePlanTasks.remove(taskId) == null) {
                return;
            }
            plannedCompleted++;
            String id = target.structureId().toString();
            if (completedStructureIds.contains(id) || failedStructureIds.contains(id)) {
                submitPlanTasks();
                return;
            }
            if (result != null && result.isSuccess()) {
                plannedSucceeded++;
                PlannedCapture planned = buildPlannedCapture(target, level, result.structureStart(), result.source());
                if (result.source() == PlanSource.ARENA_DIRECT) {
                    arenaQueue.addLast(planned);
                } else {
                    externalQueue.addLast(planned);
                }
            } else if (fallbackEnabled) {
                fallbackLocateQueue.addLast(target);
            }
            submitPlanTasks();
        }

        private boolean tickFallbackLocate() {
            handleFallbackTimeouts();
            submitFallbackTasks();
            if (fallbackCompleted < fallbackTotal || !activeFallbackTasks.isEmpty() || !fallbackLocateQueue.isEmpty()) {
                return false;
            }
            JeiStructures.LOGGER.info(
                    "[JEI_SIM] Dimension {} fallback locate finished: completed={}/{} succeeded={}",
                    currentDimensionKey.location(),
                    fallbackCompleted,
                    fallbackTotal,
                    fallbackSucceeded
            );
            dimensionCaptureTotal = arenaQueue.size() + externalQueue.size();
            dimensionCaptureCompleted = 0;
            if (dimensionCaptureTotal == 0) {
                enterPhase(Phase.START_DIMENSION);
                return false;
            }
            enterPhase(Phase.PREPARE_ITEM);
            return false;
        }

        private void submitFallbackTasks() {
            while (activeFallbackTasks.size() < maxWorkers && !fallbackLocateQueue.isEmpty()) {
                StructureTarget target = fallbackLocateQueue.pollFirst();
                if (target == null) {
                    continue;
                }
                String id = target.structureId().toString();
                if (completedStructureIds.contains(id) || failedStructureIds.contains(id)) {
                    fallbackCompleted++;
                    continue;
                }
                UUID requestId = UUID.randomUUID();
                ServerLevel level = currentDimensionLevel;
                BlockPos origin = currentArenaCenter.getMiddleBlockPosition(64);
                Registry<Structure> registry = server.registryAccess().registryOrThrow(Registries.STRUCTURE);
                HolderSet<Structure> holderSet = HolderSet.direct(registry.wrapAsHolder(target.structure()));
                DebugLocateControl.LocateToken token = new DebugLocateControl.LocateToken();
                AsyncLocateHandle handle = new AsyncLocateHandle(requestId, target, level, System.currentTimeMillis(), token, null);
                activeFallbackTasks.put(requestId, handle);
                Future<?> future = workerExecutor.submit(() -> {
                    if (token.isCancelled()) {
                        return;
                    }
                    Pair<BlockPos, Holder<Structure>> located = null;
                    StructureStart resolvedStart = null;
                    DebugLocateControl.begin(token);
                    try {
                        located = level.getChunkSource().getGenerator().findNearestMapStructure(level, holderSet, origin, FALLBACK_LOCATE_RADIUS, false);
                        if (located != null && located.getFirst() != null) {
                            ChunkPos cp = new ChunkPos(located.getFirst());
                            resolvedStart = token.simulatedStart(cp);
                            if (resolvedStart == null || !resolvedStart.isValid()) {
                                ChunkAccess chunk = level.getChunk(cp.x, cp.z, ChunkStatus.STRUCTURE_STARTS);
                                resolvedStart = level.structureManager().getStartForStructure(SectionPos.bottomOf(chunk), target.structure(), chunk);
                            }
                        }
                    } catch (DebugLocateControl.LocateCancelledException ignored) {
                        return;
                    } catch (RuntimeException exception) {
                        JeiStructures.LOGGER.debug("[JEI_SIM] Fallback locate error structure={}: {}", target.structureId(), exception.toString());
                    } finally {
                        DebugLocateControl.end();
                    }
                    if (token.isCancelled()) {
                        return;
                    }
                    StructureStart finalStart = resolvedStart;
                    server.execute(() -> acceptFallbackResult(requestId, target, level, finalStart));
                });
                if (activeFallbackTasks.containsKey(requestId)) {
                    activeFallbackTasks.put(requestId, handle.withFuture(future));
                }
            }
        }

        private void handleFallbackTimeouts() {
            if (activeFallbackTasks.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            long timeoutMillis = JeiStructuresConfig.captureLocateTimeoutSeconds() * 1000L;
            for (AsyncLocateHandle handle : List.copyOf(activeFallbackTasks.values())) {
                long runStart = handle.token().runStartMillis();
                if (runStart <= 0L || now - runStart < timeoutMillis) {
                    continue;
                }
                if (activeFallbackTasks.remove(handle.requestId()) == null) {
                    continue;
                }
                handle.cancel();
                fallbackCompleted++;
                JeiStructures.LOGGER.info("[JEI_SIM] Fallback locate timeout: structure={} dim={}", handle.target().structureId(), handle.level().dimension().location());
            }
        }

        private void acceptFallbackResult(UUID requestId, StructureTarget target, ServerLevel level, StructureStart start) {
            if (activeFallbackTasks.remove(requestId) == null) {
                return;
            }
            fallbackCompleted++;
            if (start != null && start.isValid()) {
                fallbackSucceeded++;
                externalQueue.addLast(buildPlannedCapture(target, level, start, PlanSource.REAL_FALLBACK));
            }
            submitFallbackTasks();
        }

        private boolean tickPrepareItem() {
            PlannedCapture next = pollNextPlanned();
            while (next != null) {
                String id = next.target().structureId().toString();
                if (completedStructureIds.contains(id) || failedStructureIds.contains(id)) {
                    releaseExternalTickets(next);
                    next = pollNextPlanned();
                    continue;
                }
                currentPlanned = next;
                currentAttempt = new AttemptState(next.target(), next.level(), next.structureStart(), next.source(), next.box(), next.placeChunks(), next.ticketChunks(), rollsPerStructure);
                currentStructureStartMillis = System.currentTimeMillis();
                ensureTickets(next);
                prefetchExternalQueues();
                // 试验场区块复用命中且全部就绪时，跳过等待阶段直接进入放置与初扫。
                int ready = DebugCaptureChunkTickets.countReadyChunks(next.level(), next.ticketChunks());
                if (ready >= next.ticketChunks().size()) {
                    enterPhase(Phase.PLACE_AND_INITIAL_SCAN);
                } else {
                    enterPhase(Phase.LOAD_CHUNKS);
                }
                return false;
            }
            enterPhase(Phase.START_DIMENSION);
            return false;
        }

        private PlannedCapture pollNextPlanned() {
            if (!arenaQueue.isEmpty()) {
                return arenaQueue.pollFirst();
            }
            return externalQueue.pollFirst();
        }

        private boolean tickLoadChunks() {
            ServerLevel level = currentAttempt.level;
            List<ChunkPos> ticketChunks = currentAttempt.ticketChunks;
            if (!currentAttempt.chunkLoadStarted) {
                currentAttempt.chunkLoadStarted = true;
                currentAttempt.chunkLoadStartMillis = System.currentTimeMillis();
            }
            int ready = DebugCaptureChunkTickets.countReadyChunks(level, ticketChunks);
            if (ready < ticketChunks.size()) {
                long elapsed = System.currentTimeMillis() - currentAttempt.chunkLoadStartMillis;
                if (elapsed < JeiStructuresConfig.captureChunkLoadTimeoutSeconds() * 1000L) {
                    return false;
                }
                String id = currentAttempt.target.structureId().toString();
                DebugCaptureChunkTickets.logUnreadyChunks(level, ticketChunks, id);
                if (chunkTimeoutRetriedIds.add(id)) {
                    if (currentPlanned.source() == PlanSource.ARENA_DIRECT) {
                        arenaQueue.addLast(currentPlanned);
                    } else {
                        externalQueue.addLast(currentPlanned);
                    }
                } else {
                    releaseExternalTickets(currentPlanned);
                    recordFailure(currentAttempt.target, "load_chunks", "chunk_load_timeout", level.dimension(), currentAttempt.activeBox.getCenter());
                    dimensionCaptureCompleted++;
                }
                currentPlanned = null;
                currentAttempt = null;
                enterPhase(Phase.PREPARE_ITEM);
                return false;
            }
            enterPhase(Phase.PLACE_AND_INITIAL_SCAN);
            return false;
        }

        private boolean tickPlaceAndInitialScan() {
            ServerLevel level = currentAttempt.level;
            StructureStart start = currentAttempt.activeStart;
            BoundingBox box = currentAttempt.activeBox;
            boolean isSimulatedPlacement = currentAttempt.source != PlanSource.REAL_FALLBACK;

            if (!currentAttempt.placementPrepared) {
                currentAttempt.placementPrepared = true;
                if (isSimulatedPlacement) {
                    boolean keepArena = currentAttempt.source == PlanSource.ARENA_DIRECT;
                    // 模拟放置允许垂直方向整柱扫描，兼容埋藏宝藏/雪屋/丛林神庙/沉船在 postProcess 期沿高度图垂向重定位的行为。
                    BoundingBox fullColumnBox = new BoundingBox(
                            box.minX(),
                            level.getMinBuildHeight(),
                            box.minZ(),
                            box.maxX(),
                            level.getMaxBuildHeight() - 1,
                            box.maxZ()
                    );
                    currentAttempt.scanBox = fullColumnBox;
                    // 先补齐世界生成期高度图（WORLD_SURFACE_WG / OCEAN_FLOOR_WG）再拍快照，后续复用试验场区块时无需重复克隆高度图。
                    ensureWorldgenHeightmaps(level, currentAttempt.ticketChunks);
                    arenaPool.prepareAndSnapshotChunks(level, currentAttempt.ticketChunks, keepArena);
                    // 记录放置前既有方块实体坐标，防止整柱扫描混入原有地下洞穴/废弃矿井容器。
                    currentAttempt.preExistingBlockEntities = collectExistingBlockEntityPositions(level, currentAttempt.placeChunks);
                    // 放置前清空整柱范围内旧实体（水平半径 24 格），避免试验场地下与边缘游荡野怪混入结果。
                    arenaPool.discardNonPlayerEntities(level, fullColumnBox, 24);
                    // 先注册 StructureStart 与区块引用，确保放置期与唤醒期的 StructureManager 查询生效。
                    registerStructureInChunks(level, currentAttempt.target.structure(), start, currentAttempt.placeChunks);
                    DebugCaptureTickFreeze.beginSimulatedDirtyTracking();
                    if (!currentAttempt.hasSuccessfulRoll && StructurePreviewBakeBridge.isPreviewBakingEnabled()) {
                        DebugStructurePreviewCollector.beginCapture();
                    }
                    currentAttempt.placeChunkCursor = 0;
                    currentAttempt.placeRandom = RandomSource.create(level.getSeed() ^ ((long) currentAttempt.currentRoll * 0x517CC1B727220A95L) ^ start.getChunkPos().toLong());
                } else {
                    currentAttempt.scanBox = box;
                    currentAttempt.preExistingBlockEntities = Set.of();
                }
            }

            // 清场后开启实体采集，分帧放置的间隙暂停，避免周边实体混入本轮结果。
            recordingJoinedEntities = true;
            // 分帧放置超大结构的多个区块，避免单 tick 阻塞过久触发专用服务端 Watchdog。
            if (isSimulatedPlacement && currentAttempt.placeChunkCursor < currentAttempt.placeChunks.size()) {
                placeStructureSlice(level, start, currentAttempt.placeChunks, currentAttempt.placeRandom);
                if (currentAttempt.placementFailure == null && currentAttempt.placeChunkCursor < currentAttempt.placeChunks.size()) {
                    recordingJoinedEntities = false;
                    return false;
                }
            }

            // 不用战利品或怪物数量判断成功，纯建筑和只生成实体的模板同样有效。
            if (isSimulatedPlacement) {
                if (currentAttempt.placementFailure == null && !DebugCaptureTickFreeze.hasSimulatedBlockChange() && !currentAttempt.placedEntity) {
                    currentAttempt.placementFailure = "no_block_change_or_entity";
                }
                if (currentAttempt.placementFailure != null) {
                    recordingJoinedEntities = false;
                    DebugStructurePreviewCollector.clear();
                    JeiStructures.LOGGER.warn("[JEI_SIM] Rejected placement: structure={} source={} roll={} reason={}",
                            currentAttempt.target.structureId(), currentAttempt.source, currentAttempt.currentRoll, currentAttempt.placementFailure);
                    enterPhase(Phase.CLEANUP_AND_WRITE);
                    return false;
                }
                currentAttempt.aggregate.mobIds.addAll(currentAttempt.placementMobs);
            }

            // 模拟放置后基于更新后的片段包围盒与新增方块实体修正有效高度框，确保玩家传送与唤醒窗口落在真实结构高度。
            if (isSimulatedPlacement) {
                box = resolvePostPlaceBoundingBox(level, start, box, currentAttempt.placeChunks, currentAttempt.preExistingBlockEntities);
                currentAttempt.activeBox = box;
            }
            // 放置完成后、唤醒探测与区块还原前，提取紧凑表面快照交给客户端离屏异步烘焙预览图。
            if (!currentAttempt.hasSuccessfulRoll && StructurePreviewBakeBridge.isPreviewBakingEnabled()) {
                DebugStructurePreviewSnapshot previewSnapshot = DebugStructurePreviewCollector.finishAndBuildSnapshot(
                        currentAttempt.target.structureId().toString(),
                        level,
                        box,
                        start,
                        isSimulatedPlacement
                );
                StructurePreviewBakeBridge.submit(previewSnapshot);
            } else {
                DebugStructurePreviewCollector.clear();
            }
            currentAttempt.hasSuccessfulRoll = true;
            BoundingBox scanBox = currentAttempt.scanBox != null ? currentAttempt.scanBox : box;

            // 传送玩家至结构中心附近，确保后续区块实体与玩家邻近判定有效。
            BlockPos centerPos = resolveSafePos(level, box.getCenter());
            teleportPlayerTo(level, centerPos);

            // 初次扫描：读取容器战利品表、存储物品、刷怪笼 NBT 实体以及放置期直接刷出的活体。
            currentAttempt.scannedBlockEntities.clear();
            scanBlockEntities(level, scanBox, currentAttempt.placeChunks, currentAttempt.preExistingBlockEntities, currentAttempt.scannedBlockEntities, false, currentAttempt.aggregate);
            captureAttemptLivingEntities(level, scanBox, isSimulatedPlacement ? 8 : 0);
            currentAttempt.mobsBeforeWake = new HashSet<>(currentAttempt.aggregate.mobIds);

            // 构建智能唤醒探针点列表（按 6 格聚类覆盖自定义方块实体、计划刻方块与特殊触发实体）。
            List<ProbePoint> probePoints = collectProbePoints(level, scanBox, currentAttempt.placeChunks, currentAttempt.preExistingBlockEntities);
            currentAttempt.probePoints = probePoints;
            currentAttempt.hadActiveTriggers = probePoints.stream().anyMatch(ProbePoint::isActiveTrigger);
            currentAttempt.probeIndex = 0;
            currentAttempt.probeTicksRemaining = 0;
            currentAttempt.activeProbePoint = null;
            currentAttempt.probeElapsedTicks = 0;
            currentAttempt.probeEarlyStopTriggered = false;

            if (wakeProbeTicks > 0 && !probePoints.isEmpty()) {
                beginWakeProbeWindow(level, isSimulatedPlacement ? scanBox : box);
                enterPhase(Phase.WAKE_PROBE);
                return false;
            }
            enterPhase(Phase.CLEANUP_AND_WRITE);
            return false;
        }

        private boolean tickWakeProbe() {
            ServerLevel level = currentAttempt.level;
            BoundingBox scanBox = currentAttempt.scanBox != null ? currentAttempt.scanBox : currentAttempt.activeBox;
            boolean isSimulatedPlacement = currentAttempt.source != PlanSource.REAL_FALLBACK;

            // 先检查当前探针点是否推进完毕。
            if (currentAttempt.probeTicksRemaining <= 0) {
                if (currentAttempt.probeIndex >= currentAttempt.probePoints.size()) {
                    endWakeProbeWindow();
                    // 唤醒后增量补扫战利品与生物，跳过未变动的原版静态方块实体，捕获延迟机关刷出的新宝箱与 Boss。
                    scanBlockEntities(level, scanBox, currentAttempt.placeChunks, currentAttempt.preExistingBlockEntities, currentAttempt.scannedBlockEntities, true, currentAttempt.aggregate);
                    captureAttemptLivingEntities(level, scanBox, isSimulatedPlacement ? 16 : 0);
                    recordWakeDiscoveries();
                    enterPhase(Phase.CLEANUP_AND_WRITE);
                    return false;
                }
                ProbePoint point = currentAttempt.probePoints.get(currentAttempt.probeIndex++);
                currentAttempt.activeProbePoint = point;
                currentAttempt.probeElapsedTicks = 0;
                currentAttempt.probeEarlyStopTriggered = false;
                BlockPos standPos = resolveSafePos(level, point.pos().above());
                teleportPlayerIfFar(level, standPos, 9);
                maintainProbePlayerVitals();
                if (point.isHighPriority()) {
                    currentAttempt.probeTicksRemaining = wakeProbeTicks;
                } else if (point.isActiveTrigger()) {
                    currentAttempt.probeTicksRemaining = Math.min(NORMAL_TRIGGER_PROBE_TICKS, wakeProbeTicks);
                } else {
                    currentAttempt.probeTicksRemaining = Math.min(QUICK_CENTER_PROBE_TICKS, wakeProbeTicks);
                }
                return false;
            }

            maintainProbePlayerVitals();
            // 每 tick 同步抓取当前结构范围内新出现的非自然活体生物。
            captureAttemptLivingEntities(level, scanBox, isSimulatedPlacement ? 16 : 0);
            currentAttempt.probeTicksRemaining--;
            currentAttempt.probeElapsedTicks++;
            // 普适早停：若源刷怪方块实体或计划刻方块在触发后已自毁消失，多留 2 tick 确认收尾即可切换下一点。
            ProbePoint activePoint = currentAttempt.activeProbePoint;
            if (activePoint != null
                    && activePoint.isActiveTrigger()
                    && !currentAttempt.probeEarlyStopTriggered
                    && currentAttempt.probeElapsedTicks >= MIN_TICKS_BEFORE_EARLY_STOP
                    && currentAttempt.probeTicksRemaining > EARLY_STOP_TAIL_TICKS) {
                boolean triggerConsumed = (activePoint.fromBlockEntity() && level.getBlockEntity(activePoint.pos()) == null)
                        || (activePoint.fromScheduledTick() && level.getBlockState(activePoint.pos()).isAir());
                if (triggerConsumed) {
                    currentAttempt.probeEarlyStopTriggered = true;
                    currentAttempt.probeTicksRemaining = EARLY_STOP_TAIL_TICKS;
                }
            }
            return false;
        }

        private boolean tickCleanupAndWrite() throws Exception {
            recordingJoinedEntities = false;
            endWakeProbeWindow();
            ServerLevel level = currentAttempt.level;
            boolean isSimulatedPlacement = currentAttempt.source != PlanSource.REAL_FALLBACK;
            boolean evictSnapshots = currentAttempt.source != PlanSource.ARENA_DIRECT;

            if (isSimulatedPlacement) {
                BoundingBox cleanupBox = currentAttempt.scanBox != null ? currentAttempt.scanBox : currentAttempt.activeBox;
                LongSet dirtyChunks = DebugCaptureTickFreeze.consumeSimulatedDirtyChunks();
                arenaPool.restoreChunks(level, currentAttempt.ticketChunks, dirtyChunks, cleanupBox, evictSnapshots);
            } else {
                DebugCaptureTickFreeze.clearSimulatedDirtyTracking();
            }

            // 如果配置了多轮 Roll 且属于试验场模拟，则用新种子再模拟一次合并去重。
            if (currentAttempt.source == PlanSource.ARENA_DIRECT && currentAttempt.currentRoll < currentAttempt.totalRolls) {
                int nextRoll = currentAttempt.currentRoll + 1;
                StructureStart rerolled = DebugSimulateStructurePlanner.rerollAtChunk(level, currentAttempt.target.structure(), currentAttempt.activeStart.getChunkPos(), nextRoll);
                if (rerolled != null && rerolled.isValid()) {
                    BoundingBox nextBox = rerolled.getBoundingBox();
                    List<ChunkPos> nextPlaceChunks = DebugStructureCaptureWorld.collectStructureChunkCoverage(rerolled, nextBox).chunks();
                    List<ChunkPos> nextTicketChunks = expandTicketChunks(nextPlaceChunks, rerolled.getChunkPos());
                    currentAttempt.prepareNextRoll(nextRoll, rerolled, nextBox, nextPlaceChunks, nextTicketChunks);
                    DebugCaptureChunkTickets.addCaptureTickets(level, nextTicketChunks);
                    enterPhase(Phase.LOAD_CHUNKS);
                    return false;
                }
            }

            // 释放非试验场结构的区块票据。
            if (currentAttempt.source != PlanSource.ARENA_DIRECT) {
                releaseExternalTickets(currentPlanned);
            }

            // 所有轮次均失败时只写失败清单。区块和票据仍经过上面的统一恢复流程。
            if (!currentAttempt.hasSuccessfulRoll) {
                recordFailure(currentAttempt.target, "sim_place", currentAttempt.placementFailure, level.dimension(), currentAttempt.activeBox.getCenter());
                dimensionCaptureCompleted++;
                currentPlanned = null;
                currentAttempt = null;
                enterPhase(Phase.PREPARE_ITEM);
                return false;
            }

            // 写出与 debug_capture_quick 完全兼容的结构数据文件。
            writeCurrentStructureFiles();
            completedStructureIds.add(currentAttempt.target.structureId().toString());
            successCountBySource.merge(currentAttempt.source, 1, Integer::sum);
            dimensionCaptureCompleted++;

            long elapsedMs = System.currentTimeMillis() - currentStructureStartMillis;
            JeiStructures.LOGGER.info(
                    "[JEI_SIM] Captured structure={} dim={} source={} progress={}/{} dimProgress={}/{} mobs={} lootBlocks={} wakeNewMobs={} elapsedMs={}",
                    currentAttempt.target.structureId(),
                    level.dimension().location(),
                    currentAttempt.source,
                    completedStructureIds.size(),
                    targets.size(),
                    dimensionCaptureCompleted,
                    dimensionCaptureTotal,
                    currentAttempt.aggregate.mobIds.size(),
                    currentAttempt.aggregate.lootBindings.size(),
                    currentAttempt.wakeNewlyDiscovered.size(),
                    elapsedMs
            );

            if (completedStructureIds.size() % 20 == 0 || completedStructureIds.size() == targets.size()) {
                sendPlayerMessage("jei_structures.command.debug_capture.progress.sim_progress",
                        completedStructureIds.size(),
                        targets.size(),
                        currentDimensionKey.location(),
                        dimensionCaptureCompleted,
                        dimensionCaptureTotal);
            }

            currentPlanned = null;
            currentAttempt = null;
            enterPhase(Phase.PREPARE_ITEM);
            return false;
        }

        private void registerStructureInChunks(ServerLevel level, Structure structure, StructureStart start, List<ChunkPos> placeChunks) {
            ChunkPos startPos = start.getChunkPos();
            LevelChunk startChunk = level.getChunkSource().getChunkNow(startPos.x, startPos.z);
            if (startChunk != null) {
                startChunk.setStartForStructure(structure, start);
                startChunk.addReferenceForStructure(structure, startPos.toLong());
            }
            long startLong = startPos.toLong();
            for (ChunkPos chunkPos : placeChunks) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
                if (chunk != null) {
                    chunk.addReferenceForStructure(structure, startLong);
                }
            }
        }

        // 从已加载区块的运行期高度图补齐缺失的世界生成期高度图（WORLD_SURFACE_WG / OCEAN_FLOOR_WG），避免已就绪的试验场区块每轮重复克隆数组。
        private static void ensureWorldgenHeightmaps(ServerLevel level, List<ChunkPos> chunks) {
            if (level == null || chunks == null || chunks.isEmpty()) {
                return;
            }
            for (ChunkPos chunkPos : chunks) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
                if (chunk == null) {
                    continue;
                }
                EnumSet<Heightmap.Types> missing = EnumSet.noneOf(Heightmap.Types.class);
                if (!chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE_WG)) {
                    if (chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE)) {
                        chunk.setHeightmap(Heightmap.Types.WORLD_SURFACE_WG, chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE).getRawData().clone());
                    } else {
                        missing.add(Heightmap.Types.WORLD_SURFACE_WG);
                    }
                }
                if (!chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR_WG)) {
                    if (chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR)) {
                        chunk.setHeightmap(Heightmap.Types.OCEAN_FLOOR_WG, chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR).getRawData().clone());
                    } else {
                        missing.add(Heightmap.Types.OCEAN_FLOOR_WG);
                    }
                }
                if (!missing.isEmpty()) {
                    Heightmap.primeHeightmaps(chunk, missing);
                }
            }
        }

        private void placeStructureSlice(ServerLevel level, StructureStart start, List<ChunkPos> placeChunks, RandomSource random) {
            ChunkGenerator generator = level.getChunkSource().getGenerator();
            int minY = level.getMinBuildHeight();
            int maxY = level.getMaxBuildHeight() - 1;
            long deadline = System.nanoTime() + PLACE_TICK_BUDGET_NANOS;
            int placedInTick = 0;
            DebugCaptureTickFreeze.setPlacingSimulatedStructure(currentAttempt.target.structureId());
            try {
                while (currentAttempt.placeChunkCursor < placeChunks.size()) {
                    if (placedInTick > 0 && System.nanoTime() >= deadline) {
                        break;
                    }
                    ChunkPos chunkPos = placeChunks.get(currentAttempt.placeChunkCursor++);
                    BoundingBox chunkBounds = new BoundingBox(
                            chunkPos.getMinBlockX(),
                            minY,
                            chunkPos.getMinBlockZ(),
                            chunkPos.getMaxBlockX(),
                            maxY,
                            chunkPos.getMaxBlockZ()
                    );
                    try {
                        start.placeInChunk(level, level.structureManager(), generator, random, chunkBounds, chunkPos);
                    } catch (Throwable throwable) {
                        currentAttempt.placementFailure = "place_exception_" + throwable.getClass().getSimpleName();
                        JeiStructures.LOGGER.warn(
                                "[JEI_SIM] Structure placeInChunk threw: structure={} chunk={} error={}",
                                currentAttempt.target.structureId(),
                                chunkPos,
                                throwable.toString()
                        );
                        break;
                    }
                    placedInTick++;
                    DebugCaptureStallWatchdog.markProgress();
                }
            } finally {
                DebugCaptureTickFreeze.setPlacingSimulatedStructure(null);
            }
        }

        private void scanBlockEntities(
                ServerLevel level,
                BoundingBox box,
                List<ChunkPos> placeChunks,
                Set<BlockPos> preExistingBlockEntities,
                Map<BlockPos, BlockEntity> scannedBlockEntities,
                boolean postWakeIncremental,
                StructureAggregate aggregate
        ) {
            List<BlockPos> positions = DebugStructureCaptureScanning.collectLootPositions(level, box, placeChunks);
            for (BlockPos pos : positions) {
                if (preExistingBlockEntities != null && preExistingBlockEntities.contains(pos)) {
                    continue;
                }
                BlockEntity blockEntity = level.getBlockEntity(pos);
                if (blockEntity == null) {
                    continue;
                }
                if (postWakeIncremental && scannedBlockEntities != null && scannedBlockEntities.get(pos) == blockEntity) {
                    ResourceLocation typeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType());
                    if (!currentAttempt.hadActiveTriggers || (typeId != null && PASSIVE_VANILLA_BLOCK_ENTITIES.contains(typeId.toString()))) {
                        continue;
                    }
                }
                if (scannedBlockEntities != null) {
                    scannedBlockEntities.put(pos, blockEntity);
                }
                BlockState state = level.getBlockState(pos);
                ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                if (blockId == null) {
                    continue;
                }
                CompoundTag nbt;
                try {
                    nbt = blockEntity.saveWithId(level.registryAccess());
                } catch (Throwable throwable) {
                    JeiStructures.LOGGER.debug("[JEI_SIM] Failed to serialize blockEntity {} at {}: {}", blockId, pos, throwable.toString());
                    continue;
                }
                // 直接从刷怪笼、试炼刷怪笼或自定义刷怪方块实体提取实体 ID，与唤醒探测形成双重保障。
                extractSpawnerEntitiesFromNbt(nbt, aggregate.mobIds);

                LinkedHashSet<String> lootTableIds = new LinkedHashSet<>(DebugStructureCaptureScanning.readLootTables(nbt));
                if (blockEntity instanceof VaultBlockEntity vaultBlockEntity) {
                    ResourceKey<LootTable> vaultLoot = vaultBlockEntity.getConfig().lootTable();
                    if (vaultLoot != null && vaultLoot.location() != null) {
                        lootTableIds.add(vaultLoot.location().toString());
                    }
                } else if (blockEntity instanceof TrialSpawnerBlockEntity trialSpawnerBlockEntity) {
                    extractTrialSpawnerConfigDirect(trialSpawnerBlockEntity.getTrialSpawner().getNormalConfig(), aggregate.mobIds, lootTableIds);
                    extractTrialSpawnerConfigDirect(trialSpawnerBlockEntity.getTrialSpawner().getOminousConfig(), aggregate.mobIds, lootTableIds);
                }
                LinkedHashSet<String> storedItems = StoredItemNbtReader.readStoredItems(nbt);
                List<StructureIndexCache.ItemStackSnapshot> storedSnapshots = StoredItemNbtReader.readStoredItemSnapshots(nbt, level.registryAccess());
                if (lootTableIds.isEmpty()) {
                    if (!storedItems.isEmpty() || !storedSnapshots.isEmpty()) {
                        aggregate.recordLoot(blockId.toString(), storedItems, storedSnapshots, Set.of(), null);
                    }
                    continue;
                }
                boolean recordedStored = false;
                for (String lootTableId : lootTableIds) {
                    StructureIndexCache.LootTableDetail detail = null;
                    LinkedHashSet<String> lootItems = new LinkedHashSet<>();
                    ResourceLocation lootId = ResourceLocation.tryParse(lootTableId);
                    if (lootId != null) {
                        detail = lootResolver.resolveLootTableDetail(lootId);
                        if (detail != null) {
                            for (StructureIndexCache.LootItemEntry entry : detail.entries) {
                                if (entry != null && entry.itemId != null && !entry.itemId.isBlank()) {
                                    lootItems.add(entry.itemId);
                                }
                            }
                        }
                        if (lootItems.isEmpty()) {
                            lootItems.addAll(lootResolver.resolveLootItems(lootId));
                        }
                    }
                    Set<String> passStoredItems = recordedStored ? Set.of() : storedItems;
                    List<StructureIndexCache.ItemStackSnapshot> passStoredSnapshots = recordedStored ? List.of() : storedSnapshots;
                    if (passStoredItems.isEmpty() && passStoredSnapshots.isEmpty() && lootItems.isEmpty() && detail == null) {
                        continue;
                    }
                    aggregate.recordLoot(blockId.toString(), passStoredItems, passStoredSnapshots, lootItems, detail);
                    recordedStored = true;
                }
            }
        }

        private static void extractSpawnerEntitiesFromNbt(CompoundTag nbt, Set<String> mobIds) {
            if (nbt == null) {
                return;
            }
            if (nbt.contains("SpawnData", Tag.TAG_COMPOUND)) {
                CompoundTag spawnData = nbt.getCompound("SpawnData");
                addEntityIdIfRegistered(readNestedEntityId(spawnData, "entity"), mobIds);
                addEntityIdIfRegistered(readNestedEntityId(spawnData, "Entity"), mobIds);
            }
            if (nbt.contains("spawn_data", Tag.TAG_COMPOUND)) {
                CompoundTag spawnData = nbt.getCompound("spawn_data");
                addEntityIdIfRegistered(readNestedEntityId(spawnData, "entity"), mobIds);
            }
            if (nbt.contains("SpawnPotentials", Tag.TAG_LIST)) {
                extractSpawnPotentialsList(nbt.getList("SpawnPotentials", Tag.TAG_COMPOUND), mobIds);
            }
            extractTrialSpawnerConfigEntities(nbt, "normal_config", mobIds);
            extractTrialSpawnerConfigEntities(nbt, "ominous_config", mobIds);
            scanCustomEntityReferences(nbt, mobIds, 0);
        }

        private static void extractTrialSpawnerConfigDirect(TrialSpawnerConfig config, Set<String> mobIds, Set<String> lootTableIds) {
            if (config == null) {
                return;
            }
            for (WeightedEntry.Wrapper<SpawnData> entry : config.spawnPotentialsDefinition().unwrap()) {
                SpawnData spawnData = entry != null ? entry.data() : null;
                if (spawnData != null && spawnData.getEntityToSpawn() != null) {
                    addEntityIdIfRegistered(spawnData.getEntityToSpawn().getString("id"), mobIds);
                }
            }
            for (WeightedEntry.Wrapper<ResourceKey<LootTable>> entry : config.lootTablesToEject().unwrap()) {
                ResourceKey<LootTable> key = entry != null ? entry.data() : null;
                if (key != null && key.location() != null) {
                    lootTableIds.add(key.location().toString());
                }
            }
            ResourceKey<LootTable> ominousDrops = config.itemsToDropWhenOminous();
            if (ominousDrops != null && ominousDrops.location() != null) {
                lootTableIds.add(ominousDrops.location().toString());
            }
        }

        private static void extractTrialSpawnerConfigEntities(CompoundTag nbt, String configKey, Set<String> mobIds) {
            if (!nbt.contains(configKey, Tag.TAG_COMPOUND)) {
                return;
            }
            CompoundTag config = nbt.getCompound(configKey);
            if (config.contains("spawn_potentials", Tag.TAG_LIST)) {
                extractSpawnPotentialsList(config.getList("spawn_potentials", Tag.TAG_COMPOUND), mobIds);
            }
        }

        private static void extractSpawnPotentialsList(ListTag potentials, Set<String> mobIds) {
            for (int i = 0; i < potentials.size(); i++) {
                CompoundTag entry = potentials.getCompound(i);
                if (entry.contains("data", Tag.TAG_COMPOUND)) {
                    addEntityIdIfRegistered(readNestedEntityId(entry.getCompound("data"), "entity"), mobIds);
                }
                addEntityIdIfRegistered(readNestedEntityId(entry, "Entity"), mobIds);
            }
        }

        private static String readNestedEntityId(CompoundTag parent, String key) {
            if (parent == null || !parent.contains(key, Tag.TAG_COMPOUND)) {
                return "";
            }
            return parent.getCompound(key).getString("id");
        }

        // 递归识别模组自定义刷怪方块实体 NBT 中直接保存的实体注册名（如 spawnType / EntityType / boss 等字段）。
        private static void scanCustomEntityReferences(CompoundTag tag, Set<String> mobIds, int depth) {
            if (tag == null || depth > 4) {
                return;
            }
            for (String key : tag.getAllKeys()) {
                Tag child = tag.get(key);
                if (child == null) {
                    continue;
                }
                String lower = key.toLowerCase(Locale.ROOT);
                if (child.getId() == Tag.TAG_STRING) {
                    if ("id".equals(lower) && depth == 0) {
                        continue;
                    }
                    if (lower.contains("entity") || lower.contains("spawn") || lower.contains("mob") || lower.contains("boss")) {
                        addEntityIdIfRegistered(child.getAsString(), mobIds);
                    }
                } else if (child instanceof CompoundTag nested) {
                    scanCustomEntityReferences(nested, mobIds, depth + 1);
                } else if (child instanceof ListTag listTag && listTag.getElementType() == Tag.TAG_COMPOUND) {
                    int limit = Math.min(listTag.size(), 16);
                    for (int i = 0; i < limit; i++) {
                        scanCustomEntityReferences(listTag.getCompound(i), mobIds, depth + 1);
                    }
                }
            }
        }

        private static void addEntityIdIfRegistered(String rawId, Set<String> mobIds) {
            if (rawId == null || rawId.isBlank() || !rawId.contains(":")) {
                return;
            }
            ResourceLocation rl = ResourceLocation.tryParse(rawId.trim());
            if (rl != null && BuiltInRegistries.ENTITY_TYPE.containsKey(rl) && !NON_MOB_SPAWNER_ENTITIES.contains(rl.toString())) {
                mobIds.add(rl.toString());
            }
        }

        private List<ProbePoint> collectProbePoints(ServerLevel level, BoundingBox box, List<ChunkPos> placeChunks, Set<BlockPos> preExistingBlockEntities) {
            List<ProbePoint> highPriorityTriggers = new ArrayList<>();
            List<ProbePoint> normalTriggers = new ArrayList<>();

            // 1. 扫描模组计划刻方块（过滤原版重力/流体/红石和模组纯装饰连接块，精准覆盖 MCreator 刷怪与子结构方块）。
            for (ChunkPos chunkPos : placeChunks) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
                if (chunk == null) {
                    continue;
                }
                TickContainerAccess<Block> tickAccess = chunk.getBlockTicks();
                if (tickAccess instanceof LevelChunkTicks<Block> chunkTicks) {
                    chunkTicks.getAll().forEach((ScheduledTick<Block> tick) -> {
                        BlockPos pos = tick.pos();
                        if (pos == null || !box.isInside(pos)) {
                            return;
                        }
                        ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(tick.type());
                        if (blockId == null || "minecraft".equals(blockId.getNamespace())) {
                            return;
                        }
                        String path = blockId.getPath().toLowerCase(Locale.ROOT);
                        for (String passive : PASSIVE_TICK_BLOCK_KEYWORDS) {
                            if (path.contains(passive)) {
                                return;
                            }
                        }
                        highPriorityTriggers.add(new ProbePoint(pos.immutable(), true, true, "tick:" + blockId, false, true));
                    });
                }
                // 2. 扫描具备服务端 BlockEntityTicker 的活跃方块实体（自动排除所有静态模组箱子/装饰方块实体）。
                for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
                    BlockPos pos = entry.getKey();
                    BlockEntity be = entry.getValue();
                    if (pos == null || be == null || !box.isInside(pos) || (preExistingBlockEntities != null && preExistingBlockEntities.contains(pos))) {
                        continue;
                    }
                    ResourceLocation typeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                    String idStr = typeId != null ? typeId.toString() : "";
                    if (PASSIVE_VANILLA_BLOCK_ENTITIES.contains(idStr)) {
                        continue;
                    }
                    BlockState state = chunk.getBlockState(pos);
                    boolean hasTicker = false;
                    try {
                        hasTicker = state.getTicker(level, be.getType()) != null;
                    } catch (Throwable ignored) {
                    }
                    if (!hasTicker) {
                        continue;
                    }
                    String lower = idStr.toLowerCase(Locale.ROOT);
                    boolean isHighPriority = lower.contains("spawner") || lower.contains("boss") || lower.contains("altar")
                            || lower.contains("summon") || lower.contains("trigger") || lower.contains("egg")
                            || lower.contains("statue") || lower.contains("nest") || lower.contains("core");
                    ProbePoint candidate = new ProbePoint(pos.immutable(), true, isHighPriority, "be:" + idStr, true, false);
                    if (isHighPriority) {
                        highPriorityTriggers.add(candidate);
                    } else {
                        normalTriggers.add(candidate);
                    }
                }
            }

            // 3. 扫描结构内非活体特殊触发实体（如 TriggerTrapEntity / SummoningEntity）。
            AABB entityBounds = new AABB(box.minX(), box.minY(), box.minZ(), box.maxX() + 1.0D, box.maxY() + 1.0D, box.maxZ() + 1.0D);
            List<Entity> specialEntities = level.getEntities((Entity) null, entityBounds, entity ->
                    entity != null
                            && !(entity instanceof LivingEntity)
                            && !(entity instanceof Player)
                            && !(entity instanceof ItemEntity)
                            && !(entity instanceof ExperienceOrb)
                            && !(entity instanceof HangingEntity)
                            && !(entity instanceof AbstractMinecart)
                            && !(entity instanceof Boat)
            );
            for (Entity entity : specialEntities) {
                ResourceLocation entityId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
                String key = "ent:" + (entityId != null ? entityId : entity.getClass().getName());
                highPriorityTriggers.add(new ProbePoint(entity.blockPosition().immutable(), true, true, key, false, false));
            }

            if (highPriorityTriggers.isEmpty() && normalTriggers.isEmpty()) {
                return List.of(new ProbePoint(box.getCenter(), false, false, "center", false, false));
            }

            // 按 6 格半径贪心聚类（高优先级触发器优先），并限制同类装饰触发器代表点数量。
            List<ProbePoint> clustered = new ArrayList<>();
            Map<String, Integer> countByType = new HashMap<>();
            clusterPositions(highPriorityTriggers, clustered, countByType, maxProbePoints, MAX_PROBES_PER_HIGH_TRIGGER_TYPE);
            clusterPositions(normalTriggers, clustered, countByType, maxProbePoints, MAX_PROBES_PER_NORMAL_TRIGGER_TYPE);
            return clustered;
        }

        private static void clusterPositions(List<ProbePoint> candidates, List<ProbePoint> output, Map<String, Integer> countByType, int limit, int maxPerType) {
            int maxDistSq = PROBE_CLUSTER_RADIUS * PROBE_CLUSTER_RADIUS;
            for (ProbePoint candidate : candidates) {
                if (output.size() >= limit) {
                    return;
                }
                String key = candidate.triggerKey();
                if (countByType.getOrDefault(key, 0) >= maxPerType) {
                    continue;
                }
                boolean covered = false;
                for (ProbePoint existing : output) {
                    if (existing.pos().distSqr(candidate.pos()) <= maxDistSq) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    output.add(candidate);
                    countByType.merge(key, 1, Integer::sum);
                }
            }
        }

        private void beginWakeProbeWindow(ServerLevel level, BoundingBox box) {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player != null) {
                DebugCaptureTickFreeze.setProtectedPlayer(playerId);
                // 会话期间保持生存模式并在结束时统一恢复，避免对数百个结构反复调用 setGameMode 触发能力包与事件风暴。
                if (player.gameMode.getGameModeForPlayer() != GameType.SURVIVAL) {
                    player.setGameMode(GameType.SURVIVAL);
                }
                if (player.getAbilities().invulnerable || player.isInvulnerable()) {
                    player.getAbilities().invulnerable = false;
                    player.setInvulnerable(false);
                    player.onUpdateAbilities();
                }
                maintainProbePlayerVitals();
            }
            DebugCaptureTickFreeze.enterWakeProbe(level, box.inflatedBy(6));
        }

        private void endWakeProbeWindow() {
            DebugCaptureTickFreeze.exitWakeProbe();
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player != null) {
                if (!player.isInvulnerable()) {
                    player.setInvulnerable(true);
                }
                player.clearFire();
                if (!player.getActiveEffects().isEmpty()) {
                    player.removeAllEffects();
                }
                if (player.getHealth() < player.getMaxHealth()) {
                    player.setHealth(player.getMaxHealth());
                }
            }
        }

        private void maintainProbePlayerVitals() {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                return;
            }
            if (player.getHealth() < player.getMaxHealth()) {
                player.setHealth(player.getMaxHealth());
            }
            player.getFoodData().setFoodLevel(20);
            player.setAirSupply(player.getMaxAirSupply());
            player.clearFire();
            player.fallDistance = 0.0F;
        }

        private void recordWakeDiscoveries() {
            if (currentAttempt == null) {
                return;
            }
            for (String mobId : currentAttempt.aggregate.mobIds) {
                if (!currentAttempt.mobsBeforeWake.contains(mobId)) {
                    currentAttempt.wakeNewlyDiscovered.add(mobId);
                }
            }
            if (!currentAttempt.wakeNewlyDiscovered.isEmpty()) {
                List<String> sorted = new ArrayList<>(currentAttempt.wakeNewlyDiscovered);
                sorted.sort(String.CASE_INSENSITIVE_ORDER);
                wakeDiscoveredMobsByStructure.put(currentAttempt.target.structureId().toString(), sorted);
            }
        }

        private void captureAttemptLivingEntities(ServerLevel level, BoundingBox baseBox, int horizontalInflate) {
            boolean isFallback = currentAttempt.source == PlanSource.REAL_FALLBACK;
            BoundingBox queryBox = horizontalInflate > 0 ? inflateHorizontal(baseBox, horizontalInflate) : baseBox;
            StructureStart activeStart = currentAttempt.activeStart;
            DebugStructureCaptureScanning.captureLivingEntities(
                    new DebugStructureCaptureScanning.ServerLevelContext(level, entity -> entity instanceof Player p && p.getUUID().equals(playerId)),
                    queryBox,
                    currentAttempt.aggregate.mobIds,
                    false,
                    isFallback ? entity -> isInsideAnyPiece(activeStart, entity.blockPosition()) : null
            );
        }

        private static BoundingBox inflateHorizontal(BoundingBox box, int margin) {
            return new BoundingBox(
                    box.minX() - margin,
                    box.minY(),
                    box.minZ() - margin,
                    box.maxX() + margin,
                    box.maxY(),
                    box.maxZ() + margin
            );
        }

        // REAL_FALLBACK 在真实世界中直接扫描，严格校验实体落在目标结构任一片段包围盒内，防止相邻异模组结构串怪。
        private static boolean isInsideAnyPiece(StructureStart start, BlockPos pos) {
            if (start == null || pos == null) {
                return false;
            }
            for (StructurePiece piece : start.getPieces()) {
                if (piece != null && piece.getBoundingBox().isInside(pos)) {
                    return true;
                }
            }
            return false;
        }

        private static Set<BlockPos> collectExistingBlockEntityPositions(ServerLevel level, List<ChunkPos> placeChunks) {
            Set<BlockPos> existing = new HashSet<>();
            for (ChunkPos chunkPos : placeChunks) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
                if (chunk == null) {
                    continue;
                }
                for (BlockPos pos : chunk.getBlockEntities().keySet()) {
                    if (pos != null) {
                        existing.add(pos.immutable());
                    }
                }
            }
            return existing;
        }

        // 综合放置后的片段包围盒与新增方块实体坐标修正有效 Y 范围，解决埋藏宝藏/雪屋/丛林神庙/沉船放置期垂直移位问题。
        private static BoundingBox resolvePostPlaceBoundingBox(ServerLevel level, StructureStart start, BoundingBox fallbackBox, List<ChunkPos> placeChunks, Set<BlockPos> preExistingBlockEntities) {
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxY = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            if (start != null) {
                for (StructurePiece piece : start.getPieces()) {
                    if (piece == null) {
                        continue;
                    }
                    BoundingBox pb = piece.getBoundingBox();
                    minX = Math.min(minX, pb.minX());
                    minY = Math.min(minY, pb.minY());
                    minZ = Math.min(minZ, pb.minZ());
                    maxX = Math.max(maxX, pb.maxX());
                    maxY = Math.max(maxY, pb.maxY());
                    maxZ = Math.max(maxZ, pb.maxZ());
                }
            }
            if (minX == Integer.MAX_VALUE) {
                minX = fallbackBox.minX();
                minY = fallbackBox.minY();
                minZ = fallbackBox.minZ();
                maxX = fallbackBox.maxX();
                maxY = fallbackBox.maxY();
                maxZ = fallbackBox.maxZ();
            }
            boolean foundNewBe = false;
            int beMinY = Integer.MAX_VALUE;
            int beMaxY = Integer.MIN_VALUE;
            for (ChunkPos chunkPos : placeChunks) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
                if (chunk == null) {
                    continue;
                }
                for (BlockPos pos : chunk.getBlockEntities().keySet()) {
                    if (pos == null || (preExistingBlockEntities != null && preExistingBlockEntities.contains(pos))) {
                        continue;
                    }
                    if (pos.getX() >= minX && pos.getX() <= maxX && pos.getZ() >= minZ && pos.getZ() <= maxZ) {
                        foundNewBe = true;
                        beMinY = Math.min(beMinY, pos.getY());
                        beMaxY = Math.max(beMaxY, pos.getY());
                    }
                }
            }
            if (foundNewBe) {
                minY = Math.min(minY, beMinY);
                maxY = Math.max(maxY, beMaxY);
                if (beMaxY < fallbackBox.minY() || beMinY > fallbackBox.maxY()) {
                    minY = beMinY;
                    maxY = beMaxY;
                }
            }
            return new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
        }

        private void recordJoinedEntity(Entity entity, Level level) {
            if (!recordingJoinedEntities || currentAttempt == null || entity instanceof Player || level != currentAttempt.level || currentAttempt.activeBox == null) {
                return;
            }
            boolean placing = DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread();
            if (placing && !currentAttempt.placedEntity && currentAttempt.scanBox.isInside(entity.blockPosition())) {
                currentAttempt.placedEntity = true;
            }
            if (!(entity instanceof LivingEntity livingEntity) || entity instanceof ArmorStand) {
                return;
            }
            if (StructureCaptureEntityFilter.isNaturalSpawn(livingEntity)) {
                return;
            }
            if (currentAttempt.source == PlanSource.REAL_FALLBACK) {
                if (!isInsideAnyPiece(currentAttempt.activeStart, entity.blockPosition())) {
                    return;
                }
            } else {
                BoundingBox scanBox = currentAttempt.scanBox != null ? currentAttempt.scanBox : currentAttempt.activeBox;
                BoundingBox inflated = inflateHorizontal(scanBox, 16);
                if (!inflated.isInside(entity.blockPosition())) {
                    return;
                }
            }
            ResourceLocation entityId = BuiltInRegistries.ENTITY_TYPE.getKey(livingEntity.getType());
            if (entityId != null) {
                if (placing) {
                    currentAttempt.placedEntity = true;
                    currentAttempt.placementMobs.add(entityId.toString());
                } else {
                    currentAttempt.aggregate.mobIds.add(entityId.toString());
                }
            }
        }

        private PlannedCapture buildPlannedCapture(StructureTarget target, ServerLevel level, StructureStart start, PlanSource source) {
            BoundingBox box = start.getBoundingBox();
            List<ChunkPos> placeChunks = DebugStructureCaptureWorld.collectStructureChunkCoverage(start, box).chunks();
            List<ChunkPos> ticketChunks = expandTicketChunks(placeChunks, start.getChunkPos());
            return new PlannedCapture(target, level, start, source, box, placeChunks, ticketChunks);
        }

        private static List<ChunkPos> expandTicketChunks(List<ChunkPos> placeChunks, ChunkPos startChunk) {
            LinkedHashSet<ChunkPos> expanded = new LinkedHashSet<>();
            if (startChunk != null) {
                expanded.add(startChunk);
            }
            for (ChunkPos chunkPos : placeChunks) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        expanded.add(new ChunkPos(chunkPos.x + dx, chunkPos.z + dz));
                    }
                }
            }
            List<ChunkPos> ordered = new ArrayList<>(expanded);
            ordered.sort(Comparator.comparingInt((ChunkPos c) -> c.x).thenComparingInt(c -> c.z));
            return List.copyOf(ordered);
        }

        private void ensureTickets(PlannedCapture planned) {
            if (planned == null || planned.ticketsAdded) {
                return;
            }
            DebugCaptureChunkTickets.addCaptureTickets(planned.level(), planned.ticketChunks());
            planned.ticketsAdded = true;
        }

        private void releaseExternalTickets(PlannedCapture planned) {
            if (planned == null || !planned.ticketsAdded) {
                return;
            }
            DebugCaptureChunkTickets.removeCaptureTickets(planned.level(), planned.ticketChunks());
            planned.ticketsAdded = false;
        }

        private void releaseQueuedExternalTickets() {
            for (PlannedCapture planned : arenaQueue) {
                releaseExternalTickets(planned);
            }
            for (PlannedCapture planned : externalQueue) {
                releaseExternalTickets(planned);
            }
        }

        private void prefetchExternalQueues() {
            int remaining = JeiStructuresConfig.capturePrefetchStructures();
            for (PlannedCapture planned : externalQueue) {
                if (remaining <= 0) {
                    return;
                }
                ensureTickets(planned);
                remaining--;
            }
        }

        private BlockPos resolveSafePos(ServerLevel level, BlockPos targetPos) {
            int minY = level.getMinBuildHeight() + 1;
            int maxY = level.getMaxBuildHeight() - 2;
            return new BlockPos(targetPos.getX(), Mth.clamp(targetPos.getY(), minY, maxY), targetPos.getZ());
        }

        private void teleportPlayerIfFar(ServerLevel level, BlockPos pos, double maxDistSq) {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null || level == null || pos == null) {
                return;
            }
            if (player.serverLevel() == level && player.blockPosition().distSqr(pos) <= maxDistSq) {
                return;
            }
            teleportPlayerTo(level, pos);
        }

        private void teleportPlayerTo(ServerLevel level, BlockPos pos) {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null || level == null || pos == null) {
                return;
            }
            ChunkPos targetChunk = new ChunkPos(pos);
            // 连续传送到同一区块时复用现有保活票据，避免原版票据去重后被 previousPlayerHold 误删导致玩家脚下区块瞬间卸载重生成。
            boolean sameHoldChunk = playerHoldLevel == level && targetChunk.equals(playerHoldChunk);
            if (!sameHoldChunk) {
                DebugCaptureChunkTickets.addPlayerHoldTicket(level, targetChunk);
                releasePreviousPlayerHold();
                previousPlayerHoldLevel = playerHoldLevel;
                previousPlayerHoldChunk = playerHoldChunk;
                playerHoldLevel = level;
                playerHoldChunk = targetChunk;
            }
            player.setDeltaMovement(Vec3.ZERO);
            player.setNoGravity(true);
            player.fallDistance = 0.0F;
            player.teleportTo(level, pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, player.getYRot(), player.getXRot());
        }

        // 采集期间锁定玩家重力与位移速度，防止生存态下被重力/水流/击退带出保活区块触发同步区块加载。
        private void pinCapturePlayerMotion() {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                return;
            }
            if (!player.isNoGravity()) {
                player.setNoGravity(true);
            }
            if (!player.getDeltaMovement().equals(Vec3.ZERO)) {
                player.setDeltaMovement(Vec3.ZERO);
            }
            player.fallDistance = 0.0F;
        }

        private void releasePreviousPlayerHold() {
            if (previousPlayerHoldLevel != null && previousPlayerHoldChunk != null) {
                boolean sameAsCurrent = previousPlayerHoldLevel == playerHoldLevel && previousPlayerHoldChunk.equals(playerHoldChunk);
                if (!sameAsCurrent) {
                    DebugCaptureChunkTickets.removePlayerHoldTicket(previousPlayerHoldLevel, previousPlayerHoldChunk);
                }
            }
            previousPlayerHoldLevel = null;
            previousPlayerHoldChunk = null;
        }

        private void releasePlayerHold() {
            releasePreviousPlayerHold();
            if (playerHoldLevel != null && playerHoldChunk != null) {
                DebugCaptureChunkTickets.removePlayerHoldTicket(playerHoldLevel, playerHoldChunk);
            }
            playerHoldLevel = null;
            playerHoldChunk = null;
        }

        private void writeCurrentStructureFiles() throws Exception {
            DebugStructureCaptureExport.writeCurrentStructureFiles(
                    structureToMobsRoot,
                    structureLootBindingsRoot,
                    currentAttempt.target.structureId(),
                    currentAttempt.aggregate.structureId,
                    currentAttempt.aggregate.mobIds,
                    currentAttempt.aggregate.toJsonObjects()
            );
        }

        private void writeCaptureSummary() throws Exception {
            JsonObject summary = new JsonObject();
            long totalMs = System.currentTimeMillis() - sessionStartMillis;
            summary.addProperty("total_elapsed_ms", totalMs);
            summary.addProperty("total_elapsed_formatted", formatDuration(totalMs / 1000L));
            summary.addProperty("targets_total", targets.size());
            summary.addProperty("completed_count", completedStructureIds.size());
            summary.addProperty("failed_count", failures.size());
            summary.addProperty("wake_probe_ticks", wakeProbeTicks);
            summary.addProperty("rolls_per_structure", rollsPerStructure);
            summary.addProperty("plan_ms", planMillis);
            summary.addProperty("fallback_locate_ms", fallbackLocateMillis);
            summary.addProperty("load_chunks_ms", loadChunksMillis);
            summary.addProperty("place_and_scan_ms", placeAndScanMillis);
            summary.addProperty("wake_probe_ms", wakeProbeMillis);
            summary.addProperty("cleanup_and_write_ms", cleanupAndWriteMillis);
            summary.addProperty("auto_export_success", autoExportSucceeded);
            summary.addProperty("auto_export_ms", autoExportMillis);
            summary.addProperty("baked_preview_count", bakedPreviewCount);
            summary.addProperty("auto_export_cache_path", exportedCachePath != null ? exportedCachePath.toString() : "");

            JsonObject bySource = new JsonObject();
            for (PlanSource source : PlanSource.values()) {
                bySource.addProperty(source.name().toLowerCase(Locale.ROOT), successCountBySource.getOrDefault(source, 0));
            }
            summary.add("success_by_source", bySource);

            JsonObject wakeObj = new JsonObject();
            for (Map.Entry<String, List<String>> entry : wakeDiscoveredMobsByStructure.entrySet()) {
                JsonArray arr = new JsonArray();
                entry.getValue().forEach(arr::add);
                wakeObj.add(entry.getKey(), arr);
            }
            summary.addProperty("wake_discovered_structure_count", wakeDiscoveredMobsByStructure.size());
            summary.add("wake_discovered_mobs", wakeObj);

            Path summaryFile = outputRoot.resolve("capture_summary.json");
            try (Writer writer = Files.newBufferedWriter(summaryFile, StandardCharsets.UTF_8)) {
                StructureIndexCache.GSON.toJson(summary, writer);
            }
        }

        private void recordFailure(StructureTarget target, String phase, String reason, ResourceKey<Level> levelKey, BlockPos origin) {
            if (target == null) {
                return;
            }
            failedStructureIds.add(target.structureId().toString());
            failures.add(DebugStructureCaptureExport.createFailureEntry(
                    target.structureId().toString(),
                    target.entry().structureType,
                    1,
                    levelKey,
                    levelKey != null ? levelKey.location().toString() : "",
                    origin != null ? origin : baseOrigin,
                    phase,
                    reason
            ));
        }

        private void recordUnresolvedFailures() {
            if (stoppedEarly || stopRequested) {
                return;
            }
            for (StructureTarget target : targets) {
                String id = target.structureId().toString();
                if (completedStructureIds.contains(id) || failedStructureIds.contains(id)) {
                    continue;
                }
                recordFailure(target, "sim_plan", "simulated_and_fallback_unresolved", target.primaryLevel(), baseOrigin);
            }
        }

        private void fail(Exception exception) throws Exception {
            if (currentAttempt != null) {
                recordFailure(currentAttempt.target, currentPhase.name(), exception.getMessage() != null ? exception.getMessage() : exception.getClass().getSimpleName(), currentAttempt.level.dimension(), currentAttempt.activeBox.getCenter());
            }
            stoppedEarly = true;
            finish();
        }

        private void finish() throws Exception {
            accumulatePhaseTime();
            try {
                recordUnresolvedFailures();
                DebugStructureCaptureExport.writeFailureFile(outputRoot, "failed_structures.json", failures);
                writeCaptureSummary();
            } finally {
                cleanupSession();
            }
            // 在自动导出成品索引并触发 JEI/EMI 热同步前，先刷盘本轮离屏烘焙的结构外观预览包。
            if (!previewSessionFlushed) {
                previewSessionFlushed = true;
                bakedPreviewCount = StructurePreviewBakeBridge.finishSessionAndFlush(60_000L);
            }
            // 采集并清理完毕后自动合并所有 exports 批次，直接生成最终成品 structure_index.cache，玩家无需手动移动任何文件。
            Exception exportError = null;
            if (!completedStructureIds.isEmpty() || !Files.exists(StructureIndexPaths.getBinaryCachePath())) {
                long exportStart = System.currentTimeMillis();
                try {
                    exportedCachePath = StructureIndexExporter.export(server);
                    autoExportSucceeded = true;
                } catch (Exception exception) {
                    autoExportSucceeded = false;
                    exportError = exception;
                    JeiStructures.LOGGER.error("[JEI_SIM] Automatic final index export failed after capture", exception);
                } finally {
                    autoExportMillis = Math.max(System.currentTimeMillis() - exportStart, 0L);
                }
                try {
                    writeCaptureSummary();
                } catch (Exception summaryException) {
                    JeiStructures.LOGGER.warn("[JEI_SIM] Failed to update capture summary with export result", summaryException);
                }
            }
            long totalSeconds = Math.max((System.currentTimeMillis() - sessionStartMillis) / 1000L, 0L);
            JeiStructures.LOGGER.info(
                    "[JEI_SIM] Finished: completed={}/{} failed={} arenaDirect={} farAnchor={} biomeSampled={} realFallback={} wakeNewStructures={} autoExportSuccess={} autoExportMs={} cache={} totalTime={} output={}",
                    completedStructureIds.size(),
                    targets.size(),
                    failures.size(),
                    successCountBySource.getOrDefault(PlanSource.ARENA_DIRECT, 0),
                    successCountBySource.getOrDefault(PlanSource.FAR_ANCHOR, 0),
                    successCountBySource.getOrDefault(PlanSource.BIOME_SAMPLED, 0),
                    successCountBySource.getOrDefault(PlanSource.REAL_FALLBACK, 0),
                    wakeDiscoveredMobsByStructure.size(),
                    autoExportSucceeded,
                    autoExportMillis,
                    exportedCachePath,
                    formatDuration(totalSeconds),
                    outputRoot
            );
            if (autoExportSucceeded && exportedCachePath != null) {
                sendPlayerMessage(
                        stoppedEarly ? "jei_structures.command.debug_capture.finished_stopped_auto_exported" : "jei_structures.command.debug_capture.finished_auto_exported",
                        completedStructureIds.size(),
                        failures.size(),
                        exportedCachePath.toString()
                );
            } else {
                sendPlayerMessage(
                        stoppedEarly ? "jei_structures.command.debug_capture.finished_stopped" : "jei_structures.command.debug_capture.finished",
                        outputRoot.toString(),
                        completedStructureIds.size(),
                        failures.size()
                );
                if (exportError != null) {
                    sendPlayerMessage("jei_structures.command.export.failure", exportError.getClass().getSimpleName() + (exportError.getMessage() != null ? " - " + exportError.getMessage() : ""));
                }
            }
            sendTimingSummary();
        }

        private void cleanupSession() {
            recordingJoinedEntities = false;
            if (cleanedUp) {
                return;
            }
            endWakeProbeWindow();
            DebugCaptureTickFreeze.clearProtectedPlayer();
            DebugCaptureTickFreeze.clearSimulatedDirtyTracking();
            DebugStructurePreviewCollector.clear();
            cancelAsyncTasks();
            workerExecutor.shutdownNow();
            releaseExternalTickets(currentPlanned);
            releaseQueuedExternalTickets();
            arenaPool.releaseAll(server);
            DebugCaptureOptimizationGuard.disable();
            DebugCaptureStallWatchdog.stop();
            releasePlayerHold();
            if (frozeTicks) {
                DebugCaptureTickFreeze.unfreeze();
                frozeTicks = false;
            }
            DebugStructureCheckConcurrency.requestDisable();
            if (switchedDifficulty) {
                server.setDifficulty(originalDifficulty, true);
            }
            restorePlayer();
            cleanedUp = true;
        }

        private void restorePlayer() {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                return;
            }
            if (player.gameMode.getGameModeForPlayer() != originalGameMode) {
                player.setGameMode(originalGameMode);
            }
            player.setInvulnerable(playerWasInvulnerable);
            player.setNoGravity(playerWasNoGravity);
            player.setDeltaMovement(Vec3.ZERO);
            player.fallDistance = 0.0F;
            player.getAbilities().invulnerable = originalGameMode == GameType.CREATIVE || originalGameMode == GameType.SPECTATOR;
            player.onUpdateAbilities();
            ServerLevel level = server.getLevel(playerLevelKey);
            if (level != null) {
                player.teleportTo(level, baseOrigin.getX() + 0.5D, baseOrigin.getY(), baseOrigin.getZ() + 0.5D, baseYaw, basePitch);
            }
        }

        private void cancelAsyncTasks() {
            for (AsyncTaskHandle task : activePlanTasks.values()) {
                if (task.future() != null) {
                    task.future().cancel(false);
                }
            }
            activePlanTasks.clear();
            for (AsyncLocateHandle handle : activeFallbackTasks.values()) {
                handle.cancel();
            }
            activeFallbackTasks.clear();
        }

        private void enterPhase(Phase nextPhase) {
            accumulatePhaseTime();
            currentPhase = nextPhase;
            phaseStartMillis = System.currentTimeMillis();
            // 根据当前阶段动态切换主循环节奏：等待后台/区块线程时轻量 5ms 等待，主线程放置与局部唤醒阶段全速冲刺。
            DebugCaptureTickFreeze.TickPace pace = switch (nextPhase) {
                case PLAN_DIMENSION, FALLBACK_LOCATE, LOAD_CHUNKS -> DebugCaptureTickFreeze.TickPace.FAST_WAIT;
                case START_DIMENSION, PREPARE_ITEM, PLACE_AND_INITIAL_SCAN, WAKE_PROBE, CLEANUP_AND_WRITE -> DebugCaptureTickFreeze.TickPace.SPRINT;
            };
            DebugCaptureTickFreeze.setTickPace(pace);
        }

        private void accumulatePhaseTime() {
            long now = System.currentTimeMillis();
            if (phaseStartMillis <= 0L) {
                return;
            }
            long delta = Math.max(now - phaseStartMillis, 0L);
            switch (currentPhase) {
                case PLAN_DIMENSION -> planMillis += delta;
                case FALLBACK_LOCATE -> fallbackLocateMillis += delta;
                case LOAD_CHUNKS -> loadChunksMillis += delta;
                case PLACE_AND_INITIAL_SCAN -> placeAndScanMillis += delta;
                case WAKE_PROBE -> wakeProbeMillis += delta;
                case CLEANUP_AND_WRITE -> cleanupAndWriteMillis += delta;
                default -> {
                }
            }
            phaseStartMillis = now;
        }

        private DebugStructureCaptureTypes.StatusSnapshot createStatusSnapshot() {
            String structureId = currentAttempt != null ? currentAttempt.target.structureId().toString() : "";
            return new DebugStructureCaptureTypes.StatusSnapshot(
                    true,
                    structureId,
                    completedStructureIds.size(),
                    targets.size(),
                    currentPhase.translationKey,
                    currentDimensionKey != null ? currentDimensionKey.location().toString() : "",
                    currentDimensionIndex >= 0 ? currentDimensionIndex + 1 : 0,
                    orderedDimensions.size(),
                    dimensionCaptureCompleted,
                    dimensionCaptureTotal,
                    outputRoot,
                    (System.currentTimeMillis() - sessionStartMillis) / 1000L
            );
        }

        private void sendTimingSummary() {
            long totalMs = Math.max(System.currentTimeMillis() - sessionStartMillis, 0L);
            sendPlayerMessage(
                    "jei_structures.command.debug_capture.finished_sim_timing",
                    formatDuration(totalMs / 1000L),
                    formatDuration((planMillis + fallbackLocateMillis) / 1000L),
                    formatDuration(loadChunksMillis / 1000L),
                    formatDuration(placeAndScanMillis / 1000L),
                    formatDuration(wakeProbeMillis / 1000L),
                    formatDuration(cleanupAndWriteMillis / 1000L),
                    formatDuration(autoExportMillis / 1000L),
                    wakeDiscoveredMobsByStructure.size()
            );
        }

        private void sendPlayerMessage(String key, Object... args) {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                return;
            }
            CommandSourceStack source = player.createCommandSourceStack();
            MutableComponent msg = Component.translatable(key, sanitizeArgs(args));
            source.sendSuccess(() -> msg, false);
        }

        private static Object[] sanitizeArgs(Object[] args) {
            if (args == null || args.length == 0) {
                return new Object[0];
            }
            Object[] result = new Object[args.length];
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof Component || arg instanceof Number || arg instanceof Boolean || arg instanceof String) {
                    result[i] = arg;
                } else {
                    result[i] = arg != null ? arg.toString() : "";
                }
            }
            return result;
        }

        private List<StructureTarget> collectDimensionTargets(ResourceKey<Level> levelKey) {
            List<StructureTarget> result = new ArrayList<>();
            for (StructureTarget target : targets) {
                String id = target.structureId().toString();
                if (completedStructureIds.contains(id) || failedStructureIds.contains(id)) {
                    continue;
                }
                if (target.candidateLevels().contains(levelKey)) {
                    result.add(target);
                }
            }
            return List.copyOf(result);
        }
    }

    private record ProbePoint(BlockPos pos, boolean isActiveTrigger, boolean isHighPriority, String triggerKey, boolean fromBlockEntity, boolean fromScheduledTick) {
    }

    private record AsyncTaskHandle(UUID taskId, StructureTarget target, Future<?> future) {
    }

    private record AsyncLocateHandle(UUID requestId, StructureTarget target, ServerLevel level, long startMillis, DebugLocateControl.LocateToken token, Future<?> future) {
        private AsyncLocateHandle withFuture(Future<?> nextFuture) {
            return new AsyncLocateHandle(requestId, target, level, startMillis, token, nextFuture);
        }

        private void cancel() {
            token.cancel();
            if (future != null) {
                future.cancel(false);
            }
        }
    }

    private static final class PlannedCapture {
        private final StructureTarget target;
        private final ServerLevel level;
        private final StructureStart structureStart;
        private final PlanSource source;
        private final BoundingBox box;
        private final List<ChunkPos> placeChunks;
        private final List<ChunkPos> ticketChunks;
        private boolean ticketsAdded;

        private PlannedCapture(StructureTarget target, ServerLevel level, StructureStart structureStart, PlanSource source, BoundingBox box, List<ChunkPos> placeChunks, List<ChunkPos> ticketChunks) {
            this.target = target;
            this.level = level;
            this.structureStart = structureStart;
            this.source = source;
            this.box = box;
            this.placeChunks = placeChunks;
            this.ticketChunks = ticketChunks;
        }

        private StructureTarget target() {
            return target;
        }

        private ServerLevel level() {
            return level;
        }

        private StructureStart structureStart() {
            return structureStart;
        }

        private PlanSource source() {
            return source;
        }

        private BoundingBox box() {
            return box;
        }

        private List<ChunkPos> placeChunks() {
            return placeChunks;
        }

        private List<ChunkPos> ticketChunks() {
            return ticketChunks;
        }
    }

    private static final class AttemptState {
        private final StructureTarget target;
        private final ServerLevel level;
        private final PlanSource source;
        private final StructureAggregate aggregate;
        private final int totalRolls;

        private int currentRoll = 1;
        private StructureStart activeStart;
        private BoundingBox activeBox;
        private List<ChunkPos> placeChunks;
        private List<ChunkPos> ticketChunks;
        private boolean chunkLoadStarted;
        private long chunkLoadStartMillis;
        private boolean placementPrepared;
        private boolean placedEntity;
        private boolean hasSuccessfulRoll;
        private String placementFailure;
        private final Set<String> placementMobs = new LinkedHashSet<>();
        private int placeChunkCursor;
        private RandomSource placeRandom;
        private BoundingBox scanBox;
        private Set<BlockPos> preExistingBlockEntities = Set.of();
        private final Map<BlockPos, BlockEntity> scannedBlockEntities = new HashMap<>();
        private boolean hadActiveTriggers;
        private Set<String> mobsBeforeWake = Set.of();
        private final LinkedHashSet<String> wakeNewlyDiscovered = new LinkedHashSet<>();
        private List<ProbePoint> probePoints = List.of();
        private int probeIndex;
        private int probeTicksRemaining;
        private ProbePoint activeProbePoint;
        private int probeElapsedTicks;
        private boolean probeEarlyStopTriggered;

        private AttemptState(StructureTarget target, ServerLevel level, StructureStart start, PlanSource source, BoundingBox box, List<ChunkPos> placeChunks, List<ChunkPos> ticketChunks, int totalRolls) {
            this.target = target;
            this.level = level;
            this.source = source;
            this.aggregate = new StructureAggregate(target.structureId().toString());
            this.totalRolls = Math.max(totalRolls, 1);
            this.activeStart = start;
            this.activeBox = box;
            this.placeChunks = placeChunks;
            this.ticketChunks = ticketChunks;
        }

        private void prepareNextRoll(int nextRoll, StructureStart nextStart, BoundingBox nextBox, List<ChunkPos> nextPlaceChunks, List<ChunkPos> nextTicketChunks) {
            this.currentRoll = nextRoll;
            this.activeStart = nextStart;
            this.activeBox = nextBox;
            this.placeChunks = nextPlaceChunks;
            this.ticketChunks = nextTicketChunks;
            this.chunkLoadStarted = false;
            this.placementPrepared = false;
            this.placedEntity = false;
            this.placementFailure = null;
            this.placementMobs.clear();
            this.placeChunkCursor = 0;
            this.placeRandom = null;
            this.scanBox = null;
            this.preExistingBlockEntities = Set.of();
            this.scannedBlockEntities.clear();
            this.hadActiveTriggers = false;
            this.probePoints = List.of();
            this.probeIndex = 0;
            this.probeTicksRemaining = 0;
            this.activeProbePoint = null;
            this.probeElapsedTicks = 0;
            this.probeEarlyStopTriggered = false;
        }
    }

    private static final class StructureAggregate {
        private final String structureId;
        private final LinkedHashSet<String> mobIds = new LinkedHashSet<>();
        private final LinkedHashMap<String, LootBindingAggregate> lootBindings = new LinkedHashMap<>();

        private StructureAggregate(String structureId) {
            this.structureId = structureId;
        }

        private void recordLoot(String blockId, Set<String> storedItems, List<StructureIndexCache.ItemStackSnapshot> storedStacks, Set<String> lootItems, StructureIndexCache.LootTableDetail detail) {
            if (blockId == null || blockId.isBlank()) {
                return;
            }
            LootBindingAggregate aggregate = lootBindings.computeIfAbsent(blockId, LootBindingAggregate::new);
            if (storedItems != null) {
                aggregate.storedItems.addAll(storedItems);
            }
            if (storedStacks != null) {
                for (StructureIndexCache.ItemStackSnapshot snapshot : storedStacks) {
                    aggregate.addStoredItemStack(snapshot);
                }
            }
            if (lootItems != null) {
                aggregate.itemIds.addAll(lootItems);
            }
            if (detail != null && detail.lootTableId != null && !detail.lootTableId.isBlank()) {
                aggregate.addLootTable(detail);
            }
        }

        private List<JsonObject> toJsonObjects() {
            List<JsonObject> result = new ArrayList<>();
            for (LootBindingAggregate aggregate : lootBindings.values()) {
                result.add(aggregate.toJson(structureId));
            }
            return result;
        }
    }

    private static final class LootBindingAggregate {
        private final String blockId;
        private final LinkedHashSet<String> storedItems = new LinkedHashSet<>();
        private final LinkedHashMap<String, StructureIndexCache.ItemStackSnapshot> storedItemStacks = new LinkedHashMap<>();
        private final LinkedHashSet<String> itemIds = new LinkedHashSet<>();
        private final LinkedHashMap<String, StructureIndexCache.LootTableDetail> lootTables = new LinkedHashMap<>();

        private LootBindingAggregate(String blockId) {
            this.blockId = blockId;
        }

        private void addLootTable(StructureIndexCache.LootTableDetail detail) {
            if (lootTables.containsKey(detail.lootTableId)) {
                return;
            }
            StructureIndexCache.LootTableDetail copy = new StructureIndexCache.LootTableDetail();
            copy.lootTableId = detail.lootTableId;
            copy.entries.addAll(detail.entries);
            lootTables.put(copy.lootTableId, copy);
        }

        private void addStoredItemStack(StructureIndexCache.ItemStackSnapshot snapshot) {
            if (ItemStackSnapshotHelper.isEmptySnapshot(snapshot)) {
                return;
            }
            String key = (snapshot.itemId != null ? snapshot.itemId : "") + "|" + (snapshot.stackTag != null ? snapshot.stackTag : "");
            if (storedItemStacks.containsKey(key)) {
                return;
            }
            StructureIndexCache.ItemStackSnapshot copy = new StructureIndexCache.ItemStackSnapshot();
            copy.itemId = snapshot.itemId != null ? snapshot.itemId : "";
            copy.stackTag = snapshot.stackTag != null ? snapshot.stackTag : "";
            storedItemStacks.put(key, copy);
            if (!copy.itemId.isBlank()) {
                storedItems.add(copy.itemId);
            }
        }

        private JsonObject toJson(String structureId) {
            JsonObject json = new JsonObject();
            json.addProperty("structure_id", structureId);
            json.addProperty("block_id", blockId);
            JsonArray lootTablesArray = new JsonArray();
            JsonArray lootTableDetails = new JsonArray();
            for (StructureIndexCache.LootTableDetail detail : lootTables.values()) {
                lootTablesArray.add(detail.lootTableId);
                JsonObject detailJson = new JsonObject();
                detailJson.addProperty("loot_table_id", detail.lootTableId);
                JsonArray entriesArray = new JsonArray();
                for (StructureIndexCache.LootItemEntry entry : detail.entries) {
                    JsonObject entryJson = new JsonObject();
                    entryJson.addProperty("item_id", entry.itemId);
                    entryJson.addProperty("item_stack_tag", entry.itemStackTag);
                    entryJson.addProperty("weight", entry.weight);
                    entryJson.addProperty("quality", entry.quality);
                    entryJson.addProperty("rolls_text", entry.rollsText);
                    entryJson.addProperty("bonus_rolls_text", entry.bonusRollsText);
                    entryJson.addProperty("chance_text", entry.chanceText);
                    entryJson.addProperty("count_text", entry.countText);
                    entryJson.add("chance_notes", toLootTextJson(entry.chanceNotes));
                    entryJson.add("count_notes", toLootTextJson(entry.countNotes));
                    entriesArray.add(entryJson);
                }
                detailJson.add("entries", entriesArray);
                lootTableDetails.add(detailJson);
            }
            json.add("loot_tables", lootTablesArray);
            json.add("loot_table_details", lootTableDetails);
            JsonArray storedItemsArray = new JsonArray();
            storedItems.stream().sorted(String.CASE_INSENSITIVE_ORDER).forEach(storedItemsArray::add);
            json.add("stored_items", storedItemsArray);
            JsonArray itemStacksArray = new JsonArray();
            for (StructureIndexCache.ItemStackSnapshot snapshot : storedItemStacks.values()) {
                JsonObject stackJson = new JsonObject();
                stackJson.addProperty("item_id", snapshot.itemId != null ? snapshot.itemId : "");
                stackJson.addProperty("stack_tag", snapshot.stackTag != null ? snapshot.stackTag : "");
                itemStacksArray.add(stackJson);
            }
            json.add("item_stacks", itemStacksArray);
            JsonArray itemsArray = new JsonArray();
            itemIds.stream().sorted(String.CASE_INSENSITIVE_ORDER).forEach(itemsArray::add);
            json.add("items", itemsArray);
            return json;
        }

        private static JsonArray toLootTextJson(List<StructureIndexCache.LootTextEntry> notes) {
            JsonArray array = new JsonArray();
            if (notes == null || notes.isEmpty()) {
                return array;
            }
            for (StructureIndexCache.LootTextEntry note : notes) {
                if (note == null || note.translationKey == null || note.translationKey.isBlank()) {
                    continue;
                }
                JsonObject json = new JsonObject();
                json.addProperty("translation_key", note.translationKey);
                JsonArray args = new JsonArray();
                if (note.args != null) {
                    note.args.forEach(args::add);
                }
                json.add("args", args);
                array.add(json);
            }
            return array;
        }
    }

    private static List<ResourceKey<Level>> collectOrderedDimensions(MinecraftServer server, List<StructureTarget> targets) {
        LinkedHashSet<ResourceKey<Level>> candidates = new LinkedHashSet<>();
        for (StructureTarget target : targets) {
            if (target != null && target.candidateLevels() != null) {
                candidates.addAll(target.candidateLevels());
            }
        }
        LinkedHashSet<ResourceKey<Level>> ordered = new LinkedHashSet<>();
        addIfPresent(server, candidates, ordered, Level.OVERWORLD);
        addIfPresent(server, candidates, ordered, Level.NETHER);
        addIfPresent(server, candidates, ordered, Level.END);
        for (ServerLevel level : server.getAllLevels()) {
            addIfPresent(server, candidates, ordered, level.dimension());
        }
        return List.copyOf(ordered);
    }

    private static void addIfPresent(MinecraftServer server, Set<ResourceKey<Level>> candidates, Set<ResourceKey<Level>> ordered, ResourceKey<Level> key) {
        if (key != null && candidates.contains(key) && server.getLevel(key) != null) {
            ordered.add(key);
        }
    }

    private static String createRunId() {
        return LocalDateTime.now().format(RUN_ID_FORMAT) + "_" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x10000)).toLowerCase(Locale.ROOT);
    }

    private static String formatDuration(long totalSeconds) {
        long safe = Math.max(totalSeconds, 0L);
        return String.format(Locale.ROOT, "%02d:%02d:%02d", safe / 3600L, (safe % 3600L) / 60L, safe % 60L);
    }
}
