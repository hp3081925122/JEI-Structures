package org.hp.jei_structures.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
public abstract class LivingEntityPushFreezeMixin {

    // 冻结非唤醒范围内的活体碰撞挤压计算，降低采集期主线程开销。
    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeEntityPush(CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isEntityFrozen((LivingEntity) (Object) this)) {
            callbackInfo.cancel();
        }
    }
}
