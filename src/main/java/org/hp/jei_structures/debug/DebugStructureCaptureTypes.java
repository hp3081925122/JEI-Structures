package org.hp.jei_structures.debug;

import net.minecraft.resources.ResourceLocation;

import java.nio.file.Path;

public final class DebugStructureCaptureTypes {

    private DebugStructureCaptureTypes() {
    }

    public record StartResult(State state, Path outputRoot, int structureCount, ResourceLocation missingId) {

        public static StartResult started(Path outputRoot, int structureCount) {
            return new StartResult(State.STARTED, outputRoot, structureCount, null);
        }

        public static StartResult busy() {
            return new StartResult(State.BUSY, null, 0, null);
        }

        public static StartResult empty() {
            return new StartResult(State.EMPTY, null, 0, null);
        }

        public static StartResult missing(ResourceLocation missingId) {
            return new StartResult(State.MISSING, null, 0, missingId);
        }

        public enum State {
            STARTED,
            BUSY,
            EMPTY,
            MISSING
        }
    }

    public record StopResult(boolean active, Path outputRoot) {

        public static StopResult idle() {
            return new StopResult(false, null);
        }

        public static StopResult active(Path outputRoot) {
            return new StopResult(true, outputRoot);
        }
    }

    public record StatusSnapshot(
            boolean active,
            String structureId,
            int capturedCount,
            int captureTotalCount,
            String phase,
            String dimensionId,
            int dimensionIndex,
            int dimensionCount,
            int dimensionCaptureCompleted,
            int dimensionCaptureTotal,
            Path outputRoot,
            long elapsedSeconds
    ) {

        public static StatusSnapshot idle() {
            return new StatusSnapshot(false, "", 0, 0, "", "", 0, 0, 0, 0, null, 0L);
        }
    }
}
