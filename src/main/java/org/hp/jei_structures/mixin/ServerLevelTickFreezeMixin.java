package org.hp.jei_structures.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class ServerLevelTickFreezeMixin {

    @Inject(method = "advanceWeatherCycle", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeWeather(CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "tickTime", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeTime(CallbackInfo callbackInfo) {
        if (!DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            return;
        }
        if (DebugCaptureTickFreeze.shouldAllowTimeTick((ServerLevel) (Object) this)) {
            return;
        }
        callbackInfo.cancel();
    }

    @Inject(method = "runBlockEvents", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeBlockEvents(CallbackInfo callbackInfo) {
        if (!DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            return;
        }
        if (DebugCaptureTickFreeze.shouldAllowBlockEvents((ServerLevel) (Object) this)) {
            return;
        }
        callbackInfo.cancel();
    }

    @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeEntity(Entity entity, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isEntityFrozen(entity)) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeRandomTicks(LevelChunk chunk, int randomTickSpeed, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "tickCustomSpawners", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeCustomSpawners(boolean spawnEnemies, boolean spawnFriendlies, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    // 模拟放置结构写方块期间跳过客户端脏块广播、碰撞箱比对与全局生物寻路重算（对齐 WorldGenRegion 行为）。
    @Inject(method = "sendBlockUpdated", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedSendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    // 模拟放置结构写方块期间跳过 PoiManager 异步登记，防止大量结构在试验场残留假 POI。
    @Inject(method = "onBlockStateChange", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedPoiUpdate(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }
}
