package org.hp.jei_structures.debug;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

public final class DebugStructureCaptureWorld {

    private DebugStructureCaptureWorld() {
    }

    public static ChunkCoverage collectStructureChunkCoverage(StructureStart structureStart, BoundingBox fallbackBox) {
        LinkedHashSet<ChunkPos> chunkSet = new LinkedHashSet<>();
        if (structureStart != null) {
            for (StructurePiece piece : structureStart.getPieces()) {
                if (piece == null || piece.getBoundingBox() == null) {
                    continue;
                }
                addBoundingBoxChunks(piece.getBoundingBox(), chunkSet);
            }
        }
        if (chunkSet.isEmpty() && fallbackBox != null) {
            addBoundingBoxChunks(fallbackBox, chunkSet);
        }
        List<ChunkPos> chunks = new ArrayList<>(chunkSet);
        chunks.sort(Comparator.comparingInt((ChunkPos chunkPos) -> chunkPos.x).thenComparingInt(chunkPos -> chunkPos.z));
        return new ChunkCoverage(List.copyOf(chunks));
    }

    private static void addBoundingBoxChunks(BoundingBox box, LinkedHashSet<ChunkPos> chunkSet) {
        int minChunkX = box.minX() >> 4;
        int maxChunkX = box.maxX() >> 4;
        int minChunkZ = box.minZ() >> 4;
        int maxChunkZ = box.maxZ() >> 4;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                chunkSet.add(new ChunkPos(chunkX, chunkZ));
            }
        }
    }

    public record ChunkCoverage(List<ChunkPos> chunks) {
    }
}
