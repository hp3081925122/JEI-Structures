package org.hp.jei_structures.client.preview;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.hp.hpslib.render.HpslibUiTheme;
import org.hp.hpslib.render.PanelRenderer;
import org.jetbrains.annotations.Nullable;

// 点击 JEI/EMI 结构外观缩略图后弹出的居中大图预览窗口，自适应 GUI 缩放 1~4，按 ESC 或点击任意位置返回原界面。
@OnlyIn(Dist.CLIENT)
public final class StructurePreviewScreen extends Screen {

    private static final int MAX_PANEL_SIZE = 240;
    private static final int MIN_PANEL_SIZE = 104;
    private static final int HEADER_HEIGHT = 20;
    private static final int IMAGE_PADDING = 8;

    private final @Nullable Screen parentScreen;
    private final String structureId;

    public StructurePreviewScreen(@Nullable Screen parentScreen, Component title, String structureId) {
        super(title != null ? title : Component.empty());
        this.parentScreen = parentScreen;
        this.structureId = structureId;
    }

    public static void open(Component title, String structureId) {
        if (!StructurePreviewClientStore.hasPreview(structureId)) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        minecraft.setScreen(new StructurePreviewScreen(minecraft.screen, title, structureId));
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderTransparentBackground(guiGraphics);
        int panelWidth = Math.max(MIN_PANEL_SIZE, Math.min(Math.min(width - 28, height - 32), MAX_PANEL_SIZE));
        int panelHeight = Math.min(height - 20, panelWidth + HEADER_HEIGHT);
        int innerWidth = panelWidth - IMAGE_PADDING * 2;
        int innerHeight = panelHeight - HEADER_HEIGHT - IMAGE_PADDING;
        int imageAreaSize = Math.max(48, Math.min(innerWidth - 8, innerHeight - 8));
        int left = (width - panelWidth) / 2;
        int top = (height - panelHeight) / 2;

        HpslibUiTheme.PanelTheme theme = HpslibUiTheme.current();
        drawModalWindow(guiGraphics, left, top, panelWidth, panelHeight, theme);

        boolean transparentTheme = theme.panelBackgroundMode() == HpslibUiTheme.BackgroundMode.TRANSPARENT;
        int titleColor = transparentTheme ? 0xFFF2F2F2 : theme.resolveHeaderTextColor(0xFF2A2A2A);
        guiGraphics.drawString(font, title, left + (panelWidth - font.width(title)) / 2, top + 6, titleColor, transparentTheme);

        int innerLeft = left + IMAGE_PADDING;
        int innerTop = top + HEADER_HEIGHT;
        PanelRenderer.drawPanel(guiGraphics, innerLeft, innerTop, innerWidth, innerHeight, theme);

        StructurePreviewClientStore.LoadedPreview preview = StructurePreviewClientStore.getOrLoad(structureId);
        if (preview != null && preview.isValid()) {
            int imageX = innerLeft + (innerWidth - imageAreaSize) / 2;
            int imageY = innerTop + (innerHeight - imageAreaSize) / 2;
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            guiGraphics.blit(
                    preview.location(),
                    imageX,
                    imageY,
                    imageAreaSize,
                    imageAreaSize,
                    0.0F,
                    0.0F,
                    preview.width(),
                    preview.height(),
                    preview.width(),
                    preview.height()
            );
            RenderSystem.disableBlend();
        }
    }

    // 绘制不透明外窗底板（对齐原版/JEI 窗体质感），供独立大图弹窗与左侧外挂预览面板复用。
    static void drawModalWindow(GuiGraphics guiGraphics, int left, int top, int width, int height, HpslibUiTheme.PanelTheme theme) {
        if (theme.panelBackgroundMode() == HpslibUiTheme.BackgroundMode.TRANSPARENT) {
            guiGraphics.fill(left, top, left + width, top + height, 0xE61C1F26);
            guiGraphics.fill(left, top, left + width, top + 1, 0xFF606878);
            guiGraphics.fill(left, top + height - 1, left + width, top + height, 0xFF101218);
            guiGraphics.fill(left, top, left + 1, top + height, 0xFF606878);
            guiGraphics.fill(left + width - 1, top, left + width, top + height, 0xFF101218);
            return;
        }
        // 外圈 1px 深边 + 原版立体斜角高光/阴影 + 实心浅灰面板底色。
        guiGraphics.fill(left, top, left + width, top + height, 0xFF000000);
        guiGraphics.fill(left + 1, top + 1, left + width - 1, top + height - 1, 0xFFC6C6C6);
        guiGraphics.fill(left + 1, top + 1, left + width - 2, top + 3, 0xFFFFFFFF);
        guiGraphics.fill(left + 1, top + 1, left + 3, top + height - 2, 0xFFFFFFFF);
        guiGraphics.fill(left + 2, top + height - 3, left + width - 1, top + height - 1, 0xFF555555);
        guiGraphics.fill(left + width - 3, top + 2, left + width - 1, top + height - 1, 0xFF555555);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        onClose();
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) {
            minecraft.setScreen(parentScreen);
        }
    }
}
