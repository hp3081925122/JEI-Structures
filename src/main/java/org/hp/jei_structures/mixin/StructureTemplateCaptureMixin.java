package org.hp.jei_structures.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import org.hp.jei_structures.debug.DebugCaptureTickFreeze;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(StructureTemplate.class)
public abstract class StructureTemplateCaptureMixin {

    @Unique
    private static final String JEI_STRUCTURES$FINALIZE_METHOD_NAME = jei_structures$resolveFinalizeMethodName();

    @Unique
    private static final Class<?>[] JEI_STRUCTURES$FINALIZE_PARAM_TYPES = new Class<?>[]{
            ServerLevelAccessor.class,
            BlockPos.class,
            BlockPos.class,
            List.class,
            List.class,
            StructurePlaceSettings.class
    };

    @Unique
    private static final Map<Class<?>, Boolean> JEI_STRUCTURES$OVERRIDES_FINALIZE_CACHE = new ConcurrentHashMap<>();

    // 模拟放置大型跨区块结构时，在执行处理器前先按当前区块包围盒裁切方块，避免跨 N 个区块重复运行 N 倍全量处理器与 getBlockState。
    @Inject(
            method = "processBlockInfos(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;)Ljava/util/List;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private static void jei_structures$preFilterBlockInfosByBoundingBox(
            ServerLevelAccessor level,
            BlockPos offset,
            BlockPos pos,
            StructurePlaceSettings settings,
            List<StructureTemplate.StructureBlockInfo> blockInfos,
            @Nullable StructureTemplate template,
            CallbackInfoReturnable<List<StructureTemplate.StructureBlockInfo>> callbackInfo
    ) {
        if (!DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()
                || DebugCaptureTickFreeze.isInsideFilteredProcessBlockInfos()) {
            return;
        }
        if (offset == null || settings == null || blockInfos == null || blockInfos.isEmpty()) {
            return;
        }
        BoundingBox box = settings.getBoundingBox();
        if (box == null) {
            return;
        }
        if (jei_structures$hasFinalizingProcessor(settings.getProcessors())) {
            return;
        }
        List<StructureTemplate.StructureBlockInfo> filtered = jei_structures$filterByBoundingBox(blockInfos, offset, settings, box);
        if (filtered == blockInfos) {
            return;
        }
        if (filtered.isEmpty()) {
            callbackInfo.setReturnValue(List.of());
            return;
        }
        DebugCaptureTickFreeze.setInsideFilteredProcessBlockInfos(true);
        try {
            callbackInfo.setReturnValue(StructureTemplate.processBlockInfos(level, offset, pos, settings, filtered, template));
        } finally {
            DebugCaptureTickFreeze.setInsideFilteredProcessBlockInfos(false);
        }
    }

    // 模拟放置期间跳过非 knownShape 模板的逐面边缘形状更新，避免大量额外 updateShape 与 setBlock。
    @Inject(
            method = "updateShapeAtEdge(Lnet/minecraft/world/level/LevelAccessor;ILnet/minecraft/world/phys/shapes/DiscreteVoxelShape;III)V",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private static void jei_structures$skipSimulatedEdgeShapeUpdate(
            LevelAccessor level,
            int flags,
            DiscreteVoxelShape shape,
            int x,
            int y,
            int z,
            CallbackInfo callbackInfo
    ) {
        if (DebugCaptureTickFreeze.isPlacingSimulatedStructureOnServerThread()) {
            callbackInfo.cancel();
        }
    }

    @Unique
    private static List<StructureTemplate.StructureBlockInfo> jei_structures$filterByBoundingBox(
            List<StructureTemplate.StructureBlockInfo> blockInfos,
            BlockPos offset,
            StructurePlaceSettings settings,
            BoundingBox box
    ) {
        Mirror mirror = settings.getMirror();
        Rotation rotation = settings.getRotation();
        BlockPos pivot = settings.getRotationPivot();
        int pivotX = pivot.getX();
        int pivotZ = pivot.getZ();
        int offX = offset.getX();
        int offY = offset.getY();
        int offZ = offset.getZ();
        int minX = box.minX();
        int minY = box.minY();
        int minZ = box.minZ();
        int maxX = box.maxX();
        int maxY = box.maxY();
        int maxZ = box.maxZ();

        int size = blockInfos.size();
        List<StructureTemplate.StructureBlockInfo> filtered = null;
        for (int index = 0; index < size; index++) {
            StructureTemplate.StructureBlockInfo info = blockInfos.get(index);
            BlockPos rel = info.pos();
            int x = rel.getX();
            int y = rel.getY();
            int z = rel.getZ();
            if (mirror == Mirror.LEFT_RIGHT) {
                z = -z;
            } else if (mirror == Mirror.FRONT_BACK) {
                x = -x;
            }
            int wx;
            int wz;
            switch (rotation) {
                case COUNTERCLOCKWISE_90 -> {
                    wx = pivotX - pivotZ + z + offX;
                    wz = pivotX + pivotZ - x + offZ;
                }
                case CLOCKWISE_90 -> {
                    wx = pivotX + pivotZ - z + offX;
                    wz = pivotZ - pivotX + x + offZ;
                }
                case CLOCKWISE_180 -> {
                    wx = pivotX + pivotX - x + offX;
                    wz = pivotZ + pivotZ - z + offZ;
                }
                default -> {
                    wx = x + offX;
                    wz = z + offZ;
                }
            }
            int wy = y + offY;
            boolean inside = wx >= minX && wx <= maxX && wy >= minY && wy <= maxY && wz >= minZ && wz <= maxZ;
            if (!inside) {
                if (filtered == null) {
                    filtered = new ArrayList<>(Math.min(size, Math.max(index + 16, size / 4)));
                    for (int prev = 0; prev < index; prev++) {
                        filtered.add(blockInfos.get(prev));
                    }
                }
            } else if (filtered != null) {
                filtered.add(info);
            }
        }
        return filtered != null ? filtered : blockInfos;
    }

    @Unique
    private static boolean jei_structures$hasFinalizingProcessor(List<StructureProcessor> processors) {
        if (processors == null || processors.isEmpty()) {
            return false;
        }
        if (JEI_STRUCTURES$FINALIZE_METHOD_NAME == null) {
            return true;
        }
        for (StructureProcessor processor : processors) {
            if (processor == null) {
                continue;
            }
            if (JEI_STRUCTURES$OVERRIDES_FINALIZE_CACHE.computeIfAbsent(processor.getClass(), StructureTemplateCaptureMixin::jei_structures$overridesFinalize)) {
                return true;
            }
        }
        return false;
    }

    @Unique
    private static boolean jei_structures$overridesFinalize(Class<?> clazz) {
        try {
            Method method = clazz.getMethod(JEI_STRUCTURES$FINALIZE_METHOD_NAME, JEI_STRUCTURES$FINALIZE_PARAM_TYPES);
            return method.getDeclaringClass() != StructureProcessor.class;
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Unique
    private static String jei_structures$resolveFinalizeMethodName() {
        for (Method method : StructureProcessor.class.getMethods()) {
            if (method.getParameterCount() != 6 || method.getReturnType() != List.class) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            if (types[0] == ServerLevelAccessor.class
                    && types[1] == BlockPos.class
                    && types[2] == BlockPos.class
                    && types[3] == List.class
                    && types[4] == List.class
                    && types[5] == StructurePlaceSettings.class) {
                return method.getName();
            }
        }
        return null;
    }
}
