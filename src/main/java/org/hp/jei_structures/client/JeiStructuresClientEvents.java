package org.hp.jei_structures.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.hp.jei_structures.JeiStructures;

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

    // 在客户端 tick 中消费当前结构按键。
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            CurrentStructureClientState.handleClientTick();
        }
    }

    // 退出世界或断开服务器时复位客户端结构弹窗去重状态。
    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        CurrentStructureClientState.reset();
    }
}
