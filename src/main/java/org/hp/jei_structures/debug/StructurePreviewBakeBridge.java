package org.hp.jei_structures.debug;

import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.config.JeiStructuresConfig;
import org.jetbrains.annotations.Nullable;

// 服务端采集管理器与客户端离屏烘焙器之间的安全桥接层，避免专用服务端加载任何客户端渲染类。
public final class StructurePreviewBakeBridge {

    public interface ClientBaker {
        void beginSession();

        void submit(DebugStructurePreviewSnapshot snapshot);

        int finishSessionAndFlush(long timeoutMillis);

        void cancelSession();
    }

    private static volatile @Nullable ClientBaker clientBaker;

    private StructurePreviewBakeBridge() {
    }

    public static void registerClientBaker(@Nullable ClientBaker baker) {
        clientBaker = baker;
    }

    public static boolean isPreviewBakingEnabled() {
        return clientBaker != null && JeiStructuresConfig.simCapturePreviews();
    }

    public static void beginSession() {
        ClientBaker baker = clientBaker;
        if (baker == null || !JeiStructuresConfig.simCapturePreviews()) {
            return;
        }
        try {
            baker.beginSession();
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.warn("Failed to start client structure preview baking session", throwable);
        }
    }

    public static void submit(@Nullable DebugStructurePreviewSnapshot snapshot) {
        if (snapshot == null || snapshot.isEmpty()) {
            return;
        }
        ClientBaker baker = clientBaker;
        if (baker == null || !JeiStructuresConfig.simCapturePreviews()) {
            return;
        }
        try {
            baker.submit(snapshot);
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.warn("Failed to submit structure preview snapshot for {}", snapshot.structureId(), throwable);
        }
    }

    public static int finishSessionAndFlush(long timeoutMillis) {
        ClientBaker baker = clientBaker;
        if (baker == null) {
            return 0;
        }
        try {
            return baker.finishSessionAndFlush(timeoutMillis);
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.warn("Failed to flush structure preview baking session", throwable);
            return 0;
        }
    }

    public static void cancelSession() {
        ClientBaker baker = clientBaker;
        if (baker == null) {
            return;
        }
        try {
            baker.cancelSession();
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.debug("Failed to cancel structure preview baking session", throwable);
        }
    }
}
