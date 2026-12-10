package org.hp.jei_structures.client.preview;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.ChunkRenderTypeSet;
import net.minecraftforge.client.model.data.ModelData;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.config.JeiStructuresConfig;
import org.hp.jei_structures.data.StructurePreviewArchive;
import org.hp.jei_structures.debug.DebugStructurePreviewSnapshot;
import org.hp.jei_structures.debug.StructurePreviewBakeBridge;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

// 客户端离屏 FBO 等轴测结构外观烘焙器：在渲染线程渲染单帧真实方块贴图，在后台线程裁边并编码 PNG 写入独立预览包。
@OnlyIn(Dist.CLIENT)
public final class StructurePreviewBaker implements StructurePreviewBakeBridge.ClientBaker {

    private static final int MAX_PENDING_SNAPSHOTS = 16;
    private static final int MAX_BAKES_PER_DRAIN = 2;
    private static final long QUEUE_OFFER_TIMEOUT_MS = 5_000L;
    private static final int MAX_ENTITY_BLOCKS_PER_STRUCTURE = 256;
    private static final float ISO_PITCH_DEGREES = 30.0F;
    private static final float ISO_YAW_DEGREES = -45.0F;
    private static final float BOUND_MARGIN_SCALE = 1.08F;

    // 专用于离屏预览的半透明渲染层：通过 RenderType 子类访问受保护状态片并使用 MAIN_TARGET，避免 Fabulous 模式下切回主世界透明 FBO。
    private static final RenderType PREVIEW_TRANSLUCENT = PreviewRenderTypes.createTranslucent();

    private static final class PreviewRenderTypes extends RenderType {
        private PreviewRenderTypes() {
            super("", DefaultVertexFormat.BLOCK, VertexFormat.Mode.QUADS, 0, false, false, () -> {
            }, () -> {
            });
        }

        private static RenderType createTranslucent() {
            return RenderType.create(
                    "jei_structures_preview_translucent",
                    DefaultVertexFormat.BLOCK,
                    VertexFormat.Mode.QUADS,
                    786432,
                    true,
                    true,
                    RenderType.CompositeState.builder()
                            .setLightmapState(LIGHTMAP)
                            .setShaderState(RENDERTYPE_TRANSLUCENT_SHADER)
                            .setTextureState(BLOCK_SHEET_MIPPED)
                            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                            .setOutputState(MAIN_TARGET)
                            .createCompositeState(true)
            );
        }
    }

    private static final StructurePreviewBaker INSTANCE = new StructurePreviewBaker();

    private final BlockingQueue<DebugStructurePreviewSnapshot> pendingSnapshots = new ArrayBlockingQueue<>(MAX_PENDING_SNAPSHOTS);
    private final Map<String, byte[]> sessionEncodedPngs = new ConcurrentHashMap<>();
    private final AtomicInteger inFlightBakes = new AtomicInteger(0);
    private final AtomicInteger inFlightEncodes = new AtomicInteger(0);
    private final AtomicBoolean sessionActive = new AtomicBoolean(false);
    private final AtomicBoolean drainScheduled = new AtomicBoolean(false);
    private final ExecutorService encoderExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "jei-structures-preview-encoder");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    private TextureTarget reusableTarget;
    private int reusableTargetSize;

    private StructurePreviewBaker() {
    }

    public static void register() {
        StructurePreviewBakeBridge.registerClientBaker(INSTANCE);
    }

    public static void tickClient() {
        if (!INSTANCE.pendingSnapshots.isEmpty()) {
            INSTANCE.drainOnRenderThread(MAX_BAKES_PER_DRAIN);
        }
    }

    public static void releaseResourcesOnLogout() {
        INSTANCE.cancelSession();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) {
            minecraft.execute(INSTANCE::destroyReusableTargetOnRenderThread);
        }
    }

    @Override
    public void beginSession() {
        pendingSnapshots.clear();
        sessionEncodedPngs.clear();
        sessionActive.set(true);
        warnIfShaderPackActive();
    }

    @Override
    public void submit(DebugStructurePreviewSnapshot snapshot) {
        if (!sessionActive.get() || snapshot == null || snapshot.isEmpty()) {
            return;
        }
        // 背压控制：允许服务端短暂等待渲染线程消化积压队列，避免重度整合包高速连出巨型结构时静默丢图。
        boolean offered = false;
        try {
            offered = pendingSnapshots.offer(snapshot, QUEUE_OFFER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (!offered) {
            JeiStructures.LOGGER.warn("Dropped preview snapshot for {} because client bake queue remained full for {}ms", snapshot.structureId(), QUEUE_OFFER_TIMEOUT_MS);
            return;
        }
        scheduleDrainOnRenderThread();
    }

    @Override
    public int finishSessionAndFlush(long timeoutMillis) {
        if (!sessionActive.get()) {
            return 0;
        }
        long deadline = System.currentTimeMillis() + Math.max(timeoutMillis, 1_000L);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) {
            minecraft.execute(() -> drainOnRenderThread(Integer.MAX_VALUE));
        }
        while (sessionActive.get() && (!pendingSnapshots.isEmpty() || inFlightBakes.get() > 0 || inFlightEncodes.get() > 0)) {
            if (System.currentTimeMillis() >= deadline) {
                JeiStructures.LOGGER.warn(
                        "Timed out waiting for structure preview baking flush: pendingSnapshots={}, inFlightBakes={}, inFlightEncodes={}",
                        pendingSnapshots.size(),
                        inFlightBakes.get(),
                        inFlightEncodes.get()
                );
                break;
            }
            if (!pendingSnapshots.isEmpty()) {
                scheduleDrainOnRenderThread();
            }
            try {
                Thread.sleep(15L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        sessionActive.set(false);
        pendingSnapshots.clear();
        Map<String, byte[]> toSave = new LinkedHashMap<>(sessionEncodedPngs);
        sessionEncodedPngs.clear();
        int savedCount = 0;
        if (!toSave.isEmpty()) {
            savedCount = StructurePreviewArchive.mergeAndSave(toSave);
        }
        if (minecraft != null) {
            minecraft.execute(() -> {
                destroyReusableTargetOnRenderThread();
                StructurePreviewClientStore.invalidate();
            });
        }
        return savedCount;
    }

    @Override
    public void cancelSession() {
        sessionActive.set(false);
        pendingSnapshots.clear();
        sessionEncodedPngs.clear();
    }

    // 若采集时开启了 Iris/Oculus 光影，记录告警提示离屏烘焙可能受光影管线干扰。
    private static void warnIfShaderPackActive() {
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object apiInstance = apiClass.getMethod("getInstance").invoke(null);
            Object inUse = apiClass.getMethod("isShaderPackInUse").invoke(apiInstance);
            if (Boolean.TRUE.equals(inUse)) {
                JeiStructures.LOGGER.warn("Active shader pack detected during structure preview capture; offscreen previews may render incorrectly unless shaders are disabled");
            }
        } catch (Throwable ignored) {
        }
    }

    private void scheduleDrainOnRenderThread() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        if (drainScheduled.compareAndSet(false, true)) {
            minecraft.execute(() -> {
                drainScheduled.set(false);
                drainOnRenderThread(MAX_BAKES_PER_DRAIN);
                if (sessionActive.get() && !pendingSnapshots.isEmpty()) {
                    scheduleDrainOnRenderThread();
                }
            });
        }
    }

    private void drainOnRenderThread(int limit) {
        RenderSystem.assertOnRenderThread();
        int processed = 0;
        while (processed < limit) {
            // 先递增在途烘焙计数再出队，保证与 pendingSnapshots / inFlightEncodes 交接无并发空窗。
            inFlightBakes.incrementAndGet();
            DebugStructurePreviewSnapshot snapshot = null;
            try {
                snapshot = pendingSnapshots.poll();
                if (snapshot == null) {
                    break;
                }
                processed++;
                NativeImage rawImage = bakeSnapshotToImageOnRenderThread(snapshot);
                if (rawImage != null) {
                    inFlightEncodes.incrementAndGet();
                    final String structureId = snapshot.structureId();
                    encoderExecutor.execute(() -> encodeAndStoreOffThread(structureId, rawImage));
                }
            } catch (Throwable throwable) {
                JeiStructures.LOGGER.warn("Failed to bake offscreen structure preview for {}", snapshot != null ? snapshot.structureId() : "<unknown>", throwable);
            } finally {
                inFlightBakes.decrementAndGet();
            }
        }
    }

    private void encodeAndStoreOffThread(String structureId, NativeImage rawImage) {
        try {
            byte[] pngBytes = cropSquareAndEncodePng(rawImage);
            if (pngBytes != null && pngBytes.length > 0) {
                sessionEncodedPngs.put(structureId, pngBytes);
            }
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.warn("Failed to encode structure preview PNG for {}", structureId, throwable);
        } finally {
            rawImage.close();
            inFlightEncodes.decrementAndGet();
        }
    }

    private NativeImage bakeSnapshotToImageOnRenderThread(DebugStructurePreviewSnapshot snapshot) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || snapshot.isEmpty()) {
            return null;
        }
        int imageSize = Math.max(128, Math.min(512, JeiStructuresConfig.simPreviewImageSize()));
        TextureTarget target = ensureReusableTarget(imageSize);

        // 计算以结构中心为原点的正交投影紧包围框，确保旋转后 8 个顶点无任何裁剪。
        float centerX = (snapshot.minX() + snapshot.maxX() + 1) * 0.5F;
        float centerY = (snapshot.minY() + snapshot.maxY() + 1) * 0.5F;
        float centerZ = (snapshot.minZ() + snapshot.maxZ() + 1) * 0.5F;
        float halfX = Math.max(0.5F, (snapshot.maxX() - snapshot.minX() + 1) * 0.5F);
        float halfY = Math.max(0.5F, (snapshot.maxY() - snapshot.minY() + 1) * 0.5F);
        float halfZ = Math.max(0.5F, (snapshot.maxZ() - snapshot.minZ() + 1) * 0.5F);

        Matrix4f isoRotation = new Matrix4f()
                .rotateX((float) Math.toRadians(ISO_PITCH_DEGREES))
                .rotateY((float) Math.toRadians(ISO_YAW_DEGREES));
        float maxAbsX = 0.0F;
        float maxAbsY = 0.0F;
        float maxAbsZ = 0.0F;
        Vector3f corner = new Vector3f();
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    corner.set(sx * halfX, sy * halfY, sz * halfZ);
                    isoRotation.transformPosition(corner);
                    maxAbsX = Math.max(maxAbsX, Math.abs(corner.x));
                    maxAbsY = Math.max(maxAbsY, Math.abs(corner.y));
                    maxAbsZ = Math.max(maxAbsZ, Math.abs(corner.z));
                }
            }
        }
        float halfExtent = Math.max(0.75F, Math.max(maxAbsX, maxAbsY) * BOUND_MARGIN_SCALE);
        float depthRange = Math.max(16.0F, maxAbsZ + 16.0F);
        Matrix4f projection = new Matrix4f().setOrtho(-halfExtent, halfExtent, -halfExtent, halfExtent, -depthRange, depthRange);

        // 备份渲染状态并在 finally 中完整恢复，避免污染主游戏画面或触发 GL 状态泄漏。
        RenderSystem.backupProjectionMatrix();
        PoseStack modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        float prevFogStart = RenderSystem.getShaderFogStart();
        float prevFogEnd = RenderSystem.getShaderFogEnd();
        float[] prevFogColor = RenderSystem.getShaderFogColor().clone();
        float[] prevShaderColor = RenderSystem.getShaderColor().clone();

        try {
            target.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);

            RenderSystem.setProjectionMatrix(projection, VertexSorting.ORTHOGRAPHIC_Z);
            modelView.setIdentity();
            RenderSystem.applyModelViewMatrix();
            FogRenderer.setupNoFog();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            minecraft.gameRenderer.lightTexture().turnOnLightLayer();

            Map<RenderType, BufferBuilder> fixedBuffers = new LinkedHashMap<>();
            fixedBuffers.put(RenderType.solid(), new BufferBuilder(262_144));
            fixedBuffers.put(RenderType.cutoutMipped(), new BufferBuilder(262_144));
            fixedBuffers.put(RenderType.cutout(), new BufferBuilder(131_072));
            fixedBuffers.put(PREVIEW_TRANSLUCENT, new BufferBuilder(131_072));
            MultiBufferSource.BufferSource bufferSource = MultiBufferSource.immediateWithBuffers(fixedBuffers, new BufferBuilder(131_072));

            PreviewBlockGetter worldView = new PreviewBlockGetter(snapshot);
            BlockRenderDispatcher blockRenderer = minecraft.getBlockRenderer();
            ItemRenderer itemRenderer = minecraft.getItemRenderer();
            RandomSource random = RandomSource.create();
            PoseStack poseStack = new PoseStack();
            poseStack.mulPose(Axis.XP.rotationDegrees(ISO_PITCH_DEGREES));
            poseStack.mulPose(Axis.YP.rotationDegrees(ISO_YAW_DEGREES));
            poseStack.translate(-centerX, -centerY, -centerZ);

            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            long[] surfacePositions = snapshot.surfacePositions();
            int renderedEntityBlocks = 0;

            for (long packed : surfacePositions) {
                BlockState state = snapshot.fullBlocks().get(packed);
                if (state == null || state.isAir()) {
                    continue;
                }
                int bx = BlockPos.getX(packed);
                int by = BlockPos.getY(packed);
                int bz = BlockPos.getZ(packed);
                cursor.set(bx, by, bz);

                // 1. 渲染流体（水/岩浆等，补齐 LiquidBlockRenderer 区块内相对坐标偏移）。
                FluidState fluidState = state.getFluidState();
                if (!fluidState.isEmpty()) {
                    try {
                        RenderType fluidLayer = toPreviewRenderType(ItemBlockRenderTypes.getRenderLayer(fluidState));
                        poseStack.pushPose();
                        poseStack.translate(bx & ~15, by & ~15, bz & ~15);
                        VertexConsumer fluidConsumer = new TransformingVertexConsumer(bufferSource.getBuffer(fluidLayer), poseStack.last());
                        blockRenderer.renderLiquid(cursor, worldView, fluidConsumer, state, fluidState);
                        poseStack.popPose();
                    } catch (Throwable ignored) {
                    }
                }

                // 2. 渲染常规方块模型与实体方块（箱子/潜影盒/床/旗帜/陶罐等）。
                RenderShape renderShape = state.getRenderShape();
                if (renderShape == RenderShape.MODEL) {
                    try {
                        BakedModel model = blockRenderer.getBlockModel(state);
                        random.setSeed(state.getSeed(cursor));
                        ChunkRenderTypeSet renderTypes = model.getRenderTypes(state, random, ModelData.EMPTY);
                        poseStack.pushPose();
                        poseStack.translate(bx, by, bz);
                        for (RenderType modelLayer : renderTypes) {
                            VertexConsumer consumer = bufferSource.getBuffer(toPreviewRenderType(modelLayer));
                            random.setSeed(state.getSeed(cursor));
                            blockRenderer.renderBatched(state, cursor, worldView, poseStack, consumer, true, random, ModelData.EMPTY, modelLayer);
                        }
                        poseStack.popPose();
                    } catch (Throwable ignored) {
                    }
                } else if (renderShape == RenderShape.ENTITYBLOCK_ANIMATED && renderedEntityBlocks < MAX_ENTITY_BLOCKS_PER_STRUCTURE) {
                    Item item = state.getBlock().asItem();
                    if (item != Items.AIR) {
                        renderedEntityBlocks++;
                        try {
                            poseStack.pushPose();
                            poseStack.translate(bx + 0.5D, by + 0.5D, bz + 0.5D);
                            applyHorizontalFacingRotation(poseStack, state);
                            Lighting.setupFor3DItems();
                            itemRenderer.renderStatic(
                                    new ItemStack(item),
                                    ItemDisplayContext.NONE,
                                    LightTexture.FULL_BRIGHT,
                                    OverlayTexture.NO_OVERLAY,
                                    poseStack,
                                    bufferSource,
                                    null,
                                    0
                            );
                            poseStack.popPose();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }

            // 清空世界区块着色器的 CHUNK_OFFSET，防止残留偏移把结构整体移出视口。
            resetChunkOffsetUniforms();
            bufferSource.endBatch(RenderType.solid());
            bufferSource.endBatch(RenderType.cutoutMipped());
            bufferSource.endBatch(RenderType.cutout());
            bufferSource.endBatch(PREVIEW_TRANSLUCENT);
            bufferSource.endBatch();

            RenderSystem.bindTexture(target.getColorTextureId());
            NativeImage image = new NativeImage(imageSize, imageSize, false);
            image.downloadTexture(0, false);
            image.flipY();
            return image;
        } finally {
            minecraft.gameRenderer.lightTexture().turnOffLightLayer();
            target.unbindWrite();
            minecraft.getMainRenderTarget().bindWrite(true);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
            RenderSystem.setShaderFogColor(prevFogColor[0], prevFogColor[1], prevFogColor[2], prevFogColor[3]);
            RenderSystem.setShaderColor(prevShaderColor[0], prevShaderColor[1], prevShaderColor[2], prevShaderColor[3]);
        }
    }

    private TextureTarget ensureReusableTarget(int size) {
        if (reusableTarget != null && reusableTargetSize == size) {
            return reusableTarget;
        }
        destroyReusableTargetOnRenderThread();
        reusableTarget = new TextureTarget(size, size, true, Minecraft.ON_OSX);
        reusableTargetSize = size;
        return reusableTarget;
    }

    private void destroyReusableTargetOnRenderThread() {
        if (reusableTarget != null) {
            reusableTarget.destroyBuffers();
            reusableTarget = null;
            reusableTargetSize = 0;
        }
    }

    private static RenderType toPreviewRenderType(RenderType layer) {
        if (layer == RenderType.translucent() || layer == RenderType.translucentMovingBlock()) {
            return PREVIEW_TRANSLUCENT;
        }
        if (layer == RenderType.cutout()) {
            return RenderType.cutout();
        }
        if (layer == RenderType.cutoutMipped()) {
            return RenderType.cutoutMipped();
        }
        return RenderType.solid();
    }

    private static void resetChunkOffsetUniforms() {
        resetChunkOffset(GameRenderer.getRendertypeSolidShader());
        resetChunkOffset(GameRenderer.getRendertypeCutoutMippedShader());
        resetChunkOffset(GameRenderer.getRendertypeCutoutShader());
        resetChunkOffset(GameRenderer.getRendertypeTranslucentShader());
    }

    private static void resetChunkOffset(ShaderInstance shader) {
        if (shader != null && shader.CHUNK_OFFSET != null) {
            shader.CHUNK_OFFSET.set(0.0F, 0.0F, 0.0F);
        }
    }

    private static void applyHorizontalFacingRotation(PoseStack poseStack, BlockState state) {
        if (!state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return;
        }
        Direction facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        float yaw = switch (facing) {
            case SOUTH -> 180.0F;
            case WEST -> 90.0F;
            case EAST -> -90.0F;
            default -> 0.0F;
        };
        if (yaw != 0.0F) {
            poseStack.mulPose(Axis.YP.rotationDegrees(yaw));
        }
    }

    // 裁掉多余纯透明留白并居中保持正方形画幅（保留约 6% 边距），兼顾高塔与扁平建筑的观感与体积。
    private static byte[] cropSquareAndEncodePng(NativeImage source) throws Exception {
        int width = source.getWidth();
        int height = source.getHeight();
        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int abgr = source.getPixelRGBA(x, y);
                int alpha = (abgr >>> 24) & 0xFF;
                if (alpha > 4) {
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return null;
        }
        int contentW = maxX - minX + 1;
        int contentH = maxY - minY + 1;
        int contentSpan = Math.max(contentW, contentH);
        int padding = Math.max(6, Math.round(contentSpan * 0.06F));
        int squareSize = Math.min(Math.max(width, height), contentSpan + padding * 2);
        if (squareSize >= width - 4 && squareSize >= height - 4) {
            return source.asByteArray();
        }
        try (NativeImage cropped = new NativeImage(squareSize, squareSize, true)) {
            int dstOffsetX = (squareSize - contentW) / 2;
            int dstOffsetY = (squareSize - contentH) / 2;
            for (int dy = 0; dy < contentH; dy++) {
                int sy = minY + dy;
                int ty = dstOffsetY + dy;
                if (ty < 0 || ty >= squareSize) {
                    continue;
                }
                for (int dx = 0; dx < contentW; dx++) {
                    int sx = minX + dx;
                    int tx = dstOffsetX + dx;
                    if (tx < 0 || tx >= squareSize) {
                        continue;
                    }
                    cropped.setPixelRGBA(tx, ty, source.getPixelRGBA(sx, sy));
                }
            }
            return cropped.asByteArray();
        }
    }

    // 将 LiquidBlockRenderer 输出的区块局部顶点经当前 PoseStack 变换后写入目标缓冲。
    private static final class TransformingVertexConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private final PoseStack.Pose pose;
        private final Vector4f posScratch = new Vector4f();
        private final Vector3f normalScratch = new Vector3f();

        private TransformingVertexConsumer(VertexConsumer delegate, PoseStack.Pose pose) {
            this.delegate = delegate;
            this.pose = pose;
        }

        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            posScratch.set((float) x, (float) y, (float) z, 1.0F).mul(pose.pose());
            delegate.vertex(posScratch.x, posScratch.y, posScratch.z);
            return this;
        }

        @Override
        public VertexConsumer color(int red, int green, int blue, int alpha) {
            delegate.color(red, green, blue, alpha);
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            delegate.uv(u, v);
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int u, int v) {
            delegate.overlayCoords(u, v);
            return this;
        }

        @Override
        public VertexConsumer uv2(int u, int v) {
            delegate.uv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer normal(float normalX, float normalY, float normalZ) {
            normalScratch.set(normalX, normalY, normalZ).mul(pose.normal());
            delegate.normal(normalScratch.x, normalScratch.y, normalScratch.z);
            return this;
        }

        @Override
        public void endVertex() {
            delegate.endVertex();
        }

        @Override
        public void defaultColor(int red, int green, int blue, int alpha) {
            delegate.defaultColor(red, green, blue, alpha);
        }

        @Override
        public void unsetDefaultColor() {
            delegate.unsetDefaultColor();
        }
    }
}
