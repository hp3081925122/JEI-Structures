package org.hp.jei_structures.data;

import org.hp.jei_structures.JeiStructures;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

// 管理独立的结构外观预览包（STORED 模式 ZIP，支持单条按需随机读取与增量合并写出）。
public final class StructurePreviewArchive {

    private static final Object LOCK = new Object();
    private static Path cachedPath;
    private static long cachedLastModified = Long.MIN_VALUE;
    private static long cachedFileSize = -1L;
    private static ZipFile openZipFile;
    private static Set<String> indexedEntryNames = Set.of();

    private StructurePreviewArchive() {
    }

    // 将结构 ID 映射为归档内规范路径（如 minecraft:trial_chambers -> minecraft/trial_chambers.png）。
    public static @Nullable String toEntryName(@Nullable String structureId) {
        if (structureId == null || structureId.isBlank()) {
            return null;
        }
        String trimmed = structureId.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        String namespace = colon >= 0 ? trimmed.substring(0, colon) : "minecraft";
        String path = colon >= 0 ? trimmed.substring(colon + 1) : trimmed;
        String safeNs = sanitizeSegment(namespace);
        String safePath = sanitizePath(path);
        if (safeNs.isEmpty() || safePath.isEmpty()) {
            return null;
        }
        return safeNs + "/" + safePath + ".png";
    }

    public static boolean hasPreview(@Nullable String structureId) {
        String entryName = toEntryName(structureId);
        if (entryName == null) {
            return false;
        }
        synchronized (LOCK) {
            ensureIndexLoadedLocked();
            return indexedEntryNames.contains(entryName);
        }
    }

    public static int getPreviewCount() {
        synchronized (LOCK) {
            ensureIndexLoadedLocked();
            return indexedEntryNames.size();
        }
    }

    public static byte @Nullable [] readPreviewPng(@Nullable String structureId) {
        String entryName = toEntryName(structureId);
        if (entryName == null) {
            return null;
        }
        synchronized (LOCK) {
            ensureIndexLoadedLocked();
            if (openZipFile == null || !indexedEntryNames.contains(entryName)) {
                return null;
            }
            ZipEntry entry = openZipFile.getEntry(entryName);
            if (entry == null) {
                return null;
            }
            try (InputStream input = openZipFile.getInputStream(entry)) {
                return input.readAllBytes();
            } catch (IOException exception) {
                JeiStructures.LOGGER.warn("Failed to read structure preview entry {} from archive", entryName, exception);
                return null;
            }
        }
    }

    // 将本轮新烘焙的预览图增量合并进 structure_previews.cache，保留既有未覆盖结构的预览图。
    public static int mergeAndSave(Map<String, byte[]> newPreviewsByStructureId) {
        if (newPreviewsByStructureId == null || newPreviewsByStructureId.isEmpty()) {
            return 0;
        }
        Map<String, byte[]> merged = new LinkedHashMap<>();
        Path archivePath = StructureIndexPaths.getPreviewCachePath();
        synchronized (LOCK) {
            closeOpenZipLocked();
            if (Files.isRegularFile(archivePath)) {
                try (ZipFile existing = new ZipFile(archivePath.toFile())) {
                    Enumeration<? extends ZipEntry> entries = existing.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        if (entry.isDirectory() || !entry.getName().endsWith(".png")) {
                            continue;
                        }
                        try (InputStream input = existing.getInputStream(entry)) {
                            byte[] bytes = input.readAllBytes();
                            if (bytes.length > 0) {
                                merged.put(entry.getName(), bytes);
                            }
                        }
                    }
                } catch (IOException exception) {
                    JeiStructures.LOGGER.warn("Failed to read existing structure previews archive before merging: {}", archivePath, exception);
                }
            }
            int addedOrUpdated = 0;
            for (Map.Entry<String, byte[]> entry : newPreviewsByStructureId.entrySet()) {
                String entryName = toEntryName(entry.getKey());
                byte[] pngBytes = entry.getValue();
                if (entryName == null || pngBytes == null || pngBytes.length == 0) {
                    continue;
                }
                merged.put(entryName, pngBytes);
                addedOrUpdated++;
            }
            if (merged.isEmpty()) {
                return 0;
            }
            Path tempPath = archivePath.resolveSibling(archivePath.getFileName() + ".tmp");
            try {
                Files.createDirectories(archivePath.getParent());
                try (ZipOutputStream zipOut = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tempPath)))) {
                    zipOut.setMethod(ZipOutputStream.STORED);
                    CRC32 crc = new CRC32();
                    for (Map.Entry<String, byte[]> entry : merged.entrySet()) {
                        byte[] data = entry.getValue();
                        crc.reset();
                        crc.update(data);
                        ZipEntry zipEntry = new ZipEntry(entry.getKey());
                        zipEntry.setMethod(ZipEntry.STORED);
                        zipEntry.setSize(data.length);
                        zipEntry.setCompressedSize(data.length);
                        zipEntry.setCrc(crc.getValue());
                        zipOut.putNextEntry(zipEntry);
                        zipOut.write(data);
                        zipOut.closeEntry();
                    }
                }
                try {
                    Files.move(tempPath, archivePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(tempPath, archivePath, StandardCopyOption.REPLACE_EXISTING);
                }
                cachedLastModified = Long.MIN_VALUE;
                cachedFileSize = -1L;
                ensureIndexLoadedLocked();
                JeiStructures.LOGGER.info(
                        "Saved structure preview archive: updated={}, total={}, file={}",
                        addedOrUpdated,
                        merged.size(),
                        archivePath
                );
                return addedOrUpdated;
            } catch (IOException exception) {
                JeiStructures.LOGGER.error("Failed to write structure preview archive: {}", archivePath, exception);
                try {
                    Files.deleteIfExists(tempPath);
                } catch (IOException ignored) {
                }
                return 0;
            }
        }
    }

    public static void close() {
        synchronized (LOCK) {
            closeOpenZipLocked();
            indexedEntryNames = Set.of();
            cachedLastModified = Long.MIN_VALUE;
            cachedFileSize = -1L;
        }
    }

    private static void ensureIndexLoadedLocked() {
        Path archivePath = StructureIndexPaths.getPreviewCachePath();
        if (!Files.isRegularFile(archivePath)) {
            closeOpenZipLocked();
            cachedPath = archivePath;
            cachedLastModified = 0L;
            cachedFileSize = 0L;
            indexedEntryNames = Set.of();
            return;
        }
        long lastModified;
        long fileSize;
        try {
            lastModified = Files.getLastModifiedTime(archivePath).toMillis();
            fileSize = Files.size(archivePath);
        } catch (IOException exception) {
            return;
        }
        if (openZipFile != null && archivePath.equals(cachedPath) && lastModified == cachedLastModified && fileSize == cachedFileSize) {
            return;
        }
        closeOpenZipLocked();
        cachedPath = archivePath;
        cachedLastModified = lastModified;
        cachedFileSize = fileSize;
        try {
            ZipFile zip = new ZipFile(archivePath.toFile());
            Set<String> names = new HashSet<>();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().endsWith(".png")) {
                    names.add(entry.getName());
                }
            }
            openZipFile = zip;
            indexedEntryNames = Collections.unmodifiableSet(names);
        } catch (IOException exception) {
            JeiStructures.LOGGER.warn("Failed to open structure preview archive: {}", archivePath, exception);
            indexedEntryNames = Set.of();
        }
    }

    private static void closeOpenZipLocked() {
        if (openZipFile != null) {
            try {
                openZipFile.close();
            } catch (IOException ignored) {
            }
            openZipFile = null;
        }
    }

    private static String sanitizeSegment(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-' || ch == '.') {
                builder.append(ch);
            } else {
                builder.append('_');
            }
        }
        return builder.toString();
    }

    private static String sanitizePath(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-' || ch == '.' || ch == '/') {
                builder.append(ch);
            } else {
                builder.append('_');
            }
        }
        String result = builder.toString();
        while (result.startsWith("/")) {
            result = result.substring(1);
        }
        return result.replace("..", "_");
    }
}
