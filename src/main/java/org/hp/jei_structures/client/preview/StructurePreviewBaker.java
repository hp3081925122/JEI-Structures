package org.hp.jei_structures.client.preview;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.config.JeiStructuresConfig;
import org.hp.jei_structures.data.StructurePreviewArchive;
import org.hp.jei_structures.debug.DebugStructurePreviewSnapshot;
import org.hp.jei_structures.debug.StructurePreviewBakeBridge;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Vector3f;
import org.joml.Vector4f;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

// 26.3 客户端离屏 RenderPearl 等轴测结构外观烘焙器：适配显式 RenderPass、PreparedFrame 与 Reversed-Z 深度缓冲。
public final class StructurePreviewBaker implements StructurePreviewBakeBridge.ClientBaker {

    private static final int MAX_PENDING_SNAPSHOTS = 16;
    private static final int MAX_BAKES_PER_DRAIN = 2;
    private static final long QUEUE_OFFER_TIMEOUT_MS = 5_000L;
    private static final int MAX_ENTITY_BLOCKS_PER_STRUCTURE = 256;
    private static final float ISO_PITCH_DEGREES = 30.0F;
    private static final float ISO_YAW_DEGREES = -45.0F;
    private static final float BOUND_MARGIN_SCALE = 1.08F;

    // 专用于 26.3 单目标离屏 RenderPass 的半透明方块渲染层（不启用 OIT 多目标管线）。
    private static final RenderType PREVIEW_TRANSLUCENT_BLOCK = RenderType.create(
            "jei_structures_preview_translucent_block",
            RenderSetup.builder(RenderPipelines.TRANSLUCENT_BLOCK)
                    .useLightmap()
                    .withTexture(
                            "Sampler0",
                            TextureAtlas.LOCATION_BLOCKS,
                            () -> RenderSystem.getSamplerCache().getSampler(
                                    AddressMode.CLAMP_TO_EDGE,
                                    AddressMode.CLAMP_TO_EDGE,
                                    FilterMode.LINEAR,
                                    FilterMode.NEAREST,
                                    true
                            )
                    )
                    .sortOnUpload()
                    .createRenderSetup()
    );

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

    private final Projection projection = new Projection();
    private ProjectionMatrixBuffer projectionMatrixBuffer;
    private GpuTexture reusableColorTexture;
    private GpuTextureView reusableColorTextureView;
    private GpuTexture reusableDepthTexture;
    private GpuTextureView reusableDepthTextureView;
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
                bakeSnapshotAsyncReadbackOnRenderThread(snapshot);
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

    private void bakeSnapshotAsyncReadbackOnRenderThread(DebugStructurePreviewSnapshot snapshot) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || snapshot.isEmpty()) {
            return;
        }
        int imageSize = Math.max(128, Math.min(512, JeiStructuresConfig.simPreviewImageSize()));
        ensureReusableTarget(minecraft, imageSize);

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

        GpuDevice device = RenderSystem.getDevice();
        CommandEncoder commandEncoder = device.createCommandEncoder();
        // 26.3 启用 Reversed-Z 深度缓冲，清屏深度必须为 0.0，颜色使用全透明 CLEAR_COLOR。
        commandEncoder.clearColorAndDepthTextures(reusableColorTexture, GuiRenderer.CLEAR_COLOR, reusableDepthTexture, 0.0);
        projection.setupOrtho(-depthRange, depthRange, halfExtent * 2.0F, halfExtent * 2.0F, false);

        RenderSystem.backupProjectionMatrix();
        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        BlockModelLighter.enableCaching();
        try {
            RenderSystem.setProjectionMatrix(projectionMatrixBuffer.getBuffer(projection), ProjectionType.ORTHOGRAPHIC);
            modelView.identity();

            PreviewBlockGetter worldView = new PreviewBlockGetter(snapshot);
            BlockStateModelSet blockModelSet = minecraft.getModelManager().getBlockStateModelSet();
            FluidStateModelSet fluidModelSet = minecraft.getModelManager().getFluidStateModelSet();
            ModelBlockRenderer blockRenderer = new ModelBlockRenderer(true, true, minecraft.getBlockColors());
            FluidRenderer fluidRenderer = new FluidRenderer(fluidModelSet);
            ItemModelResolver itemModelResolver = minecraft.getItemModelResolver();
            FeatureRenderDispatcher featureDispatcher = minecraft.gameRenderer.featureRenderDispatcher();
            SubmitNodeStorage blockSubmitStorage = new SubmitNodeStorage();
            SubmitNodeStorage itemSubmitStorage = new SubmitNodeStorage();
            ItemStackRenderState itemRenderState = new ItemStackRenderState();

            Map<ChunkSectionLayer, RecordedVertexBuffer> layerBuffers = new EnumMap<>(ChunkSectionLayer.class);
            for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                layerBuffers.put(layer, new RecordedVertexBuffer());
            }

            PoseStack poseStack = new PoseStack();
            poseStack.translate(halfExtent, halfExtent, 0.0F);
            poseStack.rotateDegrees(Axis.XP, ISO_PITCH_DEGREES);
            poseStack.rotateDegrees(Axis.YP, ISO_YAW_DEGREES);
            poseStack.translate(-centerX, -centerY, -centerZ);

            boolean[] emittedQuad = new boolean[1];
            BlockQuadOutput quadOutput = (qx, qy, qz, quad, instance) -> {
                emittedQuad[0] = true;
                poseStack.pushPose();
                poseStack.translate(qx, qy, qz);
                RecordedVertexBuffer targetBuffer = layerBuffers.get(quad.materialInfo().layer());
                targetBuffer.putBakedQuad(poseStack.last(), quad, instance);
                poseStack.popPose();
            };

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

                // 1. 渲染流体（水/岩浆等，补齐 FluidRenderer 区块内相对坐标偏移）。
                FluidState fluidState = state.getFluidState();
                if (!fluidState.isEmpty()) {
                    try {
                        poseStack.pushPose();
                        poseStack.translate(bx & ~15, by & ~15, bz & ~15);
                        PoseStack.Pose fluidPose = poseStack.last();
                        FluidRenderer.Output fluidOutput = layer ->
                                new TransformingVertexConsumer(layerBuffers.get(layer), fluidPose);
                        fluidRenderer.tesselate(worldView, cursor, fluidOutput, state, fluidState);
                        poseStack.popPose();
                    } catch (Throwable ignored) {
                    }
                }

                // 2. 渲染常规方块模型与实体方块（箱子/潜影盒/床/旗帜/陶罐等）。
                RenderShape renderShape = state.getRenderShape();
                emittedQuad[0] = false;
                if (renderShape == RenderShape.MODEL) {
                    try {
                        blockRenderer.tesselateBlock(
                                quadOutput,
                                bx,
                                by,
                                bz,
                                worldView,
                                cursor,
                                state,
                                blockModelSet.get(state),
                                state.getSeed(cursor)
                        );
                    } catch (Throwable ignored) {
                    }
                }
                if ((renderShape == RenderShape.INVISIBLE || !emittedQuad[0])
                        && state.hasBlockEntity()
                        && renderedEntityBlocks < MAX_ENTITY_BLOCKS_PER_STRUCTURE) {
                    Item item = state.getBlock().asItem();
                    if (item != Items.AIR) {
                        renderedEntityBlocks++;
                        try {
                            itemModelResolver.updateForTopItem(itemRenderState, new ItemStack(item), ItemDisplayContext.NONE, null, null, 0);
                            if (!itemRenderState.isEmpty()) {
                                poseStack.pushPose();
                                poseStack.translate(bx + 0.5D, by + 0.5D, bz + 0.5D);
                                applyHorizontalFacingRotation(poseStack, state);
                                itemRenderState.submit(
                                        poseStack,
                                        itemSubmitStorage,
                                        LightCoordsUtil.FULL_BRIGHT,
                                        OverlayTexture.NO_OVERLAY,
                                        0
                                );
                                poseStack.popPose();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }

            // 按 SOLID -> CUTOUT -> TRANSLUCENT 顺序提交自定义方块/流体几何到 26.3 显式 RenderPass。
            PoseStack identityPose = new PoseStack();
            boolean hasBlockGeometry = false;
            for (ChunkSectionLayer layer : new ChunkSectionLayer[]{ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT, ChunkSectionLayer.TRANSLUCENT}) {
                RecordedVertexBuffer recorded = layerBuffers.get(layer);
                if (recorded != null && !recorded.isEmpty()) {
                    hasBlockGeometry = true;
                    blockSubmitStorage.submitCustomGeometry(identityPose, toPreviewRenderType(layer), (ignoredPose, consumer) -> recorded.replayInto(consumer));
                }
            }

            if (hasBlockGeometry) {
                minecraft.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_FLAT);
                renderStorageToOffscreenPass(commandEncoder, featureDispatcher, blockSubmitStorage);
            }
            if (renderedEntityBlocks > 0) {
                minecraft.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_3D);
                renderStorageToOffscreenPass(commandEncoder, featureDispatcher, itemSubmitStorage);
            }

            // 将离屏颜色纹理异步回读到专用 PBO 缓冲，在 GPU 围栏完成后完整保留 Alpha 通道转交后台编码线程。
            int pixelSize = reusableColorTexture.getFormat().blockSize();
            GpuBuffer readbackBuffer = device.createBuffer(
                    () -> "jei_structures_preview_readback",
                    9,
                    (long) imageSize * imageSize * pixelSize
            );
            String structureId = snapshot.structureId();
            inFlightEncodes.incrementAndGet();
            try {
                commandEncoder.copyTextureToBuffer(reusableColorTexture, readbackBuffer, 0L, () -> {
                    NativeImage rawImage = null;
                    try (GpuBufferSlice.MappedView mapped = readbackBuffer.map(true, false)) {
                        rawImage = new NativeImage(imageSize, imageSize, false);
                        for (int y = 0; y < imageSize; y++) {
                            for (int x = 0; x < imageSize; x++) {
                                int abgr = mapped.data().getInt((x + y * imageSize) * pixelSize);
                                rawImage.setPixelABGR(x, imageSize - y - 1, abgr);
                            }
                        }
                    } catch (Throwable throwable) {
                        JeiStructures.LOGGER.warn("Failed to read back structure preview GPU texture for {}", structureId, throwable);
                        if (rawImage != null) {
                            rawImage.close();
                            rawImage = null;
                        }
                    } finally {
                        readbackBuffer.close();
                    }
                    if (rawImage != null) {
                        NativeImage imageToEncode = rawImage;
                        encoderExecutor.execute(() -> encodeAndStoreOffThread(structureId, imageToEncode));
                    } else {
                        inFlightEncodes.decrementAndGet();
                    }
                }, 0);
            } catch (Throwable throwable) {
                readbackBuffer.close();
                inFlightEncodes.decrementAndGet();
                throw throwable;
            }
        } finally {
            BlockModelLighter.clearCache();
            modelView.popMatrix();
            RenderSystem.restoreProjectionMatrix();
        }
    }

    private void renderStorageToOffscreenPass(
            CommandEncoder commandEncoder,
            FeatureRenderDispatcher featureDispatcher,
            SubmitNodeStorage storage
    ) {
        try (
                FeatureRenderDispatcher.PreparedFrame frame = featureDispatcher.prepareFrame(storage);
                RenderPass renderPass = commandEncoder.createRenderPass(
                        () -> "JEI Structures Preview",
                        reusableColorTextureView,
                        Optional.empty(),
                        reusableDepthTextureView,
                        OptionalDouble.empty()
                )
        ) {
            RenderSystem.bindDefaultUniforms(renderPass);
            FeatureRenderDispatcher.renderAllFeatures(renderPass, frame);
        }
    }

    private void ensureReusableTarget(Minecraft minecraft, int size) {
        if (reusableColorTexture != null && reusableTargetSize == size && projectionMatrixBuffer != null) {
            return;
        }
        destroyReusableTargetOnRenderThread();
        GpuDevice device = RenderSystem.getDevice();
        projectionMatrixBuffer = new ProjectionMatrixBuffer("JEI Structures Preview Ortho");
        reusableColorTexture = device.createTexture(() -> "jei_structures_preview_color", 13, GpuFormat.RGBA8_UNORM, size, size, 1, 1);
        reusableColorTextureView = device.createTextureView(reusableColorTexture);
        GpuFormat depthFormat = minecraft.gameRenderer.mainRenderTarget().getDepthTexture().getFormat();
        reusableDepthTexture = device.createTexture(() -> "jei_structures_preview_depth", 9, depthFormat, size, size, 1, 1);
        reusableDepthTextureView = device.createTextureView(reusableDepthTexture);
        reusableTargetSize = size;
    }

    private void destroyReusableTargetOnRenderThread() {
        if (reusableColorTextureView != null) {
            reusableColorTextureView.close();
            reusableColorTextureView = null;
        }
        if (reusableColorTexture != null) {
            reusableColorTexture.close();
            reusableColorTexture = null;
        }
        if (reusableDepthTextureView != null) {
            reusableDepthTextureView.close();
            reusableDepthTextureView = null;
        }
        if (reusableDepthTexture != null) {
            reusableDepthTexture.close();
            reusableDepthTexture = null;
        }
        if (projectionMatrixBuffer != null) {
            projectionMatrixBuffer.close();
            projectionMatrixBuffer = null;
        }
        reusableTargetSize = 0;
    }

    private static RenderType toPreviewRenderType(ChunkSectionLayer layer) {
        if (layer == ChunkSectionLayer.TRANSLUCENT) {
            return PREVIEW_TRANSLUCENT_BLOCK;
        }
        if (layer == ChunkSectionLayer.CUTOUT) {
            return RenderTypes.cutoutMovingBlock();
        }
        return RenderTypes.solidMovingBlock();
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
            poseStack.rotateDegrees(Axis.YP, yaw);
        }
    }

    // 裁掉多余纯透明留白并居中保持正方形画幅（保留约 6% 边距），用标准 ImageIO 编码为无损 ARGB PNG。
    private static byte[] cropSquareAndEncodePng(NativeImage source) throws Exception {
        int width = source.getWidth();
        int height = source.getHeight();
        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = source.getPixel(x, y);
                int alpha = (argb >>> 24) & 0xFF;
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
        BufferedImage buffered = new BufferedImage(squareSize, squareSize, BufferedImage.TYPE_INT_ARGB);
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
                buffered.setRGB(tx, ty, source.getPixel(sx, sy));
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32_768);
        ImageIO.write(buffered, "png", baos);
        return baos.toByteArray();
    }

    // 轻量记录单层已变换顶点，在 26.3 显式 RenderPass 的 CustomFeatureRenderer 回调中直接回放到目标缓冲。
    private static final class RecordedVertexBuffer implements VertexConsumer {
        private final FloatArrayList floats = new FloatArrayList(4096);
        private final IntArrayList ints = new IntArrayList(2048);
        private boolean pendingVertex;
        private float px;
        private float py;
        private float pz;
        private int pColor = 0xFFFFFFFF;
        private float pu;
        private float pv;
        private int pOverlay = OverlayTexture.NO_OVERLAY;
        private int pLight = LightCoordsUtil.FULL_BRIGHT;
        private float pnx;
        private float pny = 1.0F;
        private float pnz;

        private boolean isEmpty() {
            flushPending();
            return ints.isEmpty();
        }

        private void replayInto(VertexConsumer target) {
            flushPending();
            int vertexCount = ints.size() / 3;
            for (int i = 0; i < vertexCount; i++) {
                int f = i * 8;
                int n = i * 3;
                target.addVertex(
                        floats.getFloat(f),
                        floats.getFloat(f + 1),
                        floats.getFloat(f + 2),
                        ints.getInt(n),
                        floats.getFloat(f + 3),
                        floats.getFloat(f + 4),
                        ints.getInt(n + 1),
                        ints.getInt(n + 2),
                        floats.getFloat(f + 5),
                        floats.getFloat(f + 6),
                        floats.getFloat(f + 7)
                );
            }
        }

        private void flushPending() {
            if (!pendingVertex) {
                return;
            }
            floats.add(px);
            floats.add(py);
            floats.add(pz);
            floats.add(pu);
            floats.add(pv);
            floats.add(pnx);
            floats.add(pny);
            floats.add(pnz);
            ints.add(pColor);
            ints.add(pOverlay);
            ints.add(pLight);
            pendingVertex = false;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            flushPending();
            px = x;
            py = y;
            pz = z;
            pColor = 0xFFFFFFFF;
            pu = 0.0F;
            pv = 0.0F;
            pOverlay = OverlayTexture.NO_OVERLAY;
            pLight = LightCoordsUtil.FULL_BRIGHT;
            pnx = 0.0F;
            pny = 1.0F;
            pnz = 0.0F;
            pendingVertex = true;
            return this;
        }

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v, int overlayCoords, int lightCoords, float nx, float ny, float nz) {
            flushPending();
            floats.add(x);
            floats.add(y);
            floats.add(z);
            floats.add(u);
            floats.add(v);
            floats.add(nx);
            floats.add(ny);
            floats.add(nz);
            ints.add(color);
            ints.add(overlayCoords);
            ints.add(lightCoords);
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            pColor = ((alpha & 0xFF) << 24) | ((red & 0xFF) << 16) | ((green & 0xFF) << 8) | (blue & 0xFF);
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            pColor = color;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            pu = u;
            pv = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            pOverlay = (u & 0xFFFF) | ((v & 0xFFFF) << 16);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            pLight = (u & 0xFFFF) | ((v & 0xFFFF) << 16);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
            pnx = normalX;
            pny = normalY;
            pnz = normalZ;
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }
    }

    // 将 FluidRenderer 输出的区块局部顶点经当前 PoseStack 变换后写入目标缓冲。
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
        public VertexConsumer addVertex(float x, float y, float z) {
            posScratch.set(x, y, z, 1.0F).mul(pose.pose());
            delegate.addVertex(posScratch.x, posScratch.y, posScratch.z);
            return this;
        }

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v, int overlayCoords, int lightCoords, float nx, float ny, float nz) {
            posScratch.set(x, y, z, 1.0F).mul(pose.pose());
            normalScratch.set(nx, ny, nz).mul(pose.normal());
            delegate.addVertex(posScratch.x, posScratch.y, posScratch.z, color, u, v, overlayCoords, lightCoords, normalScratch.x, normalScratch.y, normalScratch.z);
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            delegate.setColor(red, green, blue, alpha);
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            delegate.setColor(color);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            delegate.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            delegate.setUv3(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
            normalScratch.set(normalX, normalY, normalZ).mul(pose.normal());
            delegate.setNormal(normalScratch.x, normalScratch.y, normalScratch.z);
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            delegate.setLineWidth(width);
            return this;
        }
    }
}
