package org.hp.jei_structures.config;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class JeiStructuresConfig {

    public static final ModConfigSpec COMMON_SPEC;
    private static final ModConfigSpec.BooleanValue SILENT_CAPTURE_TELEPORT;
    private static final ModConfigSpec.IntValue CAPTURE_CHUNK_LOAD_TIMEOUT_SECONDS;
    private static final ModConfigSpec.IntValue CAPTURE_PREFETCH_STRUCTURES;
    private static final ModConfigSpec.IntValue CAPTURE_LOCATE_THREADS;
    private static final ModConfigSpec.IntValue CAPTURE_LOCATE_TIMEOUT_SECONDS;
    private static final ModConfigSpec.BooleanValue CAPTURE_SKIP_LIGHTING;
    private static final ModConfigSpec.BooleanValue CAPTURE_SKIP_CHUNK_SAVING;
    private static final ModConfigSpec.BooleanValue CAPTURE_SKIP_FEATURES;
    private static final ModConfigSpec.BooleanValue CAPTURE_SKIP_CHUNK_GENERATION_MOBS;
    private static final ModConfigSpec.IntValue SIM_WAKE_PROBE_TICKS;
    private static final ModConfigSpec.IntValue SIM_MAX_PROBE_POINTS;
    private static final ModConfigSpec.IntValue SIM_ROLLS_PER_STRUCTURE;
    private static final ModConfigSpec.BooleanValue SIM_FALLBACK_TO_REAL_LOCATE;
    private static final ModConfigSpec.BooleanValue SIM_TEMPORARY_NORMAL_DIFFICULTY;
    private static final ModConfigSpec.BooleanValue SIM_CAPTURE_PREVIEWS;
    private static final ModConfigSpec.IntValue SIM_PREVIEW_IMAGE_SIZE;
    private static final ModConfigSpec.BooleanValue HINT_UNCAPTURED_ON_LOGIN;
    private static final ModConfigSpec.BooleanValue REDIRECT_EXPORT_TO_CAPTURE_WHEN_UNCAPTURED;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        builder.push("debugCapture");
        SILENT_CAPTURE_TELEPORT = builder
                .comment(
                        "Suppress teleport, chunk, and entity sync packets for the capture player during structure capture.",
                        "采集期间屏蔽采集玩家的传送、区块与实体同步数据包，避免客户端卡顿。"
                )
                .define("silentCaptureTeleport", true);
        CAPTURE_CHUNK_LOAD_TIMEOUT_SECONDS = builder
                .comment(
                        "Seconds to wait for structure chunks. On the first timeout the structure is moved to the end of the queue while its chunks keep loading; on the second timeout it is skipped and recorded as failed.",
                        "等待结构区块加载的最长秒数。第一次超时会把该结构移到队尾，区块继续在后台加载；第二次超时则跳过并记为失败。"
                )
                .defineInRange("chunkLoadTimeoutSeconds", 20, 5, 3600);
        CAPTURE_PREFETCH_STRUCTURES = builder
                .comment(
                        "Number of non-arena structures whose chunks are loaded in advance while the current structure is captured.",
                        "采集当前结构时，提前加载后续多少个非试验场结构的区块。"
                )
                .defineInRange("prefetchStructures", 4, 0, 8);
        CAPTURE_LOCATE_THREADS = builder
                .comment(
                        "Number of structures planned or located concurrently.",
                        "同时规划或回退定位的结构线程数量。"
                )
                .defineInRange("locateThreads", Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 2)), 1, 32);
        CAPTURE_LOCATE_TIMEOUT_SECONDS = builder
                .comment(
                        "Seconds a single fallback real-world structure locate may run before it is cancelled.",
                        "单个结构回退真实世界定位的最长运行秒数，超时后取消。"
                )
                .defineInRange("locateTimeoutSeconds", 25, 5, 600);
        CAPTURE_SKIP_LIGHTING = builder
                .comment(
                        "Skip light propagation for chunks generated during capture. Chunks are saved as unlit and relit when loaded again.",
                        "采集期间跳过新生成区块的光照计算。区块会以未计算光照的状态保存，下次加载时自动重新计算。"
                )
                .define("skipLighting", true);
        CAPTURE_SKIP_CHUNK_SAVING = builder
                .comment(
                        "Do not save proto chunks or captured structure chunks during capture. They will be regenerated later. Only use this in a throwaway capture world.",
                        "采集期间不保存未完成生成的区块和被采集的结构区块，之后会重新生成。仅用于一次性采集存档。"
                )
                .define("skipChunkSaving", true);
        CAPTURE_SKIP_FEATURES = builder
                .comment(
                        "Skip biome features such as trees, ores and lakes for chunks generated during capture. Structure pieces are still placed. These chunks are never saved until the server restarts.",
                        "采集期间跳过新生成区块的普通地物（树、矿石、湖等），结构本身照常放置。这些区块在服务端重启前都不会保存。"
                )
                .define("skipFeatures", true);
        CAPTURE_SKIP_CHUNK_GENERATION_MOBS = builder
                .comment(
                        "Skip biome animals spawned during chunk generation while capturing.",
                        "采集期间跳过区块生成时按群系刷出的动物。"
                )
                .define("skipChunkGenerationMobs", true);
        SIM_WAKE_PROBE_TICKS = builder
                .comment(
                        "Local tick count to advance at each trigger probe point during simulated capture to wake tick/proximity-based bosses and spawners.",
                        "模拟放置采集期间，在每个触发探针点推进的局部游戏刻数量，用于唤醒依赖 Tick 或玩家靠近的 Boss 与刷怪方块。"
                )
                .defineInRange("simWakeProbeTicks", 25, 0, 200);
        SIM_MAX_PROBE_POINTS = builder
                .comment(
                        "Maximum number of clustered trigger probe points to visit per structure during simulated capture.",
                        "模拟放置采集期间，单个结构最多巡游的触发探针点聚类数量。"
                )
                .defineInRange("simMaxProbePoints", 10, 1, 64);
        SIM_ROLLS_PER_STRUCTURE = builder
                .comment(
                        "Number of simulated placements per structure to merge random room/loot variants.",
                        "每个结构在模拟采集时连续放置并合并去重的次数，用于覆盖随机拼图房间。"
                )
                .defineInRange("simRollsPerStructure", 1, 1, 10);
        SIM_FALLBACK_TO_REAL_LOCATE = builder
                .comment(
                        "Fall back to natural structure location when simulated placement cannot generate a valid StructureStart.",
                        "当模拟放置无法生成有效结构起点时，是否自动回退到真实世界定位采集。"
                )
                .define("simFallbackToRealLocate", true);
        SIM_TEMPORARY_NORMAL_DIFFICULTY = builder
                .comment(
                        "Temporarily switch from Peaceful to Normal difficulty during simulated capture so hostile bosses can spawn, then restore.",
                        "若当前存档处于和平难度，模拟采集期间临时切换为普通难度并在结束后恢复，确保敌对 Boss 能正常刷出。"
                )
                .define("simTemporaryNormalDifficulty", true);
        SIM_CAPTURE_PREVIEWS = builder
                .comment(
                        "Bake isometric appearance preview PNGs into config/jei_structures/structure_previews.cache during client-side simulated capture.",
                        "客户端执行模拟采集时，顺手离屏烘焙结构等轴测外观预览图并写入 config/jei_structures/structure_previews.cache。"
                )
                .define("simCapturePreviews", true);
        SIM_PREVIEW_IMAGE_SIZE = builder
                .comment(
                        "Resolution (width and height in pixels) of each baked structure appearance preview image.",
                        "每张离屏烘焙结构外观预览图的分辨率（正方形边长像素）。"
                )
                .defineInRange("simPreviewImageSize", 320, 128, 512);
        HINT_UNCAPTURED_ON_LOGIN = builder
                .comment(
                        "Show a chat reminder to players when joining a world if structure data has not been captured yet.",
                        "当当前整合包尚未采集结构信息时，玩家进入世界是否在聊天栏提示执行 /jei_structures capture all。"
                )
                .define("hintUncapturedOnLogin", true);
        REDIRECT_EXPORT_TO_CAPTURE_WHEN_UNCAPTURED = builder
                .comment(
                        "When running /jei_structures export before any structure data has been captured, automatically run /jei_structures capture all instead.",
                        "防呆机制：若当前尚未采集结构信息，执行 /jei_structures export 时是否默认自动转为执行 /jei_structures capture all。"
                )
                .define("redirectExportToCaptureWhenUncaptured", true);
        builder.pop();
        COMMON_SPEC = builder.build();
    }

    private JeiStructuresConfig() {
    }

    public static boolean silentCaptureTeleport() {
        return SILENT_CAPTURE_TELEPORT.get();
    }

    public static int captureChunkLoadTimeoutSeconds() {
        return CAPTURE_CHUNK_LOAD_TIMEOUT_SECONDS.get();
    }

    public static int capturePrefetchStructures() {
        return CAPTURE_PREFETCH_STRUCTURES.get();
    }

    public static int captureLocateThreads() {
        return CAPTURE_LOCATE_THREADS.get();
    }

    public static int captureLocateTimeoutSeconds() {
        return CAPTURE_LOCATE_TIMEOUT_SECONDS.get();
    }

    public static boolean captureSkipLighting() {
        return CAPTURE_SKIP_LIGHTING.get();
    }

    public static boolean captureSkipChunkSaving() {
        return CAPTURE_SKIP_CHUNK_SAVING.get();
    }

    public static boolean captureSkipFeatures() {
        return CAPTURE_SKIP_FEATURES.get();
    }

    public static boolean captureSkipChunkGenerationMobs() {
        return CAPTURE_SKIP_CHUNK_GENERATION_MOBS.get();
    }

    public static int simWakeProbeTicks() {
        return SIM_WAKE_PROBE_TICKS.get();
    }

    public static int simMaxProbePoints() {
        return SIM_MAX_PROBE_POINTS.get();
    }

    public static int simRollsPerStructure() {
        return SIM_ROLLS_PER_STRUCTURE.get();
    }

    public static boolean simFallbackToRealLocate() {
        return SIM_FALLBACK_TO_REAL_LOCATE.get();
    }

    public static boolean simTemporaryNormalDifficulty() {
        return SIM_TEMPORARY_NORMAL_DIFFICULTY.get();
    }

    public static boolean simCapturePreviews() {
        return !COMMON_SPEC.isLoaded() || SIM_CAPTURE_PREVIEWS.get();
    }

    public static int simPreviewImageSize() {
        return COMMON_SPEC.isLoaded() ? SIM_PREVIEW_IMAGE_SIZE.get() : 320;
    }

    public static boolean hintUncapturedOnLogin() {
        return !COMMON_SPEC.isLoaded() || HINT_UNCAPTURED_ON_LOGIN.get();
    }

    public static boolean redirectExportToCaptureWhenUncaptured() {
        return !COMMON_SPEC.isLoaded() || REDIRECT_EXPORT_TO_CAPTURE_WHEN_UNCAPTURED.get();
    }
}
