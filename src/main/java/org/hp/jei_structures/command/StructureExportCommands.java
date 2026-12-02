package org.hp.jei_structures.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.config.JeiStructuresConfig;
import org.hp.jei_structures.data.StructureIndexCacheLoader;
import org.hp.jei_structures.export.StructureIndexExporter;

import java.nio.file.Path;

public final class StructureExportCommands {

    private StructureExportCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = Commands.literal("jei_structures")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));

        root.then(Commands.literal("export")
                .executes(StructureExportCommands::export));
        root.then(DebugCaptureCommands.build());
        dispatcher.register(root);
    }

    // 保留给修改数据包或手动整理 exports 的用户使用；若当前尚未采集过结构信息且防呆开关开启，默认转为执行 capture all。
    private static int export(CommandContext<CommandSourceStack> context) {
        if (JeiStructuresConfig.redirectExportToCaptureWhenUncaptured()
                && !StructureIndexCacheLoader.hasCapturedStructureData()) {
            context.getSource().sendSuccess(
                    () -> Component.translatable("jei_structures.command.export.redirect_capture").withStyle(ChatFormatting.YELLOW),
                    false
            );
            return DebugCaptureCommands.startAllDefault(context);
        }
        try {
            Path path = StructureIndexExporter.export(context.getSource().getServer());
            context.getSource().sendSuccess(() -> Component.translatable("jei_structures.command.export.success", path.toString()), true);
            return 1;
        } catch (Exception exception) {
            String detail = DebugCaptureCommandSupport.buildExceptionDetail(exception);
            JeiStructures.LOGGER.error("JEI Structures export failed", exception);
            context.getSource().sendFailure(Component.translatable("jei_structures.command.export.failure", detail));
            return 0;
        }
    }
}
