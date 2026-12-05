package org.hp.jei_structures.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.hp.hpslib.render.PanelRenderer;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.jei.StructureRecipeCategory;
import org.hp.jei_structures.jei.StructureTextHelper;

public final class CurrentStructureToast implements Toast {

    private static final ResourceLocation TOAST_BACKGROUND_TEXTURE =
            new ResourceLocation(JeiStructures.MODID, "textures/gui/toast_background.png");
    private static final int TOAST_TEXTURE_SIZE = 32;
    private static final int TOAST_NINE_SLICE_BORDER = 4;
    private static final long DISPLAY_TIME_MS = 5000L;
    private static final int WIDTH = 180;
    private static final int TEXT_X = 35;
    private static final int TEXT_WIDTH = WIDTH - TEXT_X - 8;
    private final Component title;
    private final Component hint;
    private final ItemStack icon;

    private CurrentStructureToast(String structureId) {
        this.title = Component.translatable("jei_structures.toast.current_structure", StructureTextHelper.getStructureComponent(structureId));
        this.hint = Component.translatable("jei_structures.toast.open_jei_hint", JeiStructuresClientEvents.OPEN_CURRENT_STRUCTURE.getTranslatedKeyMessage());
        this.icon = StructureRecipeCategory.createStructureBlockStack();
    }

    // 将当前结构提示加入 Minecraft Toast 队列。
    public static void show(String structureId) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getToasts() != null) {
            minecraft.getToasts().addToast(new CurrentStructureToast(structureId));
            JeiStructures.LOGGER.debug("Displayed current structure toast: {}", structureId);
        }
    }

    // 绘制结构名称、按键提示和结构方块图标。
    @Override
    public Visibility render(GuiGraphics graphics, ToastComponent toastComponent, long timeSinceLastVisible) {
        drawBackground(graphics);
        graphics.renderFakeItem(icon, 8, 8);
        Font font = toastComponent.getMinecraft().font;
        drawAdaptive(graphics, font, title, TEXT_X, 7, 0xAA00AA);
        drawAdaptive(graphics, font, hint, TEXT_X, 18, 0x222222);
        double duration = DISPLAY_TIME_MS * toastComponent.getNotificationDisplayTimeMultiplier();
        return timeSinceLastVisible >= duration ? Visibility.HIDE : Visibility.SHOW;
    }

    @Override
    public int width() {
        return WIDTH;
    }

    // 自适应压缩过长的结构名称和按键提示，避免 Toast 文本越界。
    private static void drawAdaptive(GuiGraphics graphics, Font font, Component component, int x, int y, int color) {
        String text = component.getString();
        int width = font.width(text);
        if (width <= TEXT_WIDTH) {
            graphics.drawString(font, component, x, y, color, false);
            return;
        }
        float scale = Mth.clamp((float) TEXT_WIDTH / (float) width, 0.75F, 1.0F);
        if (scale > 0.75F) {
            graphics.pose().pushPose();
            graphics.pose().translate(x, y, 0);
            graphics.pose().scale(scale, scale, 1.0F);
            graphics.drawString(font, component, 0, 0, color, false);
            graphics.pose().popPose();
            return;
        }
        graphics.drawString(font, font.plainSubstrByWidth(text, TEXT_WIDTH - font.width("...")) + "...", x, y, color, false);
    }

    // 使用可被资源包替换的九宫格贴图绘制结构提示 Toast 背景。
    private static void drawBackground(GuiGraphics graphics) {
        PanelRenderer.drawNineSlice(
                graphics,
                TOAST_BACKGROUND_TEXTURE,
                0,
                0,
                WIDTH,
                32,
                TOAST_TEXTURE_SIZE,
                TOAST_TEXTURE_SIZE,
                TOAST_NINE_SLICE_BORDER
        );
    }
}
