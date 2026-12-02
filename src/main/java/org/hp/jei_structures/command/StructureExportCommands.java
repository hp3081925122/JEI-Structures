package org.hp.jei_structures.command;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

public final class StructureExportCommands {

    private StructureExportCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = Commands.literal("jei_structures")
                .requires(source -> source.hasPermission(2));

        // 统一使用唯一指令 /jei_structures capture 搜集结构信息并直接导出成品索引。
        root.then(DebugCaptureCommands.build());
        dispatcher.register(root);
    }
}
