package org.hp.jei_structures.data;

import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;

public final class StructureIndexPaths {

    private StructureIndexPaths() {
    }

    public static Path getBinaryCachePath() {
        return FMLPaths.CONFIGDIR.get().resolve("jei_structures").resolve("structure_index.cache");
    }

    public static Path getCachePath() {
        return FMLPaths.CONFIGDIR.get().resolve("jei_structures").resolve("structure_index.json");
    }

    public static Path getPreviewCachePath() {
        return FMLPaths.CONFIGDIR.get().resolve("jei_structures").resolve("structure_previews.cache");
    }
}

