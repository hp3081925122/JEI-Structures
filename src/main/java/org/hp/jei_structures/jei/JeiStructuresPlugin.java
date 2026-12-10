package org.hp.jei_structures.jei;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.handlers.IGlobalGuiHandler;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.api.recipe.advanced.ISimpleRecipeManagerPlugin;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IModIngredientRegistration;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import org.hp.jei_structures.JeiStructures;
import org.hp.jei_structures.client.preview.StructurePreviewClientStore;
import org.hp.jei_structures.client.preview.StructurePreviewSidePanel;
import org.hp.jei_structures.compat.EmiStructureRecipeOpener;
import org.hp.jei_structures.data.StructureIndexCache;
import org.hp.jei_structures.data.StructureIndexCacheLoader;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@JeiPlugin
public final class JeiStructuresPlugin implements IModPlugin {

    private static volatile CachedRecipes cachedRecipes;
    private static volatile IJeiRuntime runtime;
    private static volatile StructureRecipeCategory category;
    private static volatile List<StructureRecipe> registeredJeiRecipes = List.of();
    private static final Set<ResourceLocation> REGISTERED_BIOME_IDS = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean RUNTIME_SYNC_QUEUED = new AtomicBoolean(false);
    private final ResourceLocation pluginId = ResourceLocation.fromNamespaceAndPath(JeiStructures.MODID, "plugin");

    @Override
    public ResourceLocation getPluginUid() {
        return pluginId;
    }

    @Override
    public void registerIngredients(IModIngredientRegistration registration) {
        List<StructureBiomeIcon> biomes = buildBiomeIngredients(StructureIndexCacheLoader.load());
        REGISTERED_BIOME_IDS.clear();
        for (StructureBiomeIcon biome : biomes) {
            if (biome != null && biome.biomeId() != null) {
                REGISTERED_BIOME_IDS.add(biome.biomeId());
            }
        }
        registration.register(BiomeIngredient.INSTANCE, biomes, BiomeIngredient.INSTANCE, BiomeIngredient.INSTANCE);
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        StructureRecipeCategory structureCategory = new StructureRecipeCategory(registration.getJeiHelpers().getGuiHelper());
        category = structureCategory;
        registration.addRecipeCategories(structureCategory);
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        List<StructureRecipe> initialRecipes = getSharedRecipes();
        registeredJeiRecipes = initialRecipes;
        StructureRecipeCategory.RECIPE_KEY.registerRecipes(registration, initialRecipes);
    }

    @Override
    public void registerRecipeCatalysts(IRecipeCatalystRegistration registration) {
        StructureRecipeCategory.RECIPE_KEY.registerCatalyst(registration, StructureRecipeCategory.createStructureBlockStack());
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        // 向 JEI 申报左侧外挂预览框区域，使左侧书签栏自动避让不产生重叠。
        registration.addGlobalGuiHandler(new IGlobalGuiHandler() {
            @Override
            public Collection<Rect2i> getGuiExtraAreas() {
                Minecraft minecraft = Minecraft.getInstance();
                return StructurePreviewSidePanel.getExclusionRects(minecraft != null ? minecraft.screen : null);
            }
        });
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration registration) {
        StructureRecipeCategory.RECIPE_KEY.registerLookupPlugin(registration, new StructureRecipeLookupPlugin());
    }

    // 保存 JEI 运行时对象并监听索引更新，确保采集自动导出后无需重启即可查看最新结构数据。
    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
        StructureIndexCacheLoader.registerCacheUpdateListener(JeiStructuresPlugin::scheduleRuntimeSync);
        scheduleRuntimeSync();

        JeiStructures.LOGGER.debug("JEI runtime became available for current structure opener");
    }

    @Override
    public void onRuntimeUnavailable() {
        runtime = null;
        registeredJeiRecipes = List.of();
        REGISTERED_BIOME_IDS.clear();

        JeiStructures.LOGGER.debug("JEI runtime became unavailable for current structure opener");
    }

    // 投递到客户端渲染线程同步 JEI 运行时配方与新增群系，避免在服务端线程或查询遍历期间直接改动 JEI 内部表。
    public static void scheduleRuntimeSync() {
        if (runtime == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        if (!RUNTIME_SYNC_QUEUED.compareAndSet(false, true)) {
            return;
        }
        minecraft.execute(JeiStructuresPlugin::syncRuntimeRecipesOnMainThread);
    }

    private static void syncRuntimeRecipesOnMainThread() {
        RUNTIME_SYNC_QUEUED.set(false);
        IJeiRuntime currentRuntime = runtime;
        if (currentRuntime == null) {
            return;
        }
        try {
            StructurePreviewClientStore.invalidate();
            StructureIndexCache cache = StructureIndexCacheLoader.load();
            List<StructureBiomeIcon> addedBiomes = new ArrayList<>();
            for (StructureBiomeIcon biome : buildBiomeIngredients(cache)) {
                if (biome != null && biome.biomeId() != null && REGISTERED_BIOME_IDS.add(biome.biomeId())) {
                    addedBiomes.add(biome);
                }
            }
            if (!addedBiomes.isEmpty()) {
                currentRuntime.getIngredientManager().addIngredientsAtRuntime(BiomeIngredient.INSTANCE, addedBiomes);
            }

            List<StructureRecipe> latestRecipes = getSharedRecipes();
            List<StructureRecipe> previousRecipes = registeredJeiRecipes;
            if (latestRecipes == previousRecipes) {
                return;
            }
            if (previousRecipes != null && !previousRecipes.isEmpty()) {
                currentRuntime.getRecipeManager().hideRecipes(StructureRecipeCategory.RECIPE_KEY.raw(), previousRecipes);
            }
            if (!latestRecipes.isEmpty()) {
                currentRuntime.getRecipeManager().addRecipes(StructureRecipeCategory.RECIPE_KEY.raw(), latestRecipes);
            }
            currentRuntime.getRecipeManager().unhideRecipeCategory(StructureRecipeCategory.RECIPE_KEY.raw());
            registeredJeiRecipes = latestRecipes;
            JeiStructures.LOGGER.info(
                    "Synchronized JEI structure recipes at runtime: hiddenOld={}, addedNew={}, addedBiomes={}",
                    previousRecipes != null ? previousRecipes.size() : 0,
                    latestRecipes.size(),
                    addedBiomes.size()
            );
        } catch (Throwable throwable) {
            JeiStructures.LOGGER.error("Failed to synchronize JEI structure recipes at runtime", throwable);
        }
    }

    // 通过 JEI 公共屏幕接口读取 RecipesGui 精确外框（含左侧催化剂与选项按钮宽度）。
    static @Nullable IGuiProperties getGuiProperties(@Nullable Screen screen) {
        IJeiRuntime currentRuntime = runtime;
        if (currentRuntime == null || screen == null) {
            return null;
        }
        return currentRuntime.getScreenHelper().getGuiProperties(screen).orElse(null);
    }

    // 根据当前结构 ID 打开 EMI 原生页面，失败时回退到 JEI 页面。
    public static boolean openStructureRecipe(String structureId) {
        if (structureId == null || structureId.isBlank()) {
            return false;
        }
        List<StructureRecipe> matchedRecipes = getSharedRecipes().stream()
                .filter(recipe -> structureId.equals(recipe.getStructureId()))
                .toList();
        if (matchedRecipes.isEmpty()) {
            JeiStructures.LOGGER.debug("Cannot open current structure recipe because it is not present in the client cache: {}", structureId);
            return false;
        }
        if (ModList.get().isLoaded("emi") && EmiStructureRecipeOpener.open(matchedRecipes.get(0))) {
            return true;
        }
        IJeiRuntime currentRuntime = runtime;
        StructureRecipeCategory currentCategory = category;
        if (currentRuntime == null || currentCategory == null) {
            JeiStructures.LOGGER.debug(
                    "Cannot open current structure recipe through JEI: runtimeAvailable={}, categoryAvailable={}, structureId={}",
                    currentRuntime != null,
                    currentCategory != null,
                    structureId
            );
            return false;
        }
        currentRuntime.getRecipesGui().showRecipes(currentCategory, matchedRecipes, List.of());
        JeiStructures.LOGGER.debug("Opened current structure recipe through JEI: {}", structureId);
        return true;
    }

    public static List<StructureRecipe> getSharedRecipes() {
        StructureIndexCache cache = StructureIndexCacheLoader.load();
        CachedRecipes snapshot = cachedRecipes;
        if (snapshot != null && snapshot.sourceCache == cache) {
            return snapshot.recipes;
        }
        synchronized (JeiStructuresPlugin.class) {
            snapshot = cachedRecipes;
            if (snapshot == null || snapshot.sourceCache != cache) {
                cachedRecipes = new CachedRecipes(cache, buildRecipes(cache));
            }
            return cachedRecipes.recipes;
        }
    }

    private static List<StructureRecipe> buildRecipes(StructureIndexCache cache) {
        List<StructureRecipe> recipes = new ArrayList<>();
        for (StructureIndexCache.StructureEntry entry : cache.structures) {
            recipes.add(new StructureRecipe(entry));
        }
        return List.copyOf(recipes);
    }

    private static List<StructureBiomeIcon> buildBiomeIngredients(StructureIndexCache cache) {
        Map<ResourceLocation, List<String>> biomeDimensions = new LinkedHashMap<>();
        for (StructureIndexCache.StructureEntry entry : cache.structures) {
            addBiomeIds(biomeDimensions, entry.resolvedGenerationBiomes, entry.generationBiomeDimensions);
            addBiomeIds(biomeDimensions, entry.generationBiomes, entry.generationBiomeDimensions);
        }
        return biomeDimensions.entrySet().stream()
                .map(entry -> new StructureBiomeIcon(entry.getKey(), entry.getValue()))
                .toList();
    }

    private static void addBiomeIds(Map<ResourceLocation, List<String>> biomeDimensions, List<String> rawIds, Map<String, List<String>> dimensionsByBiome) {
        for (String rawId : rawIds) {
            if (rawId == null || rawId.isBlank() || rawId.startsWith("#")) {
                continue;
            }
            ResourceLocation id = ResourceLocation.tryParse(rawId);
            if (id != null) {
                biomeDimensions.putIfAbsent(id, dimensionsByBiome.getOrDefault(rawId, List.of()));
            }
        }
    }

    private record CachedRecipes(StructureIndexCache sourceCache, List<StructureRecipe> recipes) {
    }

    private static final class StructureRecipeLookupPlugin implements ISimpleRecipeManagerPlugin<StructureRecipe> {

        private volatile CachedLookup cachedLookup;

        private StructureRecipeLookupPlugin() {
        }

        @Override
        public boolean isHandledInput(ITypedIngredient<?> ingredient) {
            return getMatchedRecipes(ingredient) != null;
        }

        @Override
        public boolean isHandledOutput(ITypedIngredient<?> ingredient) {
            return getMatchedRecipes(ingredient) != null;
        }

        @Override
        public List<StructureRecipe> getRecipesForInput(ITypedIngredient<?> ingredient) {
            List<StructureRecipe> recipes = getMatchedRecipes(ingredient);
            return recipes != null ? recipes : List.of();
        }

        @Override
        public List<StructureRecipe> getRecipesForOutput(ITypedIngredient<?> ingredient) {
            List<StructureRecipe> recipes = getMatchedRecipes(ingredient);
            return recipes != null ? recipes : List.of();
        }

        @Override
        public List<StructureRecipe> getAllRecipes() {
            return getLookup().recipes;
        }

        private List<StructureRecipe> getMatchedRecipes(ITypedIngredient<?> ingredient) {
            CachedLookup lookup = getLookup();
            return ingredient.getItemStack()
                    .map(ItemStack::getItem)
                    .map(lookup.recipesByItem::get)
                    .orElse(null);
        }

        private CachedLookup getLookup() {
            List<StructureRecipe> recipes = getSharedRecipes();
            if (runtime != null && recipes != registeredJeiRecipes) {
                scheduleRuntimeSync();
            }
            CachedLookup snapshot = cachedLookup;
            if (snapshot != null && snapshot.recipes == recipes) {
                return snapshot;
            }
            synchronized (this) {
                snapshot = cachedLookup;
                if (snapshot == null || snapshot.recipes != recipes) {
                    cachedLookup = new CachedLookup(recipes, indexRecipes(recipes));
                }
                return cachedLookup;
            }
        }

        private static Map<Item, List<StructureRecipe>> indexRecipes(List<StructureRecipe> recipes) {
            Map<Item, Set<StructureRecipe>> deduplicatedIndex = new IdentityHashMap<>();
            for (StructureRecipe recipe : recipes) {
                addStacks(deduplicatedIndex, recipe.getLookupInputs(), recipe);
            }
            Map<Item, List<StructureRecipe>> index = new IdentityHashMap<>();
            for (Map.Entry<Item, Set<StructureRecipe>> entry : deduplicatedIndex.entrySet()) {
                index.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
            return Collections.unmodifiableMap(index);
        }

        private static void addStacks(Map<Item, Set<StructureRecipe>> index, List<ItemStack> stacks, StructureRecipe recipe) {
            for (ItemStack stack : stacks) {
                index.computeIfAbsent(stack.getItem(), item -> new LinkedHashSet<>()).add(recipe);
            }
        }

        private record CachedLookup(List<StructureRecipe> recipes, Map<Item, List<StructureRecipe>> recipesByItem) {
        }
    }
}
