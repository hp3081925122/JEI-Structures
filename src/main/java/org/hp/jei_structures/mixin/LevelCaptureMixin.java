package org.hp.jei_structures.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
public abstract class LevelCaptureMixin {

    // 模拟放置结构落块期间跳过邻居通知、形状级联、客户端同步、POI 与事件状态回调（onPlace 与方块实体创建已在 LevelChunk.setBlockState 中完成）。
    @Inject(method = "markAndNotifyBlock", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedMarkAndNotify(
            BlockPos pos,
            @Nullable LevelChunk chunk,
            BlockState oldState,
            BlockState newState,
            int flags,
            int recursionLeft,
            CallbackInfo callbackInfo
    ) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    // 采集冻结与唤醒期间，防止第三方模组事件或实体 AI 读取未加载远方区块导致主线程同步阻塞生成地形。
    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$guardUnloadedBlockState(BlockPos pos, CallbackInfoReturnable<BlockState> callbackInfo) {
        if (!DebugCaptureTickFreeze.isFrozenOnServerThread()
                || DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()
                || !((Object) this instanceof ServerLevel serverLevel)) {
            return;
        }
        if (serverLevel.isOutsideBuildHeight(pos)) {
            callbackInfo.setReturnValue(Blocks.VOID_AIR.defaultBlockState());
            return;
        }
        LevelChunk chunk = serverLevel.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) {
            callbackInfo.setReturnValue(Blocks.VOID_AIR.defaultBlockState());
            return;
        }
        callbackInfo.setReturnValue(chunk.getBlockState(pos));
    }

    @Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$guardUnloadedFluidState(BlockPos pos, CallbackInfoReturnable<FluidState> callbackInfo) {
        if (!DebugCaptureTickFreeze.isFrozenOnServerThread()
                || DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()
                || !((Object) this instanceof ServerLevel serverLevel)) {
            return;
        }
        if (serverLevel.isOutsideBuildHeight(pos)) {
            callbackInfo.setReturnValue(Fluids.EMPTY.defaultFluidState());
            return;
        }
        LevelChunk chunk = serverLevel.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) {
            callbackInfo.setReturnValue(Fluids.EMPTY.defaultFluidState());
            return;
        }
        callbackInfo.setReturnValue(chunk.getFluidState(pos));
    }

    @Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$guardUnloadedBlockEntity(BlockPos pos, CallbackInfoReturnable<BlockEntity> callbackInfo) {
        if (!DebugCaptureTickFreeze.isFrozenOnServerThread()
                || DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()
                || !((Object) this instanceof ServerLevel serverLevel)) {
            return;
        }
        if (serverLevel.isOutsideBuildHeight(pos)) {
            callbackInfo.setReturnValue(null);
            return;
        }
        LevelChunk chunk = serverLevel.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) {
            callbackInfo.setReturnValue(null);
            return;
        }
        callbackInfo.setReturnValue(chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE));
    }
}
