package org.hp.jei_structures.client.preview;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.data.StructurePreviewArchive;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

// 客户端按需加载的结构外观贴图 LRU 缓存，限制常驻显存数量并在重载/退服时及时释放 DynamicTexture。
@OnlyIn(Dist.CLIENT)
public final class StructurePreviewClientStore {

    private static final int MAX_LOADED_TEXTURES = 32;
    private static final AtomicInteger TEXTURE_SEQ = new AtomicInteger(1);
    private static final Map<String, LoadedPreview> LRU_CACHE = new LinkedHashMap<>(MAX_LOADED_TEXTURES + 4, 0.75F, true);
    private static volatile int revision = 1;

    private StructurePreviewClientStore() {
    }

    public static int getRevision() {
        return revision;
    }

    public static boolean hasPreview(@Nullable String structureId) {
        return StructurePreviewArchive.hasPreview(structureId);
    }

    public static @Nullable LoadedPreview getOrLoad(@Nullable String structureId) {
        if (structureId == null || structureId.isBlank() || !RenderSystem.isOnRenderThread()) {
            return null;
        }
        String key = structureId.trim().toLowerCase(Locale.ROOT);
        LoadedPreview existing = LRU_CACHE.get(key);
        if (existing != null) {
            return existing.isValid() ? existing : null;
        }
        if (!StructurePreviewArchive.hasPreview(key)) {
            return null;
        }
        byte[] pngBytes = StructurePreviewArchive.readPreviewPng(key);
        if (pngBytes == null || pngBytes.length == 0) {
            LRU_CACHE.put(key, LoadedPreview.MISSING);
            return null;
        }
        try (ByteArrayInputStream input = new ByteArrayInputStream(pngBytes)) {
            // 改走 InputStream 路径分配堆外缓冲，避免 NativeImage.read(byte[]) 在大体积 PNG（>64KB）上触发 LWJGL MemoryStack 溢出。
            NativeImage image = NativeImage.read(input);
            int width = image.getWidth();
            int height = image.getHeight();
            DynamicTexture texture = new DynamicTexture(image);
            texture.setFilter(true, false);
            ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                    JeiStructures.MODID,
                    "dynamic_structure_preview/" + TEXTURE_SEQ.getAndIncrement()
            );
            Minecraft.getInstance().getTextureManager().register(location, texture);
            LoadedPreview loaded = new LoadedPreview(location, texture, width, height);
            LRU_CACHE.put(key, loaded);
            evictOverflowOnRenderThread();
            return loaded;
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.warn("Failed to decode structure preview texture for {}", structureId, throwable);
            LRU_CACHE.put(key, LoadedPreview.MISSING);
            return null;
        }
    }

    // 采集新生成预览包后清空旧 GPU 贴图并递增版本号，触发 JEI/EMI 布局热刷新。
    public static void invalidate() {
        revision++;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        if (RenderSystem.isOnRenderThread()) {
            clearTexturesOnRenderThread();
        } else {
            minecraft.execute(StructurePreviewClientStore::clearTexturesOnRenderThread);
        }
    }

    public static void clearOnLogout() {
        invalidate();
        StructurePreviewArchive.close();
    }

    private static void evictOverflowOnRenderThread() {
        if (LRU_CACHE.size() <= MAX_LOADED_TEXTURES) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Iterator<Map.Entry<String, LoadedPreview>> iterator = LRU_CACHE.entrySet().iterator();
        while (LRU_CACHE.size() > MAX_LOADED_TEXTURES && iterator.hasNext()) {
            LoadedPreview evicted = iterator.next().getValue();
            iterator.remove();
            releasePreview(minecraft, evicted);
        }
    }

    private static void clearTexturesOnRenderThread() {
        Minecraft minecraft = Minecraft.getInstance();
        List<LoadedPreview> toRelease = new ArrayList<>(LRU_CACHE.values());
        LRU_CACHE.clear();
        for (LoadedPreview preview : toRelease) {
            releasePreview(minecraft, preview);
        }
    }

    private static void releasePreview(@Nullable Minecraft minecraft, @Nullable LoadedPreview preview) {
        if (preview == null || !preview.isValid()) {
            return;
        }
        try {
            if (minecraft != null && minecraft.getTextureManager() != null) {
                minecraft.getTextureManager().release(preview.location());
            } else {
                preview.texture().close();
            }
        } catch (Throwable ignored) {
        }
    }

    public record LoadedPreview(
            @Nullable ResourceLocation location,
            @Nullable DynamicTexture texture,
            int width,
            int height
    ) {
        private static final LoadedPreview MISSING = new LoadedPreview(null, null, 0, 0);

        public boolean isValid() {
            return location != null && texture != null && width > 0 && height > 0;
        }
    }
}
