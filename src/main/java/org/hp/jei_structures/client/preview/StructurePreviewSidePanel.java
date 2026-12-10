package org.hp.jei_structures.client.preview;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ScreenEvent;
import org.hp.hpslib.render.HpslibUiTheme;
import org.hp.hpslib.render.PanelRenderer;
import org.hp.jei_structures.jei.StructureRecipe;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

// 负责在 JEI 与 EMI 结构界面的主窗体左侧外挂绘制结构外观预览框，避免占用正文信息区并同步申报避让区域。
@OnlyIn(Dist.CLIENT)
public final class StructurePreviewSidePanel {

    private static final int MAX_PANEL_SIZE = 112;
    private static final int MIN_PANEL_SIZE = 48;
    private static final int SCREEN_EDGE_MARGIN = 4;
    private static final int DOCK_GAP = 3;
    private static final int STACK_GAP = 4;
    private static final int EXCLUSION_PADDING = 2;
    private static final int EMI_TOP_LEFT_HEADER_WIDTH = 96;
    private static final int EMI_TOP_LEFT_HEADER_BOTTOM = 24;
    private static final float JEI_OVERLAY_Z_OFFSET = 50.0F;

    private static final List<ActivePanel> PENDING_FRAME_PANELS = new ArrayList<>(2);
    private static List<ActivePanel> committedPanels = List.of();
    private static @Nullable Screen committedScreen;
    private static boolean drawnInlineThisFrame;

    private StructurePreviewSidePanel() {
    }

    // 在每帧界面绘制开始前重置本帧累积记录；若已切换到其他界面则立即清空旧面板状态。
    public static void onScreenRenderPre(ScreenEvent.Render.Pre event) {
        PENDING_FRAME_PANELS.clear();
        drawnInlineThisFrame = false;
        if (committedScreen != event.getScreen()) {
            committedPanels = List.of();
            committedScreen = null;
        }
    }

    // EMI 渲染路径：在控件内部关闭裁剪后直接按屏幕坐标绘制，确保位于 EMI 侧边栏与悬浮提示底层。
    public static void renderInlineForEmi(
            GuiGraphics guiGraphics,
            @Nullable Screen screen,
            @Nullable StructureRecipe recipe,
            int widgetScreenX,
            int widgetScreenY,
            int anchorLeft,
            int anchorTop,
            int recipeTop,
            int screenMouseX,
            int screenMouseY
    ) {
        ActivePanel panel = tryAddPendingPanel(screen, recipe, anchorLeft, anchorTop, recipeTop, true);
        if (panel == null) {
            return;
        }
        committedScreen = screen;
        committedPanels = List.copyOf(PENDING_FRAME_PANELS);
        drawnInlineThisFrame = true;

        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(-widgetScreenX, -widgetScreenY, 0.0F);
        renderPanel(guiGraphics, panel, screenMouseX, screenMouseY);
        guiGraphics.pose().popPose();
    }

    // JEI 渲染路径：记录本帧可见结构及其锚点，待 RecipesGui 裁剪结束后在屏幕后置阶段统一绘制。
    public static void recordJeiRecipe(
            @Nullable Screen screen,
            @Nullable StructureRecipe recipe,
            int anchorLeft,
            int anchorTop,
            int recipeTop
    ) {
        tryAddPendingPanel(screen, recipe, anchorLeft, anchorTop, recipeTop, false);
    }

    // 在屏幕后置事件高优先级阶段提交本帧面板，并在非 EMI 内联路径下完成 JEI 左侧面板绘制。
    public static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        if (PENDING_FRAME_PANELS.isEmpty()) {
            committedPanels = List.of();
            committedScreen = null;
            return;
        }
        committedScreen = screen;
        committedPanels = List.copyOf(PENDING_FRAME_PANELS);
        PENDING_FRAME_PANELS.clear();

        if (drawnInlineThisFrame) {
            return;
        }
        GuiGraphics guiGraphics = event.getGuiGraphics();
        int mouseX = event.getMouseX();
        int mouseY = event.getMouseY();
        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(0.0F, 0.0F, JEI_OVERLAY_Z_OFFSET);
        for (ActivePanel panel : committedPanels) {
            renderPanel(guiGraphics, panel, mouseX, mouseY);
        }
        guiGraphics.pose().popPose();
    }

    // 拦截左侧外挂预览框上的鼠标左键点击，打开居中放大的独立预览弹窗。
    public static void onScreenMouseClickedPre(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != InputConstants.MOUSE_BUTTON_LEFT) {
            return;
        }
        Screen screen = event.getScreen();
        if (screen == null || screen != committedScreen || committedPanels.isEmpty()) {
            return;
        }
        double mouseX = event.getMouseX();
        double mouseY = event.getMouseY();
        for (ActivePanel panel : committedPanels) {
            if (panel.contains(mouseX, mouseY)) {
                event.setCanceled(true);
                StructurePreviewScreen.open(panel.title(), panel.structureId());
                return;
            }
        }
    }

    // 返回当前界面左侧外挂预览框的避让矩形，供 JEI 书签栏与 EMI 收藏栏自动避让。
    public static List<Rect2i> getExclusionRects(@Nullable Screen screen) {
        if (screen == null || screen != committedScreen || committedPanels.isEmpty()) {
            return List.of();
        }
        List<Rect2i> rects = new ArrayList<>(committedPanels.size());
        for (ActivePanel panel : committedPanels) {
            rects.add(panel.exclusionBounds());
        }
        return rects;
    }

    public static void clear() {
        PENDING_FRAME_PANELS.clear();
        committedPanels = List.of();
        committedScreen = null;
        drawnInlineThisFrame = false;
    }

    private static @Nullable ActivePanel tryAddPendingPanel(
            @Nullable Screen screen,
            @Nullable StructureRecipe recipe,
            int anchorLeft,
            int anchorTop,
            int recipeTop,
            boolean avoidEmiTopLeftHeader
    ) {
        if (screen == null || recipe == null || !StructurePreviewClientStore.hasPreview(recipe.getStructureId())) {
            return null;
        }
        int preferredTop;
        if (PENDING_FRAME_PANELS.isEmpty()) {
            preferredTop = anchorTop;
        } else {
            ActivePanel previous = PENDING_FRAME_PANELS.get(PENDING_FRAME_PANELS.size() - 1);
            int previousBottom = previous.bounds().getY() + previous.bounds().getHeight();
            preferredTop = Math.max(previousBottom + STACK_GAP, recipeTop);
        }
        Rect2i bounds = computePanelBounds(
                screen.width,
                screen.height,
                anchorLeft,
                preferredTop,
                avoidEmiTopLeftHeader,
                !PENDING_FRAME_PANELS.isEmpty()
        );
        if (bounds == null) {
            return null;
        }
        int exLeft = Math.max(0, bounds.getX() - EXCLUSION_PADDING);
        int exTop = Math.max(0, bounds.getY() - EXCLUSION_PADDING);
        int exRight = Math.min(screen.width, Math.max(bounds.getX() + bounds.getWidth() + EXCLUSION_PADDING, anchorLeft));
        int exBottom = Math.min(screen.height, bounds.getY() + bounds.getHeight() + EXCLUSION_PADDING);
        Rect2i exclusionBounds = new Rect2i(
                exLeft,
                exTop,
                Math.max(0, exRight - exLeft),
                Math.max(0, exBottom - exTop)
        );
        ActivePanel panel = new ActivePanel(screen, recipe.getDisplayName(), recipe.getStructureId(), bounds, exclusionBounds);
        PENDING_FRAME_PANELS.add(panel);
        return panel;
    }

    private static @Nullable Rect2i computePanelBounds(
            int screenWidth,
            int screenHeight,
            int anchorLeft,
            int preferredTop,
            boolean avoidEmiTopLeftHeader,
            boolean stackedSecondary
    ) {
        int availableLeft = anchorLeft - DOCK_GAP - SCREEN_EDGE_MARGIN;
        if (availableLeft < MIN_PANEL_SIZE) {
            return null;
        }
        int maxByHeight = screenHeight - SCREEN_EDGE_MARGIN * 2;
        if (maxByHeight < MIN_PANEL_SIZE) {
            return null;
        }
        int panelSize = Math.min(MAX_PANEL_SIZE, Math.min(availableLeft, maxByHeight));
        int panelLeft = anchorLeft - DOCK_GAP - panelSize;

        int minTop = SCREEN_EDGE_MARGIN;
        if (avoidEmiTopLeftHeader && panelLeft < EMI_TOP_LEFT_HEADER_WIDTH) {
            minTop = Math.max(minTop, EMI_TOP_LEFT_HEADER_BOTTOM);
        }
        int maxTop = screenHeight - SCREEN_EDGE_MARGIN - panelSize;
        if (maxTop < minTop) {
            return null;
        }
        if (stackedSecondary && preferredTop > maxTop) {
            return null;
        }
        int panelTop = Math.max(minTop, Math.min(preferredTop, maxTop));
        return new Rect2i(panelLeft, panelTop, panelSize, panelSize);
    }

    private static void renderPanel(GuiGraphics guiGraphics, ActivePanel panel, int mouseX, int mouseY) {
        StructurePreviewClientStore.LoadedPreview preview = StructurePreviewClientStore.getOrLoad(panel.structureId());
        if (preview == null || !preview.isValid()) {
            return;
        }
        int left = panel.bounds().getX();
        int top = panel.bounds().getY();
        int size = panel.bounds().getWidth();
        int outerPadding = size < 72 ? 4 : 5;
        int innerLeft = left + outerPadding;
        int innerTop = top + outerPadding;
        int innerSize = size - outerPadding * 2;
        int imageInset = size < 72 ? 2 : 3;
        int imageSize = Math.max(16, innerSize - imageInset * 2);
        int imageX = innerLeft + (innerSize - imageSize) / 2;
        int imageY = innerTop + (innerSize - imageSize) / 2;

        HpslibUiTheme.PanelTheme theme = HpslibUiTheme.current();
        StructurePreviewScreen.drawModalWindow(guiGraphics, left, top, size, size, theme);
        PanelRenderer.drawPanel(guiGraphics, innerLeft, innerTop, innerSize, innerSize, theme);

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        guiGraphics.blit(
                preview.location(),
                imageX,
                imageY,
                imageSize,
                imageSize,
                0.0F,
                0.0F,
                preview.width(),
                preview.height(),
                preview.width(),
                preview.height()
        );
        RenderSystem.disableBlend();

        if (panel.contains(mouseX, mouseY)) {
            int highlight = 0x80FFFFFF;
            guiGraphics.fill(innerLeft + 1, innerTop + 1, innerLeft + innerSize - 1, innerTop + 2, highlight);
            guiGraphics.fill(innerLeft + 1, innerTop + innerSize - 2, innerLeft + innerSize - 1, innerTop + innerSize - 1, highlight);
            guiGraphics.fill(innerLeft + 1, innerTop + 2, innerLeft + 2, innerTop + innerSize - 2, highlight);
            guiGraphics.fill(innerLeft + innerSize - 2, innerTop + 2, innerLeft + innerSize - 1, innerTop + innerSize - 2, highlight);
        }
    }

    private record ActivePanel(
            Screen screen,
            Component title,
            String structureId,
            Rect2i bounds,
            Rect2i exclusionBounds
    ) {
        private boolean contains(double mouseX, double mouseY) {
            return mouseX >= bounds.getX()
                    && mouseX < bounds.getX() + bounds.getWidth()
                    && mouseY >= bounds.getY()
                    && mouseY < bounds.getY() + bounds.getHeight();
        }
    }
}
