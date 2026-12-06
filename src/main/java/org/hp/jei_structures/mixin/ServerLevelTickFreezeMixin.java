package org.hp.jei_structures.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.redstone.Orientation;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.jetbrains.annotations.Nullable;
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
    private void jei_structures$freezeCustomSpawners(boolean spawnEnemies, CallbackInfo callbackInfo) {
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
    @Inject(method = "updatePOIOnBlockStateChange", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedPoiUpdate(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    // 模拟放置结构写方块期间跳过邻居方块更新，对齐 WorldGenRegion 空实现并避免模板落块触发红石/落沙/跨区块联动卡顿。
    @Inject(method = "updateNeighborsAt(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedUpdateNeighborsAt(BlockPos pos, Block sourceBlock, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "updateNeighborsAt(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedUpdateNeighborsAtOriented(BlockPos pos, Block sourceBlock, @Nullable Orientation orientation, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "updateNeighborsAtExceptFromFacing(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/Direction;Lnet/minecraft/world/level/redstone/Orientation;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$skipSimulatedUpdateNeighborsExcept(BlockPos pos, Block blockObject, Direction skipDirection, @Nullable Orientation orientation, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    // 采集冻结期间静默坐标音效广播，避免高速落块与刷怪打爆客户端 OpenAL 声道池。
    @Inject(
            method = "playSeededSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void jei_structures$muteCaptureCoordinateSound(@Nullable Entity except, double x, double y, double z, Holder<SoundEvent> sound, SoundSource category, float volume, float pitch, long seed, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    // 采集冻结期间静默实体音效广播，避免客户端声道溢出警告刷屏。
    @Inject(
            method = "playSeededSound(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void jei_structures$muteCaptureEntitySound(@Nullable Entity except, Entity sourceEntity, Holder<SoundEvent> sound, SoundSource category, float volume, float pitch, long seed, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    // 采集冻结期间静默世界事件广播（方块破坏粒子与音效等），减轻客户端无用同步负载。
    @Inject(
            method = "levelEvent(Lnet/minecraft/world/entity/Entity;ILnet/minecraft/core/BlockPos;I)V",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void jei_structures$muteCaptureLevelEvent(@Nullable Entity source, int type, BlockPos pos, int data, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }
}
