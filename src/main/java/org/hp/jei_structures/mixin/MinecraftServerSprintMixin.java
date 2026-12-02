package org.hp.jei_structures.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Util;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerSprintMixin {

    private static final long FAST_WAIT_NANOS = 5_000_000L;

    @Shadow(remap = false)
    protected long nextTickTimeNanos;

    @Shadow(remap = false)
    private long delayedTasksMaxNextTickTimeNanos;

    @Shadow(remap = false)
    private boolean waitingForNextTick;

    // 采集期间缩短或跳过 waitUntilNextTick 中的 50ms 睡眠等待（runAllTasks 已先完整执行），大幅加快状态切换与局部唤醒步进。
    @Inject(
            method = "waitUntilNextTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;managedBlock(Ljava/util/function/BooleanSupplier;)V"),
            cancellable = true,
            remap = false
    )
    private void jei_structures$accelerateCaptureTick(CallbackInfo callbackInfo) {
        DebugCaptureTickFreeze.TickPace pace = DebugCaptureTickFreeze.getTickPaceOnServerThread();
        if (pace == DebugCaptureTickFreeze.TickPace.NORMAL) {
            return;
        }
        long now = Util.getNanos();
        if (pace == DebugCaptureTickFreeze.TickPace.SPRINT) {
            this.nextTickTimeNanos = now;
            this.delayedTasksMaxNextTickTimeNanos = now;
            // 提前复位 waitingForNextTick，避免直接取消返回后跳过原方法 finally 块中的状态清理。
            this.waitingForNextTick = false;
            callbackInfo.cancel();
            return;
        }
        // 等待后台线程阶段最多睡眠 5ms，既让出 CPU 给工作线程，又把响应延迟从 50ms 压到 5ms。
        long maxWaitTarget = now + FAST_WAIT_NANOS;
        if (this.nextTickTimeNanos > maxWaitTarget) {
            this.nextTickTimeNanos = maxWaitTarget;
        }
        if (this.delayedTasksMaxNextTickTimeNanos > maxWaitTarget) {
            this.delayedTasksMaxNextTickTimeNanos = maxWaitTarget;
        }
    }
}
