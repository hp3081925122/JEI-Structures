package org.hp.jei_structures.data;

import org.hp.jei_structures.JeiStructures;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public final class StructureIndexCacheLoader {

    private static final int BINARY_CACHE_FORMAT = 4;
    private static final List<Runnable> CACHE_UPDATE_LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile CachedIndex cached;

    private StructureIndexCacheLoader() {
    }

    // 注册结构索引更新回调，供客户端在采集自动导出后即时刷新 JEI 运行时索引与新增群系。
    public static void registerCacheUpdateListener(Runnable listener) {
        if (listener != null && !CACHE_UPDATE_LISTENERS.contains(listener)) {
            CACHE_UPDATE_LISTENERS.add(listener);
        }
    }

    private static void notifyCacheUpdated() {
        for (Runnable listener : CACHE_UPDATE_LISTENERS) {
            try {
                listener.run();
            } catch (Throwable throwable) {
                JeiStructures.LOGGER.warn("Failed to run structure index cache update listener", throwable);
            }
        }
    }

    public static StructureIndexCache load() {
        Path binaryPath = StructureIndexPaths.getBinaryCachePath();
        long lastModified = getLastModifiedTime(binaryPath);
        CachedIndex snapshot = cached;
        if (snapshot != null && snapshot.sourcePath.equals(binaryPath) && snapshot.lastModified == lastModified) {
            return snapshot.cache;
        }
        synchronized (StructureIndexCacheLoader.class) {
            snapshot = cached;
            if (snapshot == null || !snapshot.sourcePath.equals(binaryPath) || snapshot.lastModified != lastModified) {
                StructureIndexCache loaded = loadBinaryCache(binaryPath);
                cached = new CachedIndex(loaded, binaryPath, getLastModifiedTime(binaryPath));
            }
            return cached.cache;
        }
    }

    // 判断当前整合包是否已有采集过的结构信息（兼容旧版随整合包分发的成品缓存与本地 exports 采集记录）。
    public static boolean hasCapturedStructureData() {
        StructureIndexCache cache = load();
        if (cache != null) {
            if (cache.hasCapturedData) {
                return true;
            }
            if (cache.structures != null) {
                for (StructureIndexCache.StructureEntry entry : cache.structures) {
                    if (entry == null) {
                        continue;
                    }
                    if (hasExportLootBinding(entry.containers)
                            || hasExportLootBinding(entry.suspiciousBlocks)
                            || hasExportLootBinding(entry.manualLootBindings)) {
                        return true;
                    }
                }
            }
        }
        return hasLocalExportJsonFiles(StructureBindingPaths.getExportsRoot());
    }

    private static boolean hasExportLootBinding(List<StructureIndexCache.LootBinding> bindings) {
        if (bindings == null || bindings.isEmpty()) {
            return false;
        }
        for (StructureIndexCache.LootBinding binding : bindings) {
            if (binding != null && binding.templateId != null && binding.templateId.startsWith("exports:")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasLocalExportJsonFiles(Path root) {
        if (root == null || !Files.isDirectory(root)) {
            return false;
        }
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .anyMatch(path -> isExportBindingPath(root, path));
        } catch (Exception exception) {
            JeiStructures.LOGGER.warn("Failed to inspect local structure export directory: {}", root, exception);
            return false;
        }
    }

    private static boolean isExportBindingPath(Path root, Path path) {
        Path relative = root.relativize(path);
        for (int index = 0; index < relative.getNameCount() - 1; index++) {
            String segment = relative.getName(index).toString();
            if ("structure_to_mobs".equals(segment) || "structure_loot_bindings".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    public static synchronized void writeExportedCache(StructureIndexCache cache) {
        if (cache == null || cache.version != StructureIndexCache.CURRENT_VERSION) {
            return;
        }
        Path binaryPath = StructureIndexPaths.getBinaryCachePath();
        Path temporaryPath = binaryPath.resolveSibling(binaryPath.getFileName() + ".tmp");
        cache.compactLootTables();
        try {
            Files.createDirectories(binaryPath.getParent());
            try (ObjectOutputStream output = new ObjectOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(temporaryPath))))) {
                output.writeInt(BINARY_CACHE_FORMAT);
                output.writeObject(cache);
            }
            try {
                Files.move(temporaryPath, binaryPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporaryPath, binaryPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception exception) {
            JeiStructures.LOGGER.error("Failed to write structure index binary cache: {}", binaryPath, exception);
            try {
                Files.deleteIfExists(temporaryPath);
            } catch (Exception ignored) {
            }
            return;
        } finally {
            cache.prepareRuntimeLootTables();
        }
        cached = new CachedIndex(cache, binaryPath, getLastModifiedTime(binaryPath));
        JeiStructures.LOGGER.info("Saved compressed structure index: structures={}, uniqueLootTables={}, file={}", cache.structures.size(), cache.lootTableDetails.size(), binaryPath);
        notifyCacheUpdated();
    }

    private static StructureIndexCache loadBinaryCache(Path binaryPath) {
        if (!Files.exists(binaryPath)) {
            JeiStructures.LOGGER.warn("Structure index binary cache is missing: {}", binaryPath);
            return new StructureIndexCache();
        }
        long startedAt = System.nanoTime();
        try (ObjectInputStream input = new ObjectInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(binaryPath))))) {
            if (input.readInt() != BINARY_CACHE_FORMAT) {
                JeiStructures.LOGGER.warn("Structure index binary cache format mismatch: {}", binaryPath);
                return new StructureIndexCache();
            }
            Object value = input.readObject();
            if (value instanceof StructureIndexCache cache && cache.prepareRuntimeLootTables()) {
                JeiStructures.LOGGER.info("Loaded {} structure index entries from binary cache in {} ms", cache.structures.size(), Duration.ofNanos(System.nanoTime() - startedAt).toMillis());
                return cache;
            }
        } catch (Exception exception) {
            JeiStructures.LOGGER.error("Failed to read structure index binary cache: {}", binaryPath, exception);
            return new StructureIndexCache();
        }
        JeiStructures.LOGGER.warn("Structure index binary cache has an unsupported payload: {}", binaryPath);
        return new StructureIndexCache();
    }

    private static long getLastModifiedTime(Path path) {
        try {
            return Files.exists(path) ? Files.getLastModifiedTime(path).toMillis() : 0L;
        } catch (IOException exception) {
            JeiStructures.LOGGER.error("Failed to read structure index cache timestamp: {}", path, exception);
            return -1L;
        }
    }

    private record CachedIndex(StructureIndexCache cache, Path sourcePath, long lastModified) {
    }
}
