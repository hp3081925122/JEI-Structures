package org.hp.jei_structures.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.jei.JeiStructuresPlugin;

import java.util.HashSet;
import java.util.Set;

public final class CurrentStructureClientState {

    private static String currentStructureId = "";
    private static final Set<String> shownToastStructureIds = new HashSet<>();

    private CurrentStructureClientState() {
    }

    public static void updateCurrentStructure(String structureId) {
        currentStructureId = structureId == null ? "" : structureId;
        boolean showToast = !currentStructureId.isBlank() && shownToastStructureIds.add(currentStructureId);
        JeiStructures.LOGGER.debug("Updated current structure client state: structure={}, showToast={}", currentStructureId, showToast);
        if (showToast) {
            CurrentStructureToast.show(currentStructureId);
        }
    }

    // 退出世界或断开服务器时清理客户端结构追踪状态与已展示弹窗集合。
    public static void reset() {
        currentStructureId = "";
        shownToastStructureIds.clear();
    }

    public static void handleClientTick() {
        while (JeiStructuresClientEvents.OPEN_CURRENT_STRUCTURE.consumeClick()) {
            if (currentStructureId.isBlank()) {
                continue;
            }
            if (!JeiStructuresPlugin.openStructureRecipe(currentStructureId)) {
                Minecraft minecraft = Minecraft.getInstance();
                if (minecraft.player != null) {
                    minecraft.player.sendOverlayMessage(Component.translatable("jei_structures.toast.jei_unavailable").withStyle(ChatFormatting.RED));
                }
            }
        }
    }
}
