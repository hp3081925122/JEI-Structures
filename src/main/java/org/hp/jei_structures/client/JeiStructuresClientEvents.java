package org.hp.jei_structures.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.client.preview.StructurePreviewBaker;
import org.hp.jei_structures.client.preview.StructurePreviewClientStore;
import org.hp.jei_structures.client.preview.StructurePreviewSidePanel;

@EventBusSubscriber(modid = JeiStructures.MODID, value = Dist.CLIENT)
public final class JeiStructuresClientEvents {

    public static final KeyMapping OPEN_CURRENT_STRUCTURE = new KeyMapping(
            "key.jei_structures.open_current_structure",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_K,
            KeyMapping.Category.MISC
    );

    private JeiStructuresClientEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        CurrentStructureClientState.handleClientTick();
        StructurePreviewBaker.tickClient();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onScreenRenderPre(ScreenEvent.Render.Pre event) {
        StructurePreviewSidePanel.onScreenRenderPre(event);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        StructurePreviewSidePanel.onScreenRenderPost(event);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onScreenMouseClickedPre(ScreenEvent.MouseButtonPressed.Pre event) {
        StructurePreviewSidePanel.onScreenMouseClickedPre(event);
    }

    // 退出当前世界时重置客户端结构追踪状态并释放预览纹理与离屏缓冲，避免切档残留。
    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        CurrentStructureClientState.reset();
        StructurePreviewBaker.releaseResourcesOnLogout();
        StructurePreviewClientStore.clearOnLogout();
        StructurePreviewSidePanel.clear();
    }
}
