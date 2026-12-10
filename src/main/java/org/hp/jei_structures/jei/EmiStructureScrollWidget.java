package org.hp.jei_structures.jei;

import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.Bounds;
import dev.emi.emi.api.widget.SlotWidget;
import dev.emi.emi.api.widget.Widget;
import dev.emi.emi.screen.RecipeScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import org.hp.hpslib.emi.EmiScrollableWidget;
import org.hp.hpslib.jei.widget.SlotPlacement;
import org.hp.hpslib.render.JeiScrollbarAssets;
import org.hp.hpslib.render.PanelRenderer;
import org.hp.jei_structures.client.preview.StructurePreviewSidePanel;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

// 在 EMI 结构页面中展示固定标题、可滚动结构内容卡片、缓存槽位与自定义群系图标。
public final class EmiStructureScrollWidget extends Widget implements EmiScrollableWidget {

    private static final int SLOT_SIZE = 18;
    private static final int EMI_TOP_TAB_HEIGHT = 26;
    private static final int EMI_FALLBACK_LEFT_MARGIN = 8;

    private final EmiStructureRecipe emiRecipe;
    private final StructureRecipe recipe;
    private final List<StructureRecipe.SlotDisplay> slots;
    private final List<SlotPlacement> placements;
    private final SlotWidget[] cachedItemSlots;
    private final int x;
    private final int y;
    private final int width;
    private final int height;
    private final int contentTop;
    private final int viewportHeight;
    private final int contentHeight;
    private int scrollOffset;
    private boolean draggingScrollbar;
    private int scrollbarGrabOffset;

    public EmiStructureScrollWidget(EmiStructureRecipe emiRecipe, int x, int y, int width, int height) {
        this.emiRecipe = emiRecipe;
        this.recipe = emiRecipe.getStructureRecipe();
        this.slots = collectSlots(recipe);
        this.placements = StructureRecipeCategory.getSlotPlacements(recipe);
        this.cachedItemSlots = new SlotWidget[Math.min(this.slots.size(), this.placements.size())];
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.contentTop = StructureRecipeCategory.getContentY(recipe);
        this.viewportHeight = height - contentTop;
        this.contentHeight = Math.max(viewportHeight, recipe.getTotalContentHeight());
    }

    @Override
    public Bounds getBounds() {
        return new Bounds(x, y, width, height);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        int contentX = x + StructureRecipeCategory.getContentX();
        int contentY = y + contentTop;
        int contentWidth = StructureRecipeCategory.getContentWidth();
        int contentViewportHeight = viewportHeight;

        PanelRenderer.drawPanel(guiGraphics, contentX, contentY, contentWidth, contentViewportHeight);
        StructureRecipeCategory.drawFixedHeader(recipe, guiGraphics, contentX, contentY);

        Matrix4f matrix = guiGraphics.pose().last().pose();
        int screenX = Math.round(matrix.m30());
        int screenY = Math.round(matrix.m31());
        guiGraphics.enableScissor(
                screenX + contentX + 1,
                screenY + contentY + 1,
                screenX + contentX + contentWidth - StructureRecipeCategory.getScrollbarWidth(),
                screenY + contentY + contentViewportHeight - 1
        );
        StructureRecipeCategory.drawScrollableContents(
                recipe,
                guiGraphics,
                contentX,
                contentY - scrollOffset,
                contentY,
                contentY + contentViewportHeight
        );
        drawSlots(guiGraphics, mouseX, mouseY, delta);
        guiGraphics.disableScissor();
        drawScrollbar(guiGraphics);
        renderEmiSidePreview(guiGraphics, screenX, screenY, mouseX, mouseY);
    }

    // 在 EMI 主窗体左侧外挂绘制结构外观预览框，并紧接同步给 EMI 侧边栏避让计算。
    private void renderEmiSidePreview(GuiGraphics guiGraphics, int screenX, int screenY, int localMouseX, int localMouseY) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen currentScreen = minecraft != null ? minecraft.screen : null;
        if (currentScreen == null) {
            return;
        }
        int anchorLeft;
        int anchorTop;
        if (currentScreen instanceof RecipeScreen recipeScreen) {
            Bounds screenBounds = recipeScreen.getBounds();
            anchorLeft = screenBounds.x();
            anchorTop = screenBounds.y() + EMI_TOP_TAB_HEIGHT;
        } else {
            anchorLeft = screenX + x - EMI_FALLBACK_LEFT_MARGIN;
            anchorTop = screenY + y;
        }
        StructurePreviewSidePanel.renderInlineForEmi(
                guiGraphics,
                currentScreen,
                recipe,
                screenX,
                screenY,
                anchorLeft,
                anchorTop,
                screenY + y,
                screenX + localMouseX,
                screenY + localMouseY
        );
    }

    @Override
    public List<ClientTooltipComponent> getTooltip(int mouseX, int mouseY) {
        int index = hoveredSlotIndex(mouseX, mouseY);
        if (index < 0) {
            return List.of();
        }
        StructureRecipe.SlotDisplay display = slots.get(index);
        if (display.kind() == StructureRecipe.SlotKind.ITEM && display.itemStack() != null && !display.itemStack().isEmpty()) {
            return getOrCreateItemSlot(index, display).getTooltip(mouseX, mouseY + scrollOffset);
        }
        if (display.kind() == StructureRecipe.SlotKind.BIOME && display.biome() != null) {
            return toClientTooltip(BiomeIngredient.buildTooltipLines(display.biome(), recipe.getSlotTooltips(display.slotName())));
        }
        return toClientTooltip(recipe.getSlotTooltips(display.slotName()));
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (button == 0 && getHiddenAmount() > 0 && isOverScrollbar(mouseX, mouseY)) {
            draggingScrollbar = true;
            int thumbY = scrollbarThumbY();
            int thumbHeight = scrollbarThumbHeight();
            scrollbarGrabOffset = mouseY >= thumbY && mouseY < thumbY + thumbHeight
                    ? mouseY - thumbY
                    : thumbHeight / 2;
            updateScrollFromMouse(mouseY);
            return true;
        }
        int index = hoveredSlotIndex(mouseX, mouseY);
        if (index < 0) {
            return false;
        }
        StructureRecipe.SlotDisplay display = slots.get(index);
        if (display.kind() != StructureRecipe.SlotKind.ITEM || display.itemStack() == null || display.itemStack().isEmpty()) {
            return false;
        }
        return getOrCreateItemSlot(index, display).mouseClicked(mouseX, mouseY + scrollOffset, button);
    }

    @Override
    public boolean hpslib$mouseScrolled(int mouseX, int mouseY, double delta) {
        if (!isOverContent(mouseX, mouseY) || getHiddenAmount() <= 0) {
            return false;
        }
        scrollOffset = clamp(scrollOffset - (int) Math.signum(delta) * SLOT_SIZE, 0, getHiddenAmount());
        return true;
    }

    @Override
    public boolean hpslib$mouseDragged(int mouseX, int mouseY, int button, double dragX, double dragY) {
        if (!draggingScrollbar || button != 0) {
            return false;
        }
        updateScrollFromMouse(mouseY);
        return true;
    }

    @Override
    public boolean hpslib$mouseReleased(int mouseX, int mouseY, int button) {
        if (!draggingScrollbar || button != 0) {
            return false;
        }
        draggingScrollbar = false;
        return true;
    }

    private void drawSlots(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        boolean pointerInContent = isOverContent(mouseX, mouseY);
        int adjustedMouseX = pointerInContent ? mouseX : Integer.MIN_VALUE;
        int adjustedMouseY = pointerInContent ? mouseY + scrollOffset : Integer.MIN_VALUE;
        int slotCount = cachedItemSlots.length;
        // 通过平移 PoseStack 复用缓存的物品槽组件，避免每帧重复构造 SlotWidget。
        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(0.0F, -scrollOffset, 0.0F);
        for (int index = 0; index < slotCount; index++) {
            StructureRecipe.SlotDisplay display = slots.get(index);
            SlotPlacement placement = placements.get(index);
            int baseSlotX = x + StructureRecipeCategory.getContentX() + placement.x();
            int baseSlotY = y + contentTop + placement.y();
            if (!isSlotVisible(baseSlotY - scrollOffset)) {
                continue;
            }
            if (display.kind() == StructureRecipe.SlotKind.ITEM && display.itemStack() != null && !display.itemStack().isEmpty()) {
                getOrCreateItemSlot(index, display).render(guiGraphics, adjustedMouseX, adjustedMouseY, delta);
            } else if (display.kind() == StructureRecipe.SlotKind.BIOME && display.biome() != null) {
                drawBiomeSlot(guiGraphics, display.biome(), baseSlotX, baseSlotY);
            }
        }
        guiGraphics.pose().popPose();
    }

    private SlotWidget getOrCreateItemSlot(int index, StructureRecipe.SlotDisplay display) {
        SlotWidget cached = cachedItemSlots[index];
        if (cached != null) {
            return cached;
        }
        SlotPlacement placement = placements.get(index);
        int slotX = x + StructureRecipeCategory.getContentX() + placement.x();
        int slotY = y + contentTop + placement.y();
        SlotWidget slot = new SlotWidget(EmiStack.of(display.itemStack()), slotX, slotY).drawBack(true);
        for (Component line : recipe.getSlotTooltips(display.slotName())) {
            slot.appendTooltip(line);
        }
        slot.recipeContext(emiRecipe);
        cachedItemSlots[index] = slot;
        return slot;
    }

    private void drawBiomeSlot(GuiGraphics guiGraphics, StructureBiomeIcon biome, int slotX, int slotY) {
        PanelRenderer.drawSlotFrame(guiGraphics, slotX, slotY);
        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(slotX + 1, slotY + 1, 0.0F);
        BiomeIngredient.INSTANCE.render(guiGraphics, biome);
        guiGraphics.pose().popPose();
    }

    private int hoveredSlotIndex(int mouseX, int mouseY) {
        if (!isOverContent(mouseX, mouseY)) {
            return -1;
        }
        int slotCount = Math.min(slots.size(), placements.size());
        for (int index = 0; index < slotCount; index++) {
            SlotPlacement placement = placements.get(index);
            int slotX = x + StructureRecipeCategory.getContentX() + placement.x();
            int slotY = y + contentTop + placement.y() - scrollOffset;
            if (isSlotVisible(slotY) && mouseX >= slotX && mouseX < slotX + SLOT_SIZE && mouseY >= slotY && mouseY < slotY + SLOT_SIZE) {
                return index;
            }
        }
        return -1;
    }

    private boolean isSlotVisible(int slotY) {
        int contentY = y + contentTop;
        return slotY + SLOT_SIZE > contentY && slotY < contentY + viewportHeight;
    }

    private boolean isOverContent(int mouseX, int mouseY) {
        int contentX = x + StructureRecipeCategory.getContentX();
        int contentY = y + contentTop;
        return mouseX >= contentX
                && mouseX < contentX + StructureRecipeCategory.getContentWidth()
                && mouseY >= contentY
                && mouseY < contentY + viewportHeight;
    }

    private void drawScrollbar(GuiGraphics guiGraphics) {
        int top = y + contentTop;
        int barX = scrollbarX();
        JeiScrollbarAssets.drawScrollbarTrack(guiGraphics, barX, top, JeiScrollbarAssets.SCROLLBAR_WIDTH, viewportHeight);
        JeiScrollbarAssets.drawScrollbarThumb(guiGraphics, barX + 1, scrollbarThumbY(), JeiScrollbarAssets.SCROLLBAR_WIDTH - 2, scrollbarThumbHeight());
    }

    private boolean isOverScrollbar(int mouseX, int mouseY) {
        int top = y + contentTop;
        return mouseX >= scrollbarX()
                && mouseX < scrollbarX() + JeiScrollbarAssets.SCROLLBAR_WIDTH
                && mouseY >= top
                && mouseY < top + viewportHeight;
    }

    private int scrollbarX() {
        return x + StructureRecipeCategory.getContentX() + StructureRecipeCategory.getContentWidth() - JeiScrollbarAssets.SCROLLBAR_WIDTH;
    }

    private int scrollbarThumbHeight() {
        return JeiScrollbarAssets.computeThumbHeight(viewportHeight, viewportHeight, contentHeight);
    }

    private int scrollbarThumbY() {
        int hidden = getHiddenAmount();
        float ratio = hidden <= 0 ? 0.0F : scrollOffset / (float) hidden;
        return JeiScrollbarAssets.computeThumbY(y + contentTop, viewportHeight, scrollbarThumbHeight(), ratio);
    }

    private void updateScrollFromMouse(int mouseY) {
        int trackY = y + contentTop + 1;
        int availableTrack = Math.max(1, (viewportHeight - 2) - scrollbarThumbHeight());
        int thumbTop = clamp(mouseY - scrollbarGrabOffset, trackY, trackY + availableTrack);
        scrollOffset = clamp((thumbTop - trackY) * getHiddenAmount() / availableTrack, 0, getHiddenAmount());
    }

    private int getHiddenAmount() {
        return Math.max(0, contentHeight - viewportHeight);
    }

    private static List<StructureRecipe.SlotDisplay> collectSlots(StructureRecipe recipe) {
        List<StructureRecipe.SlotDisplay> displays = new ArrayList<>();
        for (StructureRecipe.ContentBlock block : recipe.getContentBlocks()) {
            displays.addAll(block.slots());
        }
        return List.copyOf(displays);
    }

    private static List<ClientTooltipComponent> toClientTooltip(List<Component> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<ClientTooltipComponent> tooltip = new ArrayList<>(lines.size());
        for (Component line : lines) {
            tooltip.add(ClientTooltipComponent.create(line.getVisualOrderText()));
        }
        return List.copyOf(tooltip);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
