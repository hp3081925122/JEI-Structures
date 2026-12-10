package org.hp.jei_structures.jei;

import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.hp.hpslib.jei.compat.AbstractJeiCategory;
import org.hp.hpslib.jei.compat.JeiRecipeKey;
import org.hp.hpslib.jei.compat.JeiSlotCompat;
import org.hp.hpslib.jei.widget.ScrollableSlotPanelWidget;
import org.hp.hpslib.jei.widget.SlotPlacement;
import org.hp.hpslib.layout.JeiLayout;
import org.hp.hpslib.render.HpslibUiTheme;
import org.hp.hpslib.render.PanelRenderer;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.client.preview.StructurePreviewSidePanel;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3x2fStack;

import java.util.ArrayList;
import java.util.List;

// 结构索引 JEI 配方类别，复用 HPSlib 统一管理类别兼容、视口高度适配与滚动槽位面板。
public final class StructureRecipeCategory extends AbstractJeiCategory<StructureRecipe> {

    public static final JeiRecipeKey<StructureRecipe> RECIPE_KEY = JeiRecipeKey.create(JeiStructures.MODID, "structure_index", StructureRecipe.class);

    private static final int WIDTH = 204;
    private static final int MAX_HEIGHT = 202;
    private static final int MIN_HEIGHT = 80;
    private static final int CONTENT_X = 6;
    private static final int CONTENT_Y = 14;
    private static final int CONTENT_WIDTH = 198;
    private static final int TITLE_MAX_LINES = 2;
    private static final int TITLE_LINE_HEIGHT = 10;
    private static final int CONTENT_PADDING_Y = 5;
    private static final int TITLE_CENTER_Y = 6;
    private static final int FIXED_TITLE_Y = 12;
    private static final int SLOT_SPACING = 18;
    private static final int GRID_COLUMNS = 6;
    private static final int SCROLLBAR_EXTRA_WIDTH = 16;
    private static final int CARD_MARGIN = 4;
    private static final int HEADER_DIVIDER_INSET = 12;
    private static final int CARD_CONTENT_INSET_X = 11;
    private static final int JEI_FALLBACK_LEFT_MARGIN = 30;
    private static final int JEI_FALLBACK_TOP_OFFSET = 36;
    private static final Identifier INNER_CARD_TEXTURE = Identifier.fromNamespaceAndPath(JeiStructures.MODID, "textures/gui/inner_card.png");
    private static final int INNER_CARD_TEXTURE_SIZE = 16;
    private static final int INNER_CARD_NINE_SLICE_BORDER = 2;
    private static final int TITLE_WRAP_WIDTH = CONTENT_WIDTH - SCROLLBAR_EXTRA_WIDTH - 4;

    public StructureRecipeCategory(IGuiHelper guiHelper) {
        super(
                RECIPE_KEY,
                Component.translatable("jei_structures.category.structure_index"),
                guiHelper.createDrawableItemStack(createStructureBlockStack())
        );
    }

    public static ItemStack createStructureBlockStack() {
        return new ItemStack(Items.STRUCTURE_BLOCK);
    }

    @Override
    protected @Nullable Identifier getRecipeId(StructureRecipe recipe) {
        return recipe != null ? recipe.getId() : null;
    }

    @Override
    public int getWidth() {
        return WIDTH;
    }

    @Override
    public int getHeight() {
        return JeiLayout.fitHeight(MAX_HEIGHT, MIN_HEIGHT);
    }

    @Override
    public void setRecipe(IRecipeLayoutBuilder builder, StructureRecipe recipe, IFocusGroup focuses) {
        for (StructureRecipe.ContentBlock block : recipe.getContentBlocks()) {
            for (StructureRecipe.SlotDisplay slot : block.slots()) {
                var slotBuilder = builder.addSlot(slot.role(), getCardContentInsetX(), 0)
                        .setStandardSlotBackground()
                        .setSlotName(slot.slotName());
                if (slot.kind() != StructureRecipe.SlotKind.BIOME) {
                    slotBuilder.addRichTooltipCallback((IRecipeSlotView recipeSlotView, ITooltipBuilder tooltip) -> {
                        for (Component line : recipe.getSlotTooltips(slot.slotName())) {
                            tooltip.add(line);
                        }
                    });
                }
                if (slot.kind() == StructureRecipe.SlotKind.ITEM) {
                    JeiSlotCompat.addItem(slotBuilder, slot.itemStack());
                } else if (slot.kind() == StructureRecipe.SlotKind.BIOME && slot.biome() != null) {
                    slotBuilder.add(BiomeIngredient.INSTANCE, slot.biome())
                            .setCustomRenderer(BiomeIngredient.INSTANCE, BiomeIngredient.INSTANCE);
                }
            }
        }

        List<ItemStack> lookupItems = recipe.getLookupInputs();
        JeiSlotCompat.addInvisibleItems(builder, RecipeIngredientRole.INPUT, lookupItems);
        JeiSlotCompat.addInvisibleItems(builder, RecipeIngredientRole.OUTPUT, lookupItems);
    }

    @Override
    public void draw(StructureRecipe recipe, IRecipeSlotsView recipeSlotsView, GuiGraphicsExtractor guiGraphics, double mouseX, double mouseY) {
        drawFixedHeader(recipe, guiGraphics, CONTENT_X, getContentY(recipe));
        recordJeiSidePreview(recipe, guiGraphics);
    }

    // 记录当前 JEI 配方窗体左侧锚点，将结构外观图挂靠在主界面外部左侧而非正文滚动区内。
    private static void recordJeiSidePreview(StructureRecipe recipe, GuiGraphicsExtractor guiGraphics) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen currentScreen = minecraft != null ? minecraft.gui.screen() : null;
        if (currentScreen == null) {
            return;
        }
        Matrix3x2fStack matrix = guiGraphics.pose();
        int recipeScreenX = Math.round(matrix.m20());
        int recipeScreenY = Math.round(matrix.m21());
        IGuiProperties properties = JeiStructuresPlugin.getGuiProperties(currentScreen);
        int anchorLeft = properties != null ? properties.guiLeft() : recipeScreenX - JEI_FALLBACK_LEFT_MARGIN;
        int anchorTop = properties != null ? properties.guiTop() : Math.max(4, recipeScreenY - JEI_FALLBACK_TOP_OFFSET);
        StructurePreviewSidePanel.recordJeiRecipe(currentScreen, recipe, anchorLeft, anchorTop, recipeScreenY);
    }

    @Override
    public void createRecipeExtras(IRecipeExtrasBuilder builder, StructureRecipe recipe, IFocusGroup focuses) {
        var recipeSlots = builder.getRecipeSlots();
        if (recipeSlots == null) {
            JeiStructures.LOGGER.debug("Skipped JEI structure recipe extras because recipe slots are unavailable for builder {}", builder.getClass().getName());
            return;
        }
        List<IRecipeSlotDrawable> contentSlots = recipeSlots.getSlots();
        int contentY = getContentY(recipe);
        ScrollableSlotPanelWidget.builder(CONTENT_X, contentY, CONTENT_WIDTH, getHeight() - contentY)
                .contentHeight(recipe.getTotalContentHeight())
                .alwaysShowScrollbarThumb(false)
                .slots(contentSlots, getSlotPlacements(recipe))
                .contentDrawer((guiGraphics, visibleTop, visibleBottom) ->
                        drawScrollableContents(recipe, guiGraphics, 0, 0, visibleTop, visibleBottom))
                .build()
                .register(builder, contentSlots);
    }

    static void drawScrollableContents(StructureRecipe recipe, GuiGraphicsExtractor guiGraphics, int x, int y, int visibleTop, int visibleBottom) {
        Font font = Minecraft.getInstance().font;
        int currentY = y + CONTENT_PADDING_Y;
        int mergedCardX = x + getCardLeftInset();
        int mergedCardY = currentY;
        int mergedCardWidth = getCardWidth();
        int mergedCardHeight = recipe.getMergedContentHeight();
        drawInnerCard(guiGraphics, mergedCardX, mergedCardY, mergedCardWidth, mergedCardHeight);

        List<StructureRecipe.ContentBlock> blocks = recipe.getContentBlocks();
        currentY = mergedCardY;
        for (int index = 0; index < blocks.size(); index++) {
            StructureRecipe.ContentBlock block = blocks.get(index);
            int fullBlockHeight = block.getHeight(recipe);
            if (currentY + fullBlockHeight < visibleTop || currentY > visibleBottom) {
                currentY += fullBlockHeight;
                continue;
            }
            int blockY = currentY + block.getTitleStartY(recipe);
            if (block.hasTitle()) {
                int titleColor = getTitleColor(block);
                int titleLineY = blockY;
                for (Component titleLine : block.getWrappedTitle(recipe)) {
                    guiGraphics.text(font, titleLine, x + getCardContentInsetX(), titleLineY, resolveTextColor(titleLine, titleColor), false);
                    titleLineY += recipe.getTextLineHeight();
                }
                int titleLineStartX = x + getCardContentInsetX();
                int titleLineEndX = x + getContentRightEdge() - getCardContentInsetX();
                int lineColor = getTitleDividerColor(block);
                int dividerY = currentY + block.getTitleDividerY(recipe);
                guiGraphics.fill(titleLineStartX, dividerY, titleLineEndX, dividerY + 1, lineColor);
            }
            blockY = currentY + block.getTextStartY(recipe);
            int groupIndex = 0;
            for (List<Component> wrappedGroup : block.getWrappedLineGroups(recipe)) {
                for (Component wrappedLine : wrappedGroup) {
                    if (blockY + recipe.getTextLineHeight() >= visibleTop && blockY <= visibleBottom) {
                        int textColor = getTextColor(block, groupIndex);
                        guiGraphics.text(font, wrappedLine, x + getCardContentInsetX(), blockY, resolveTextColor(wrappedLine, textColor), false);
                    }
                    blockY += recipe.getTextLineHeight();
                }
                blockY += block.getExtraLineGapAfter(groupIndex);
                groupIndex++;
            }
            currentY += fullBlockHeight;
        }
    }

    static List<SlotPlacement> getSlotPlacements(StructureRecipe recipe) {
        List<SlotPlacement> placements = new ArrayList<>();
        int currentY = getHeaderContentOffset(recipe);
        for (StructureRecipe.ContentBlock block : recipe.getContentBlocks()) {
            int blockY = currentY + block.getItemStartY(recipe);
            int ingredientCount = block.slots().size();
            if (ingredientCount > 0) {
                for (int index = 0; index < ingredientCount; index++) {
                    int column = index % GRID_COLUMNS;
                    int row = index / GRID_COLUMNS;
                    int slotX = getCardContentInsetX() + column * SLOT_SPACING;
                    int slotY = blockY + row * SLOT_SPACING + 1;
                    placements.add(new SlotPlacement(slotX, slotY));
                }
            }
            currentY += block.getHeight(recipe);
        }
        return placements;
    }

    static int getTextWrapPixelWidth() {
        return getContentWidthWithoutScrollbar() - getCardContentInsetX() * 2;
    }

    static int getHeaderContentOffset(StructureRecipe recipe) {
        return CONTENT_PADDING_Y;
    }

    static int getCardContentInsetX() {
        return CARD_CONTENT_INSET_X;
    }

    static int getScrollbarWidth() {
        return SCROLLBAR_EXTRA_WIDTH;
    }

    static int getContentX() {
        return CONTENT_X;
    }

    static List<FormattedCharSequence> getTitleLines(StructureRecipe recipe) {
        return recipe.getCachedTitleLines(() -> {
            List<FormattedCharSequence> lines = Minecraft.getInstance().font.split(recipe.getDisplayName(), TITLE_WRAP_WIDTH);
            if (lines.isEmpty()) {
                return List.of(FormattedCharSequence.EMPTY);
            }
            return lines.size() > TITLE_MAX_LINES ? lines.subList(0, TITLE_MAX_LINES) : lines;
        });
    }

    static int getContentY(StructureRecipe recipe) {
        return CONTENT_Y + (getTitleLines(recipe).size() - 1) * TITLE_LINE_HEIGHT;
    }

    static int getContentWidth() {
        return CONTENT_WIDTH;
    }

    private static int getContentWidthWithoutScrollbar() {
        return CONTENT_WIDTH - getScrollbarWidth();
    }

    private static int getContentRightEdge() {
        return getContentWidthWithoutScrollbar();
    }

    private static int getCardWidth() {
        return getContentWidthWithoutScrollbar() - getCardLeftInset() * 2;
    }

    private static int getCardLeftInset() {
        return CARD_MARGIN;
    }

    private static int getTitleColor(StructureRecipe.ContentBlock block) {
        int fallback = switch (block.blockType()) {
            case SUMMARY -> 0xFF636363;
            case LEAD_DETAIL -> 0xFF151515;
            case TAIL -> 0xFF525252;
            case DEFAULT -> 0xFF5F5F5F;
        };
        return HpslibUiTheme.current().resolveSectionTextColor(fallback);
    }

    private static int getTitleDividerColor(StructureRecipe.ContentBlock block) {
        boolean strong = block.isMergedItemOnlyBlock() || switch (block.blockType()) { case LEAD_DETAIL -> true; default -> false; };
        Integer customSection = HpslibUiTheme.current().sectionTextColor();
        if (customSection != null) {
            return (customSection & 0x00FFFFFF) | (strong ? 0x60000000 : 0x38000000);
        }
        if (strong) {
            return 0x58000000;
        }
        return switch (block.blockType()) {
            case SUMMARY, TAIL -> 0x28000000;
            default -> 0x1E000000;
        };
    }

    private static int getTextColor(StructureRecipe.ContentBlock block, int groupIndex) {
        int fallback = switch (block.blockType()) {
            case SUMMARY -> groupIndex < 2 ? 0xFF717171 : 0xFF929292;
            case LEAD_DETAIL -> groupIndex == 0 ? 0xFF0B0B0B : 0xFF131313;
            case TAIL -> 0xFF777777;
            case DEFAULT -> 0xFF646464;
        };
        return HpslibUiTheme.current().resolveSectionTextColor(fallback);
    }

    // 使用可被资源包替换的半透明九宫格卡片贴图；透明模式下跳过内卡片背景以保持完全通透。
    private static void drawInnerCard(GuiGraphicsExtractor guiGraphics, int x, int y, int width, int height) {
        if (HpslibUiTheme.current().panelBackgroundMode() == HpslibUiTheme.BackgroundMode.TRANSPARENT) {
            return;
        }
        PanelRenderer.drawNineSlice(
                guiGraphics,
                INNER_CARD_TEXTURE,
                x,
                y,
                width,
                height,
                INNER_CARD_TEXTURE_SIZE,
                INNER_CARD_TEXTURE_SIZE,
                INNER_CARD_NINE_SLICE_BORDER
        );
    }

    static void drawFixedHeader(StructureRecipe recipe, GuiGraphicsExtractor guiGraphics, int x, int y) {
        Font font = Minecraft.getInstance().font;
        HpslibUiTheme.PanelTheme theme = HpslibUiTheme.current();
        int headerColor = theme.resolveHeaderTextColor(0xFF2A2A2A);
        List<FormattedCharSequence> titleLines = getTitleLines(recipe);
        int centerX = x + getContentRightEdge() / 2;
        int titleY = y - FIXED_TITLE_Y - (titleLines.size() - 1) * TITLE_LINE_HEIGHT + TITLE_CENTER_Y - font.lineHeight / 2;
        for (int index = 0; index < titleLines.size(); index++) {
            FormattedCharSequence line = titleLines.get(index);
            guiGraphics.text(font, line, centerX - font.width(line) / 2, titleY + index * TITLE_LINE_HEIGHT, headerColor, false);
        }
        int dividerY = y - 1;
        Integer customHeader = theme.headerTextColor();
        int dividerColor = customHeader != null ? (customHeader & 0x00FFFFFF) | 0x40000000 : 0x30000000;
        guiGraphics.fill(
                x + getCardContentInsetX() + HEADER_DIVIDER_INSET,
                dividerY,
                x + getContentRightEdge() - getCardContentInsetX() - HEADER_DIVIDER_INSET,
                dividerY + 1,
                dividerColor
        );
    }

    private static int resolveTextColor(Component text, int fallbackColor) {
        Integer explicitColor = text.getStyle().getColor() != null ? text.getStyle().getColor().getValue() : null;
        if (explicitColor != null) {
            return 0xFF000000 | explicitColor;
        }
        return fallbackColor;
    }
}
