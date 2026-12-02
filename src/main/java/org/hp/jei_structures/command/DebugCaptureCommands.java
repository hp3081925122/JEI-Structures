package org.hp.jei_structures.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.hp.jei_structures.debug.DebugStructureCaptureSupport;
import org.hp.jei_structures.debug.DebugStructureCaptureTypes;
import org.hp.jei_structures.debug.DebugStructureSimulateCaptureManager;

// 注册结构信息搜集与自动成品导出指令：/jei_structures capture。
final class DebugCaptureCommands {

    private DebugCaptureCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> build() {
        var capture = Commands.literal("capture")
                .executes(ctx -> startAll(ctx, null, false, null, null));
        capture.then(Commands.literal("all")
                .executes(ctx -> startAll(ctx, null, false, null, null))
                .then(Commands.literal("exclude_mod")
                        .then(Commands.argument(DebugCaptureCommandSupport.ARG_EXCLUDE_MOD_ID, StringArgumentType.word())
                                .suggests(DebugCaptureCommandSupport.MOD_ID_SUGGESTIONS)
                                .executes(ctx -> startAll(ctx, null, false, StringArgumentType.getString(ctx, DebugCaptureCommandSupport.ARG_EXCLUDE_MOD_ID), null))))
                .then(Commands.literal("exclude_dimension")
                        .then(Commands.argument(DebugCaptureCommandSupport.ARG_EXCLUDE_DIMENSION_ID, ResourceLocationArgument.id())
                                .suggests(DebugCaptureCommandSupport.DIMENSION_ID_SUGGESTIONS)
                                .executes(ctx -> startAll(ctx, null, false, null, ResourceLocationArgument.getId(ctx, DebugCaptureCommandSupport.ARG_EXCLUDE_DIMENSION_ID))))));
        capture.then(Commands.literal("dimension")
                .then(Commands.argument("dimension_id", ResourceLocationArgument.id())
                        .suggests(DebugCaptureCommandSupport.DIMENSION_ID_SUGGESTIONS)
                        .executes(ctx -> startAll(ctx, ResourceLocationArgument.getId(ctx, "dimension_id"), false, null, null))));
        capture.then(Commands.literal("mod")
                .then(Commands.argument("mod_id", StringArgumentType.word())
                        .suggests(DebugCaptureCommandSupport.MOD_ID_SUGGESTIONS)
                        .executes(ctx -> startMod(ctx, false, null))
                        .then(Commands.literal("dimension")
                                .then(Commands.argument("dimension_id", ResourceLocationArgument.id())
                                        .suggests(DebugCaptureCommandSupport.DIMENSION_ID_SUGGESTIONS)
                                        .executes(ctx -> startMod(ctx, false, ResourceLocationArgument.getId(ctx, "dimension_id")))))));
        capture.then(Commands.literal("remaining")
                .executes(ctx -> startAll(ctx, null, true, null, null))
                .then(Commands.literal("dimension")
                        .then(Commands.argument("dimension_id", ResourceLocationArgument.id())
                                .suggests(DebugCaptureCommandSupport.DIMENSION_ID_SUGGESTIONS)
                                .executes(ctx -> startAll(ctx, ResourceLocationArgument.getId(ctx, "dimension_id"), true, null, null))))
                .then(Commands.literal("mod")
                        .then(Commands.argument("mod_id", StringArgumentType.word())
                                .suggests(DebugCaptureCommandSupport.MOD_ID_SUGGESTIONS)
                                .executes(ctx -> startMod(ctx, true, null))
                                .then(Commands.literal("dimension")
                                        .then(Commands.argument("dimension_id", ResourceLocationArgument.id())
                                                .suggests(DebugCaptureCommandSupport.DIMENSION_ID_SUGGESTIONS)
                                                .executes(ctx -> startMod(ctx, true, ResourceLocationArgument.getId(ctx, "dimension_id"))))))));
        capture.then(Commands.literal("structure")
                .then(Commands.argument("structure_id", ResourceLocationArgument.id())
                        .suggests(DebugCaptureCommandSupport.STRUCTURE_ID_SUGGESTIONS)
                        .executes(ctx -> startStructure(ctx, null))
                        .then(Commands.literal("dimension")
                                .then(Commands.argument("dimension_id", ResourceLocationArgument.id())
                                        .suggests(DebugCaptureCommandSupport.DIMENSION_ID_SUGGESTIONS)
                                        .executes(ctx -> startStructure(ctx, ResourceLocationArgument.getId(ctx, "dimension_id")))))));
        capture.then(Commands.literal("status").executes(DebugCaptureCommands::status));
        capture.then(Commands.literal("stop").executes(DebugCaptureCommands::stop));
        return capture;
    }

    static int startAllDefault(CommandContext<CommandSourceStack> context) {
        return startAll(context, null, false, null, null);
    }

    private static int startAll(CommandContext<CommandSourceStack> context, ResourceLocation dimensionId, boolean skipReported, String excludedMod, ResourceLocation excludedDim) {
        ServerPlayer player = DebugCaptureCommandSupport.requirePlayer(context.getSource());
        if (player == null) {
            return 0;
        }
        try {
            return DebugCaptureCommandSupport.handleDebugCaptureStart(
                    context.getSource(),
                    DebugStructureSimulateCaptureManager.startAll(player, dimensionId, skipReported, excludedMod, excludedDim)
            );
        } catch (Exception exception) {
            return DebugCaptureCommandSupport.handleDebugCaptureException(context.getSource(), exception);
        }
    }

    private static int startMod(CommandContext<CommandSourceStack> context, boolean skipReported, ResourceLocation dimensionId) {
        ServerPlayer player = DebugCaptureCommandSupport.requirePlayer(context.getSource());
        if (player == null) {
            return 0;
        }
        try {
            return DebugCaptureCommandSupport.handleDebugCaptureStart(
                    context.getSource(),
                    DebugStructureSimulateCaptureManager.startByNamespace(player, StringArgumentType.getString(context, "mod_id"), dimensionId, skipReported)
            );
        } catch (Exception exception) {
            return DebugCaptureCommandSupport.handleDebugCaptureException(context.getSource(), exception);
        }
    }

    private static int startStructure(CommandContext<CommandSourceStack> context, ResourceLocation dimensionId) {
        ServerPlayer player = DebugCaptureCommandSupport.requirePlayer(context.getSource());
        if (player == null) {
            return 0;
        }
        try {
            return DebugCaptureCommandSupport.handleDebugCaptureStart(
                    context.getSource(),
                    DebugStructureSimulateCaptureManager.startSingle(player, ResourceLocationArgument.getId(context, "structure_id"), dimensionId)
            );
        } catch (Exception exception) {
            return DebugCaptureCommandSupport.handleDebugCaptureException(context.getSource(), exception);
        }
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        DebugStructureCaptureTypes.StatusSnapshot snapshot = DebugStructureSimulateCaptureManager.getStatus();
        if (!snapshot.active()) {
            context.getSource().sendSuccess(() -> Component.translatable("jei_structures.command.debug_capture.status.idle"), false);
            return 1;
        }
        context.getSource().sendSuccess(() -> Component.translatable(
                "jei_structures.command.debug_capture.status.sim_active",
                DebugStructureCaptureSupport.getStructureDisplayComponent(snapshot.structureId()),
                snapshot.capturedCount(),
                snapshot.captureTotalCount(),
                Component.translatable(snapshot.phase()),
                String.valueOf(snapshot.dimensionId()),
                snapshot.dimensionIndex(),
                snapshot.dimensionCount(),
                snapshot.dimensionCaptureCompleted(),
                snapshot.dimensionCaptureTotal(),
                DebugCaptureCommandSupport.formatDuration(snapshot.elapsedSeconds()),
                String.valueOf(snapshot.outputRoot())
        ), false);
        return 1;
    }

    private static int stop(CommandContext<CommandSourceStack> context) {
        DebugStructureCaptureTypes.StopResult result = DebugStructureSimulateCaptureManager.requestStop();
        if (!result.active()) {
            context.getSource().sendFailure(Component.translatable("jei_structures.command.debug_capture.stop.idle"));
            return 0;
        }
        context.getSource().sendSuccess(() -> Component.translatable("jei_structures.command.debug_capture.stop.requested", String.valueOf(result.outputRoot())), true);
        return 1;
    }
}
