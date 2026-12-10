package org.hp.jei_structures.data;

import net.neoforged.fml.loading.FMLPaths;

import java.nio.file.Path;

public final class StructureIndexPaths {

    private StructureIndexPaths() {
    }

    public static Path getJsonPath() {
        return FMLPaths.CONFIGDIR.get().resolve("jei_structures").resolve("structure_index.json");
    }

    public static Path getBinaryCachePath() {
        return FMLPaths.CONFIGDIR.get().resolve("jei_structures").resolve("structure_index.cache");
    }

    // 独立可选的结构外观预览压缩包（与核心索引分离，避免拖慢启动与网络同步）。
    public static Path getPreviewCachePath() {
        return FMLPaths.CONFIGDIR.get().resolve("jei_structures").resolve("structure_previews.cache");
    }
}
