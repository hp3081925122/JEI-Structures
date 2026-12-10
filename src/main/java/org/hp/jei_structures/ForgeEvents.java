package org.hp.jei_structures;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.hp.jei_structures.command.StructureExportCommands;
import org.hp.jei_structures.config.JeiStructuresConfig;
import org.hp.jei_structures.data.StructureIndexCache;
import org.hp.jei_structures.data.StructureIndexCacheLoader;
import org.hp.jei_structures.debug.DebugCaptureChunkTickets;
import org.hp.jei_structures.debug.DebugCaptureOptimizationGuard;
import org.hp.jei_structures.debug.DebugCaptureStallWatchdog;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.hp.jei_structures.debug.DebugStructureCheckConcurrency;
import org.hp.jei_structures.debug.DebugStructureSimulateCaptureManager;
import org.hp.jei_structures.debug.StructureCaptureEntityFilter;
import org.hp.jei_structures.export.StructureIndexExporter;
import org.hp.jei_structures.tracker.CurrentStructureTracker;

import java.nio.file.Path;

@Mod.EventBusSubscriber(modid = JeiStructures.MODID)
public final class ForgeEvents {

    private ForgeEvents() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        StructureExportCommands.register(event.getDispatcher());
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        DebugCaptureStallWatchdog.markProgress();
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        DebugStructureCheckConcurrency.tickPendingDisable();
        DebugStructureSimulateCaptureManager.tick(event.getServer());
        CurrentStructureTracker.tick(event.getServer());
    }

    // 在服务器启动完成后，仅在结构索引没有有效内容时执行基础导出。
    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        StructureIndexCache cache = StructureIndexCacheLoader.load();
        if (cache.structures != null && !cache.structures.isEmpty()) {
            return;
        }
        try {
            Path path = StructureIndexExporter.export(event.getServer());
            JeiStructures.LOGGER.info("Automatic structure index export completed: {}", path);
        } catch (Exception exception) {
            JeiStructures.LOGGER.error("Automatic structure index export failed", exception);
        }
    }

    // 服务器停止后统一复位采集相关的全局静态状态，确保同客户端切换存档时零残留。
    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        DebugStructureSimulateCaptureManager.onServerStopped();
        DebugCaptureChunkTickets.resetOnServerStopped();
        CurrentStructureTracker.resetOnServerStopped();
        DebugCaptureTickFreeze.unfreeze();
        DebugCaptureOptimizationGuard.disable();
        DebugCaptureStallWatchdog.stop();
        DebugStructureCheckConcurrency.disable();
    }

    // 整合包尚未采集结构信息时，玩家进入世界统一提示执行采集指令（不限制权限，便于未开作弊的玩家另开测试档执行）。
    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!JeiStructuresConfig.hintUncapturedOnLogin() || StructureIndexCacheLoader.hasCapturedStructureData()) {
            return;
        }
        Component commandComponent = Component.literal("/jei_structures capture all")
                .withStyle(style -> style
                        .withColor(ChatFormatting.AQUA)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/jei_structures capture all"))
                        .withHoverEvent(new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.translatable("jei_structures.hint.uncaptured_command_hover")
                        )));
        player.sendSystemMessage(Component.translatable("jei_structures.hint.uncaptured_on_login", commandComponent)
                .withStyle(ChatFormatting.YELLOW));
    }

    // 在自然生成流程结束前给生物写入可持久化的自然生成标记。
    @SubscribeEvent
    public static void onFinalizeSpawn(MobSpawnEvent.FinalizeSpawn event) {
        MobSpawnType spawnType = event.getSpawnType();
        if (spawnType != MobSpawnType.NATURAL
                && spawnType != MobSpawnType.CHUNK_GENERATION
                && spawnType != MobSpawnType.PATROL
                && spawnType != MobSpawnType.EVENT) {
            return;
        }
        StructureCaptureEntityFilter.markNaturalSpawn(event.getEntity());
    }

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        DebugStructureSimulateCaptureManager.recordJoinedEntity(event.getEntity(), event.getLevel());
    }

    // 局部唤醒探测期间保护临时切回生存态的采集玩家不受到攻击与伤害。
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingAttack(LivingAttackEvent event) {
        if (DebugCaptureTickFreeze.isProtectedPlayer(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingHurt(LivingHurtEvent event) {
        if (DebugCaptureTickFreeze.isProtectedPlayer(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    // 局部唤醒探测期间拦截试验场附近的爆炸，防止 Boss 炸毁试验场区块。
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onExplosionStart(ExplosionEvent.Start event) {
        if (event.getExplosion() != null && DebugCaptureTickFreeze.shouldCancelExplosion(event.getLevel(), event.getExplosion().getPosition())) {
            event.setCanceled(true);
        }
    }
}
