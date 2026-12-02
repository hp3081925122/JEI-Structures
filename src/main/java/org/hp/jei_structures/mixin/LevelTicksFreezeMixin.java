package org.hp.jei_structures.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.LevelTicks;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BiConsumer;

@Mixin(LevelTicks.class)
public abstract class LevelTicksFreezeMixin<T> {

    // 采集冻结期间拦截计划刻推进，仅在局部唤醒窗口内放行目标维度的方块计划刻。
    @Inject(method = "tick(JILjava/util/function/BiConsumer;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void jei_structures$freezeScheduledTicks(long gameTime, int maxTicks, BiConsumer<BlockPos, T> ticker, CallbackInfo callbackInfo) {
        if (!DebugCaptureTickFreeze.isFrozenOnServerThread()) {
            return;
        }
        if (DebugCaptureTickFreeze.shouldAllowBlockTicks((LevelTicks<?>) (Object) this)) {
            return;
        }
        callbackInfo.cancel();
    }
}
