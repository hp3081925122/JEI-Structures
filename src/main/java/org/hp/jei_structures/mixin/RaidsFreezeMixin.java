package org.hp.jei_structures.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.raid.Raids;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Raids.class)
public abstract class RaidsFreezeMixin {

    // 采集冻结期间暂停袭击管理器刻，防止玩家在村庄附近巡游触发袭击。
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeRaids(ServerLevel level, CallbackInfo callbackInfo) {
        if (DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            callbackInfo.cancel();
        }
    }
}
