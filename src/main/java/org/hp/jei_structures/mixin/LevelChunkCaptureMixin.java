package org.hp.jei_structures.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import org.hp.jei_structures.debug.DebugCaptureOptimizationGuard;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.hp.jei_structures.debug.DebugStructurePreviewCollector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class LevelChunkCaptureMixin {

    // 回滚用的脏区块在入口标记。这里只用真正改变过状态的返回值判断本轮是否落块。
    @Inject(method = "setBlockState", at = @At("RETURN"), remap = false)
    private void jei_structures$confirmBlockChange(BlockPos pos, BlockState state, boolean isMoving, CallbackInfoReturnable<BlockState> ci) {
        if (ci.getReturnValue() != null) {
            DebugCaptureTickFreeze.recordSimulatedBlockChange();
        }
    }

    // 记录模拟放置与局部唤醒期间真正发生方块写入的区块坐标，并在开启外观预览采集时顺手记录结构放置方块。
    @Inject(method = "setBlockState", at = @At("HEAD"), remap = false)
    private void jei_structures$trackSimulatedDirtyChunk(BlockPos pos, BlockState state, boolean isMoving, CallbackInfoReturnable<BlockState> callbackInfo) {
        if (DebugCaptureTickFreeze.isTrackingSimulatedDirtyChunksOnServerThread()) {
            DebugCaptureTickFreeze.markSimulatedDirtyChunk(((LevelChunk) (Object) this).getPos().toLong());
            if (DebugStructurePreviewCollector.isRecordingOnServerThread()) {
                DebugStructurePreviewCollector.recordPlacedBlock(pos, state);
            }
        }
    }

    // 模拟放置且开启跳光照时，跳过逐块光照属性比对与天空光高度表维护，省去无意义的光照元数据开销。
    @Redirect(
            method = "setBlockState",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/lighting/LightEngine;hasDifferentLightProperties(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)Z"
            ),
            require = 0,
            remap = false
    )
    private boolean jei_structures$skipSimulatedLightPropertyCheck(BlockGetter level, BlockPos pos, BlockState oldState, BlockState newState) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread() && DebugCaptureOptimizationGuard.shouldSkipLighting()) {
            return false;
        }
        return LightEngine.hasDifferentLightProperties(level, pos, oldState, newState);
    }

    // 模拟放置且开启跳光照时，跳过空段状态变更通知光照引擎。
    @Redirect(
            method = "setBlockState",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;updateSectionStatus(Lnet/minecraft/core/BlockPos;Z)V"
            ),
            require = 0,
            remap = false
    )
    private void jei_structures$skipSimulatedSectionLightStatus(LevelLightEngine lightEngine, BlockPos pos, boolean isEmpty) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread() && DebugCaptureOptimizationGuard.shouldSkipLighting()) {
            return;
        }
        lightEngine.updateSectionStatus(pos, isEmpty);
    }
}
