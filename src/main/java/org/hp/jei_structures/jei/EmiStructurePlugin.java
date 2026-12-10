package org.hp.jei_structures.jei;

import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.Bounds;
import dev.emi.emi.runtime.EmiReloadManager;
import dev.emi.emi.screen.RecipeScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.client.preview.StructurePreviewSidePanel;
import org.hp.jei_structures.data.StructureIndexCacheLoader;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

@EmiEntrypoint
public final class EmiStructurePlugin implements EmiPlugin {

    public static final EmiRecipeCategory STRUCTURE_INDEX = new EmiRecipeCategory(
            ResourceLocation.fromNamespaceAndPath(JeiStructures.MODID, "structure_index"),
            EmiStack.of(Items.STRUCTURE_BLOCK)
    );
    private static final AtomicBoolean CACHE_LISTENER_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean RELOAD_QUEUED = new AtomicBoolean(false);

    @Override
    public void register(EmiRegistry registry) {
        if (CACHE_LISTENER_REGISTERED.compareAndSet(false, true)) {
            StructureIndexCacheLoader.registerCacheUpdateListener(EmiStructurePlugin::scheduleRuntimeReload);
        }
        registry.addCategory(STRUCTURE_INDEX);
        // 注册左侧结构外观预览框的避让区域，防止 EMI 左侧收藏栏与预览框重叠。
        registry.addGenericExclusionArea((screen, consumer) -> {
            List<Rect2i> rects = StructurePreviewSidePanel.getExclusionRects(screen);
            if (rects.isEmpty()) {
                return;
            }
            if (screen instanceof RecipeScreen recipeScreen && !isStructureCategoryFocused(recipeScreen)) {
                return;
            }
            for (Rect2i rect : rects) {
                consumer.accept(new Bounds(rect.getX(), rect.getY(), rect.getWidth(), rect.getHeight()));
            }
        });
        var recipes = JeiStructuresPlugin.getSharedRecipes();
        for (StructureRecipe recipe : recipes) {
            registry.addRecipe(new EmiStructureRecipe(recipe));
        }
        JeiStructures.LOGGER.debug("Registered {} native EMI structure recipes", recipes.size());
    }

    // EMI 在 RecipeScreen 初始化尚未填充 tabs 时也会触发避让区域查询，安全防护空列表越界。
    private static boolean isStructureCategoryFocused(RecipeScreen recipeScreen) {
        try {
            return recipeScreen.getFocusedCategory() == STRUCTURE_INDEX;
        } catch (IndexOutOfBoundsException ignored) {
            return false;
        }
    }

    // 采集或导出更新结构索引后，在客户端主线程触发 EMI 热重载以即时展示最新结构数据。
    private static void scheduleRuntimeReload() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        if (!RELOAD_QUEUED.compareAndSet(false, true)) {
            return;
        }
        minecraft.execute(() -> {
            RELOAD_QUEUED.set(false);
            Minecraft current = Minecraft.getInstance();
            if (current == null || current.level == null || EmiReloadManager.getStatus() == 0) {
                return;
            }
            try {
                EmiReloadManager.reload();
                JeiStructures.LOGGER.info("Synchronized EMI structure index at runtime by triggering EMI reload");
            } catch (Throwable throwable) {
                JeiStructures.LOGGER.error("Failed to trigger EMI runtime reload after structure index update", throwable);
            }
        });
    }
}
