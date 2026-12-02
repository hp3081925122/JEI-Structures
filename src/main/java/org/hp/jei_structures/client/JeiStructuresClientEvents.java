package org.hp.jei_structures.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.hp.jei_structures.JeiStructures;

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
    }

    // 退出当前世界时重置客户端结构追踪状态，避免切档后残留上一存档的提示记录。
    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        CurrentStructureClientState.reset();
    }
}
