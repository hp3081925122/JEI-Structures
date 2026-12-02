package org.hp.jei_structures.mixin;

import net.minecraft.world.level.block.entity.BlockEntity;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity")
public abstract class BlockEntityTickFreezeMixin {

    @Shadow(remap = false)
    @Final
    private BlockEntity blockEntity;

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeBlockEntity(CallbackInfo callbackInfo) {
        if (!DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            return;
        }
        if (this.blockEntity != null && DebugCaptureTickFreeze.shouldAllowBlockEntityTick(this.blockEntity.getLevel(), this.blockEntity.getBlockPos())) {
            return;
        }
        callbackInfo.cancel();
    }
}
