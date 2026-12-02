package org.hp.jei_structures.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkAccess.class)
public abstract class ChunkAccessCaptureMixin {

    // 模拟放置阶段在已加载 LevelChunk 上直接落块时，忽略基类 ChunkAccess.markPosForPostProcessing 的无意义警告日志（ProtoChunk 自身覆写不受影响）。
    @Inject(method = "markPosForPostProcessing(Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedPostProcessingWarn(BlockPos pos, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }
}
