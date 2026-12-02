package org.hp.jei_structures.mixin;

import net.minecraft.world.level.dimension.end.EnderDragonFight;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EnderDragonFight.class)
public abstract class EnderDragonFightFreezeMixin {

    // 采集冻结期间暂停末影龙战斗逻辑，防止进入末地维度采集时触发末影龙刷新与地形破坏。
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeDragonFight(CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }
}
