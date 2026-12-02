package org.hp.jei_structures.mixin;

import net.minecraft.world.entity.Mob;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Mob.class)
public abstract class MobDespawnFreezeMixin {

    // 采集冻结期间禁止非唤醒区生物因玩家瞬间传送而距离清除。
    @Inject(method = "checkDespawn", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeDespawn(CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isEntityFrozen((Mob) (Object) this)) {
            callbackInfo.cancel();
        }
    }
}
