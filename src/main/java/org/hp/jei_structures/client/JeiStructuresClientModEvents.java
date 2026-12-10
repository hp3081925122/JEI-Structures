package org.hp.jei_structures.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.client.preview.StructurePreviewBaker;

@EventBusSubscriber(modid = JeiStructures.MODID, value = Dist.CLIENT)
public final class JeiStructuresClientModEvents {

    private JeiStructuresClientModEvents() {
    }

    // 客户端初始化时向服务端采集桥接层注册离屏结构外观烘焙器。
    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        StructurePreviewBaker.register();
    }

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(JeiStructuresClientEvents.OPEN_CURRENT_STRUCTURE);
    }
}
