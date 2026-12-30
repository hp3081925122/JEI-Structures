package org.hp.jei_structures.mixin;

import net.minecraft.resources.ResourceLocation;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 只在试验场调用当前结构的放置方法时豁免，避免读取或污染真实世界的占地与取消记录。
@Pseudo
@Mixin(targets = "org.hp.structurenooverlap.Config", remap = false)
public abstract class StructureNoOverlapCaptureMixin {
    @Inject(method = "isWhitelisted(Lnet/minecraft/resources/ResourceLocation;)Z", at = @At("HEAD"), cancellable = true, require = 0)
    private static void jei_structures$allowSimulation(ResourceLocation structureId, CallbackInfoReturnable<Boolean> ci) {
        if (DebugCaptureTickFreeze.isSimulating(structureId)) {
            ci.setReturnValue(true);
        }
    }
}
