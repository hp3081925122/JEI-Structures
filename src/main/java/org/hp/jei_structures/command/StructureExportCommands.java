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
                .requires(source -> source.hasPermission(2));

        // 保留 /jei_structures export 供修改数据包后快速重导出；未采集时默认防呆转入 /jei_structures capture all。
        root.then(Commands.literal("export")
                .executes(StructureExportCommands::export));
        root.then(DebugCaptureCommands.build());
        dispatcher.register(root);
    }

    private static int export(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        if (JeiStructuresConfig.redirectExportToCaptureWhenUncaptured()
                && !StructureIndexCacheLoader.hasCapturedStructureData()) {
            source.sendSuccess(
                    () -> Component.translatable("jei_structures.command.export.redirect_capture")
                            .withStyle(ChatFormatting.YELLOW),
                    false
            );
            return DebugCaptureCommands.startAllDefault(context);
        }
        try {
            Path path = StructureIndexExporter.export(source.getServer());
            source.sendSuccess(() -> Component.translatable("jei_structures.command.export.success", path), true);
            return 1;
        } catch (Exception exception) {
            String detail = DebugCaptureCommandSupport.buildExceptionDetail(exception);
            JeiStructures.LOGGER.error("JEI Structures export failed", exception);
            source.sendFailure(Component.translatable("jei_structures.command.export.failure", detail));
            return 0;
        }
    }
}
