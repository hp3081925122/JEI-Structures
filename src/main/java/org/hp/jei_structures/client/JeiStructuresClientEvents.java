package org.hp.jei_structures.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.client.preview.StructurePreviewBaker;
import org.hp.jei_structures.client.preview.StructurePreviewClientStore;
import org.hp.jei_structures.client.preview.StructurePreviewSidePanel;

@Mod.EventBusSubscriber(modid = JeiStructures.MODID, value = Dist.CLIENT)
public final class JeiStructuresClientEvents {

    public static final KeyMapping OPEN_CURRENT_STRUCTURE = new KeyMapping(
            "key.jei_structures.open_current_structure",
            InputConstants.Type.KEYSYM,
            InputConstants.KEY_K,
            "key.categories.jei_structures"
    );

    private JeiStructuresClientEvents() {
    }

    // 在客户端 tick 中消费当前结构按键并驱动离屏外观烘焙队列。
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            CurrentStructureClientState.handleClientTick();
            StructurePreviewBaker.tickClient();
        }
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

    // 退出世界或断开服务器时复位客户端结构弹窗去重状态并释放预览纹理与离屏缓冲。
    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        CurrentStructureClientState.reset();
        StructurePreviewBaker.releaseResourcesOnLogout();
        StructurePreviewClientStore.clearOnLogout();
        StructurePreviewSidePanel.clear();
    }
}
