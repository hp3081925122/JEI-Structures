package org.hp.jei_structures.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import org.hp.jei_structures.JeiStructures;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class LootTableItemResolver {

    private final ResourceManager resourceManager;
    private final Registry<Item> itemRegistry;
    private final HolderLookup.Provider lookupProvider;
    private final ServerLevel lootContextLevel;
    private final RegistryOps<JsonElement> registryOps;
    private final Map<String, Set<String>> itemCache = new HashMap<>();
    private final Map<String, StructureIndexCache.LootTableDetail> detailCache = new HashMap<>();
    private final Set<String> resolvingItems = new HashSet<>();
    private final Set<String> resolvingDetails = new HashSet<>();

    public LootTableItemResolver(ResourceManager resourceManager, Registry<Item> itemRegistry, HolderLookup.Provider lookupProvider, ServerLevel lootContextLevel) {
        this.resourceManager = resourceManager;
        this.itemRegistry = itemRegistry;
        this.lookupProvider = lookupProvider;
        this.lootContextLevel = lootContextLevel;
        this.registryOps = RegistryOps.create(JsonOps.INSTANCE, lookupProvider);
    }

    public Set<String> resolveLootItems(Identifier lootTableId) {
        if (lootTableId == null) {
            return Set.of();
        }
        String key = lootTableId.toString();
        Set<String> cached = itemCache.get(key);
        if (cached != null) {
            return cached;
        }
        if (!resolvingItems.add(key)) {
            JeiStructures.LOGGER.debug("Recursive loot table reference detected while resolving items: {}", lootTableId);
            return Set.of();
        }
        try {
            StructureIndexCache.LootTableDetail detail = resolveLootTableDetail(lootTableId);
            LinkedHashSet<String> itemIds = new LinkedHashSet<>();
            if (detail != null) {
                for (StructureIndexCache.LootItemEntry entry : detail.entries) {
                    if (entry != null && entry.itemId != null && !entry.itemId.isBlank()) {
                        itemIds.add(entry.itemId);
                    }
                }
            }
            Set<String> result = Set.copyOf(itemIds);
            itemCache.put(key, result);
            return result;
        } finally {
            resolvingItems.remove(key);
        }
    }

    public StructureIndexCache.LootTableDetail resolveLootTableDetail(Identifier lootTableId) {
        if (lootTableId == null) {
            return null;
        }
        String key = lootTableId.toString();
        StructureIndexCache.LootTableDetail cached = detailCache.get(key);
        if (cached != null) {
            return copyDetail(cached);
        }
        if (!resolvingDetails.add(key)) {
            JeiStructures.LOGGER.debug("Recursive loot table reference detected while resolving details: {}", lootTableId);
            StructureIndexCache.LootTableDetail recursive = new StructureIndexCache.LootTableDetail();
            recursive.lootTableId = key;
            return recursive;
        }
        try {
            StructureIndexCache.LootTableDetail detail = buildLootTableDetail(lootTableId);
            detailCache.put(key, copyDetail(detail));
            return copyDetail(detail);
        } finally {
            resolvingDetails.remove(key);
        }
    }

    private StructureIndexCache.LootTableDetail buildLootTableDetail(Identifier lootTableId) {
        StructureIndexCache.LootTableDetail detail = new StructureIndexCache.LootTableDetail();
        detail.lootTableId = lootTableId.toString();
        JsonObject json = readJson(toLootTableLocation(lootTableId));
        if (json == null) {
            json = readJson(toLegacyLootTableLocation(lootTableId));
        }
        if (json == null) {
            JeiStructures.LOGGER.debug("Loot table resource was not found: {}", lootTableId);
            return detail;
        }
        appendLootTablePools(detail.entries, lootTableId, json, List.of(), List.of(), List.of(), "");
        detail.entries.sort(Comparator
                .comparing((StructureIndexCache.LootItemEntry entry) -> StructureText(entry.itemId), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(entry -> entry.itemId, String.CASE_INSENSITIVE_ORDER));
        return detail;
    }

    private void appendLootTablePools(
            List<StructureIndexCache.LootItemEntry> output,
            Identifier rootLootTableId,
            JsonObject tableJson,
            List<StructureIndexCache.LootTextEntry> inheritedChanceNotes,
            List<StructureIndexCache.LootTextEntry> inheritedCountNotes,
            List<JsonElement> inheritedFunctions,
            String pathPrefix
    ) {
        JsonArray pools = getArray(tableJson, "pools");
        if (pools == null) {
            return;
        }
        List<JsonElement> tableModifierElements = getFunctionElements(tableJson);
        List<JsonElement> tableFunctions = mergeFunctionElements(inheritedFunctions, tableModifierElements);
        List<StructureIndexCache.LootTextEntry> tableCountNotes = mergeNotes(inheritedCountNotes, describeFunctions(tableModifierElements));
        String prefix = pathPrefix == null || pathPrefix.isEmpty() ? "" : pathPrefix + "/";
        for (int poolIndex = 0; poolIndex < pools.size(); poolIndex++) {
            JsonElement poolElement = pools.get(poolIndex);
            if (poolElement == null || !poolElement.isJsonObject()) {
                continue;
            }
            JsonObject pool = poolElement.getAsJsonObject();
            JsonArray entries = getArray(pool, "entries");
            if (entries == null || entries.isEmpty()) {
                continue;
            }
            int totalWeight = estimateTotalWeight(entries);
            String rollsText = describeNumberProvider(pool.get("rolls"), "1");
            String bonusRollsText = describeNumberProvider(pool.get("bonus_rolls"), "0");
            List<StructureIndexCache.LootTextEntry> poolConditions = mergeNotes(inheritedChanceNotes, describeConditions(getConditionElements(pool)));
            List<JsonElement> poolModifierElements = getFunctionElements(pool);
            List<JsonElement> poolFunctions = mergeFunctionElements(tableFunctions, poolModifierElements);
            List<StructureIndexCache.LootTextEntry> poolCountNotes = mergeNotes(tableCountNotes, describeFunctions(poolModifierElements));
            for (int entryIndex = 0; entryIndex < entries.size(); entryIndex++) {
                JsonElement entryElement = entries.get(entryIndex);
                appendEntries(
                        output,
                        rootLootTableId,
                        entryElement,
                        totalWeight,
                        rollsText,
                        bonusRollsText,
                        poolConditions,
                        poolCountNotes,
                        poolFunctions,
                        prefix + "pool[" + poolIndex + "].entry[" + entryIndex + "]"
                );
            }
        }
    }

    private void appendEntries(
            List<StructureIndexCache.LootItemEntry> output,
            Identifier rootLootTableId,
            JsonElement element,
            int totalWeight,
            String rollsText,
            String bonusRollsText,
            List<StructureIndexCache.LootTextEntry> inheritedChanceNotes,
            List<StructureIndexCache.LootTextEntry> inheritedCountNotes,
            List<JsonElement> inheritedFunctions,
            String entryPath
    ) {
        if (element == null || !element.isJsonObject()) {
            return;
        }
        JsonObject object = element.getAsJsonObject();
        String type = normalizeMinecraftId(getString(object, "type"));
        List<JsonElement> entryConditionElements = getConditionElements(object);
        List<JsonElement> entryModifierElements = getFunctionElements(object);
        List<StructureIndexCache.LootTextEntry> mergedChanceNotes = mergeNotes(inheritedChanceNotes, describeConditions(entryConditionElements));
        List<StructureIndexCache.LootTextEntry> mergedCountNotes = mergeNotes(inheritedCountNotes, describeFunctions(entryModifierElements));
        List<JsonElement> mergedFunctions = mergeFunctionElements(inheritedFunctions, entryModifierElements);
        int weight = Math.max(getInt(object, "weight", 1), 1);
        int quality = getInt(object, "quality", 0);
        List<StructureIndexCache.LootTextEntry> chanceNotes = mergeNotes(List.of(buildRelativeWeightNote(weight, totalWeight)), mergedChanceNotes);

        if ("minecraft:item".equals(type)) {
            Identifier itemId = getIdentifier(object, "name");
            if (itemId != null && BuiltInRegistries.ITEM.containsKey(itemId)) {
                ItemStack stack = applyFunctions(createBaseStack(itemId), rootLootTableId, mergedFunctions, entryPath + "/item:" + itemId);
                output.add(createLootItemEntry(stack, weight, quality, rollsText, bonusRollsText, chanceNotes, finalizeCountNotes(mergedCountNotes)));
            }
            return;
        }

        if ("minecraft:tag".equals(type)) {
            // MC 26.3 标签条目改用 items 字段（常带 # 前缀），保留 name 作为旧版/模组兼容回退。
            Identifier tagId = getTagIdentifier(object, "items");
            if (tagId == null) {
                tagId = getTagIdentifier(object, "name");
            }
            if (tagId == null) {
                return;
            }
            List<String> tagItems = expandTag(tagId);
            List<StructureIndexCache.LootTextEntry> tagChanceNotes = mergeNotes(chanceNotes, List.of(note("jei_structures.loot_note.tag_expansion", tagId.toString())));
            for (String itemId : tagItems) {
                ItemStack stack = applyFunctions(ItemStackSnapshotHelper.createFallbackStack(itemId), rootLootTableId, mergedFunctions, entryPath + "/tag:" + itemId);
                output.add(createLootItemEntry(stack, weight, quality, rollsText, bonusRollsText, tagChanceNotes, finalizeCountNotes(mergedCountNotes)));
            }
            return;
        }

        if ("minecraft:loot_table".equals(type)) {
            JsonElement valueElement = object.get("value");
            if (valueElement != null && valueElement.isJsonObject()) {
                appendLootTablePools(
                        output,
                        rootLootTableId,
                        valueElement.getAsJsonObject(),
                        chanceNotes,
                        mergedCountNotes,
                        mergedFunctions,
                        entryPath + "/inline_loot_table"
                );
                return;
            }
            // 原版嵌套战利品表使用 value 字段，保留 name 作为旧版/模组兼容回退。
            Identifier childLootTable = getIdentifier(object, "value");
            if (childLootTable == null) {
                childLootTable = getIdentifier(object, "name");
            }
            if (childLootTable == null) {
                return;
            }
            List<StructureIndexCache.LootTextEntry> childChanceNotes = mergeNotes(chanceNotes, List.of(note("jei_structures.loot_note.nested_loot_table", childLootTable.toString())));
            StructureIndexCache.LootTableDetail childDetail = resolveLootTableDetail(childLootTable);
            if (childDetail != null && childDetail.entries != null && !childDetail.entries.isEmpty()) {
                for (StructureIndexCache.LootItemEntry childEntry : childDetail.entries) {
                    if (childEntry == null || childEntry.itemId == null || childEntry.itemId.isBlank()) {
                        continue;
                    }
                    ItemStack stack = applyFunctions(
                            restoreStack(childEntry),
                            rootLootTableId,
                            mergedFunctions,
                            entryPath + "/loot_table:" + childLootTable + "/child:" + childEntry.itemId
                    );
                    output.add(createLootItemEntry(stack, weight, quality, rollsText, bonusRollsText, childChanceNotes, finalizeCountNotes(mergedCountNotes)));
                }
            } else {
                for (String itemId : resolveLootItems(childLootTable)) {
                    ItemStack stack = applyFunctions(
                            ItemStackSnapshotHelper.createFallbackStack(itemId),
                            rootLootTableId,
                            mergedFunctions,
                            entryPath + "/loot_table:" + childLootTable + "/item:" + itemId
                    );
                    output.add(createLootItemEntry(stack, weight, quality, rollsText, bonusRollsText, childChanceNotes, finalizeCountNotes(mergedCountNotes)));
                }
            }
            return;
        }

        if ("minecraft:alternatives".equals(type) || "minecraft:sequence".equals(type) || "minecraft:group".equals(type)) {
            JsonArray children = getArray(object, "children");
            if (children == null) {
                return;
            }
            for (int childIndex = 0; childIndex < children.size(); childIndex++) {
                JsonElement child = children.get(childIndex);
                appendEntries(output, rootLootTableId, child, totalWeight, rollsText, bonusRollsText, mergedChanceNotes, mergedCountNotes, mergedFunctions, entryPath + "/child[" + childIndex + "]");
            }
            return;
        }

        JsonArray children = getArray(object, "children");
        if (children != null) {
            for (int childIndex = 0; childIndex < children.size(); childIndex++) {
                JsonElement child = children.get(childIndex);
                appendEntries(output, rootLootTableId, child, totalWeight, rollsText, bonusRollsText, mergedChanceNotes, mergedCountNotes, mergedFunctions, entryPath + "/child[" + childIndex + "]");
            }
        }
        JsonArray nestedEntries = getArray(object, "entries");
        if (nestedEntries != null) {
            for (int childIndex = 0; childIndex < nestedEntries.size(); childIndex++) {
                JsonElement child = nestedEntries.get(childIndex);
                appendEntries(output, rootLootTableId, child, totalWeight, rollsText, bonusRollsText, mergedChanceNotes, mergedCountNotes, mergedFunctions, entryPath + "/entry[" + childIndex + "]");
            }
        }
    }

    private int estimateTotalWeight(JsonArray entries) {
        int totalWeight = 0;
        for (JsonElement element : entries) {
            totalWeight += estimateWeight(element);
        }
        return Math.max(totalWeight, 0);
    }

    private int estimateWeight(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return 0;
        }
        JsonObject object = element.getAsJsonObject();
        String type = normalizeMinecraftId(getString(object, "type"));
        if ("minecraft:alternatives".equals(type) || "minecraft:sequence".equals(type) || "minecraft:group".equals(type)) {
            JsonArray children = getArray(object, "children");
            if (children == null) {
                return 0;
            }
            int total = 0;
            for (JsonElement child : children) {
                total += estimateWeight(child);
            }
            return total;
        }
        if ("minecraft:empty".equals(type)) {
            return 0;
        }
        return Math.max(getInt(object, "weight", 1), 1);
    }

    private StructureIndexCache.LootItemEntry createLootItemEntry(ItemStack stack, int weight, int quality, String rollsText, String bonusRollsText, List<StructureIndexCache.LootTextEntry> chanceNotes, List<StructureIndexCache.LootTextEntry> countNotes) {
        StructureIndexCache.LootItemEntry entry = new StructureIndexCache.LootItemEntry();
        StructureIndexCache.ItemStackSnapshot snapshot = ItemStackSnapshotHelper.createSnapshot(stack, lookupProvider);
        entry.itemId = snapshot != null ? ItemStackSnapshotHelper.snapshotItemId(snapshot) : "";
        entry.itemStackTag = snapshot != null && snapshot.stackTag != null ? snapshot.stackTag : "";
        entry.weight = weight;
        entry.quality = quality;
        entry.rollsText = fallbackText(rollsText, "1");
        entry.bonusRollsText = fallbackText(bonusRollsText, "0");
        entry.chanceNotes = copyNotes(chanceNotes);
        entry.countNotes = copyNotes(countNotes);
        entry.chanceText = notesToEnglish(entry.chanceNotes, "Unknown relative weight");
        entry.countText = notesToEnglish(entry.countNotes, "Default count");
        return entry;
    }

    private ItemStack createBaseStack(Identifier itemId) {
        if (itemId == null || !BuiltInRegistries.ITEM.containsKey(itemId)) {
            return ItemStack.EMPTY;
        }
        Item item = BuiltInRegistries.ITEM.get(itemId).map(reference -> reference.value()).orElse(null);
        return item != null ? new ItemStack(item) : ItemStack.EMPTY;
    }

    private ItemStack restoreStack(StructureIndexCache.LootItemEntry entry) {
        if (entry == null) {
            return ItemStack.EMPTY;
        }
        StructureIndexCache.ItemStackSnapshot snapshot = new StructureIndexCache.ItemStackSnapshot();
        snapshot.itemId = entry.itemId != null ? entry.itemId : "";
        snapshot.stackTag = entry.itemStackTag != null ? entry.itemStackTag : "";
        return ItemStackSnapshotHelper.parseSnapshot(snapshot, lookupProvider);
    }

    private ItemStack applyFunctions(ItemStack originalStack, Identifier lootTableId, List<JsonElement> functionElements, String entryPath) {
        if (originalStack == null || originalStack.isEmpty() || functionElements == null || functionElements.isEmpty() || lootContextLevel == null) {
            return originalStack;
        }
        ItemStack stack = originalStack.copy();
        LootContext context = null;
        for (JsonElement functionElement : functionElements) {
            if (functionElement == null || functionElement.isJsonNull()) {
                continue;
            }
            if (isExplorationMapFunction(functionElement)) {
                // 跳过原版 exploration_map 同步搜图，避免导出阶段阻塞主线程并触发真实世界区块生成与地图数据写入。
                if (stack.is(Items.MAP)) {
                    stack = new ItemStack(Items.FILLED_MAP, Math.max(1, stack.getCount()));
                }
                continue;
            }
            clampStackCount(stack);
            LootItemFunction function = decodeFunction(functionElement);
            if (function == null) {
                continue;
            }
            if (context == null) {
                context = createFunctionContext(lootTableId, entryPath);
            }
            try {
                ItemStack modified = function.apply(stack, context);
                if (modified != null) {
                    stack = modified;
                }
                clampStackCount(stack);
            } catch (Exception exception) {
                JeiStructures.LOGGER.debug("Failed to apply loot function while resolving {} at {}", lootTableId, entryPath, exception);
            }
        }
        return stack;
    }

    // 兼容 MC 26.3（"type" 字段与 filtered/sequence 嵌套）与旧版（"function" 字段），拦截所有 exploration_map 同步搜图。
    private static boolean isExplorationMapFunction(JsonElement functionElement) {
        if (functionElement == null || !functionElement.isJsonObject()) {
            return false;
        }
        JsonObject object = functionElement.getAsJsonObject();
        String fn = resolveTypeId(object, "type", "function");
        if ("minecraft:exploration_map".equals(fn)) {
            return true;
        }
        for (String nestedKey : new String[]{"modifier", "modifiers", "functions", "on_pass", "on_fail"}) {
            if (!object.has(nestedKey)) {
                continue;
            }
            for (JsonElement nested : collectElements(object.get(nestedKey))) {
                if (isExplorationMapFunction(nested)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void clampStackCount(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        int maxStackSize = Math.max(1, stack.getMaxStackSize());
        if (stack.getCount() > maxStackSize) {
            stack.setCount(maxStackSize);
        }
    }

    private LootContext createFunctionContext(Identifier lootTableId, String entryPath) {
        LootParams params = new LootParams.Builder(lootContextLevel)
                .withParameter(LootContextParams.ORIGIN, Vec3.ZERO)
                .create(LootContextParamSets.CHEST);
        return new LootContext.Builder(params)
                .withOptionalRandomSeed(computeSeed(lootTableId, entryPath))
                .withQueriedLootTableId(lootTableId)
                .create(Optional.empty());
    }

    private LootItemFunction decodeFunction(JsonElement functionElement) {
        try {
            return LootItemFunctions.DIRECT_CODEC.parse(registryOps, functionElement).result().orElse(null);
        } catch (Exception exception) {
            JeiStructures.LOGGER.debug("Failed to decode loot function: {}", functionElement, exception);
            return null;
        }
    }

    // 规范化战利品表 JSON 中省略命名空间的原版简写标识（如 "item" -> "minecraft:item"）。
    private static String normalizeMinecraftId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.indexOf(':') < 0 ? "minecraft:" + trimmed : trimmed;
    }

    private static List<JsonElement> mergeFunctionElements(List<JsonElement> inheritedFunctions, List<JsonElement> localFunctions) {
        boolean hasInherited = inheritedFunctions != null && !inheritedFunctions.isEmpty();
        boolean hasLocal = localFunctions != null && !localFunctions.isEmpty();
        if (!hasInherited && !hasLocal) {
            return List.of();
        }
        List<JsonElement> merged = new ArrayList<>();
        if (hasInherited) {
            merged.addAll(inheritedFunctions);
        }
        if (hasLocal) {
            merged.addAll(localFunctions);
        }
        return List.copyOf(merged);
    }

    // 读取 MC 26.3 单数/对象或数组形式的 modifier，并兼容旧版 modifiers / functions 字段。
    private static List<JsonElement> getFunctionElements(JsonObject object) {
        if (object == null) {
            return List.of();
        }
        List<JsonElement> result = new ArrayList<>();
        appendCollectedElements(result, object.get("modifier"));
        appendCollectedElements(result, object.get("modifiers"));
        appendCollectedElements(result, object.get("functions"));
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    // 读取 MC 26.3 单数/对象、数组或谓词引用的 condition，并兼容旧版 conditions 字段。
    private static List<JsonElement> getConditionElements(JsonObject object) {
        if (object == null) {
            return List.of();
        }
        List<JsonElement> result = new ArrayList<>();
        appendCollectedElements(result, object.get("condition"));
        appendCollectedElements(result, object.get("conditions"));
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    private static List<JsonElement> collectElements(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return List.of();
        }
        List<JsonElement> result = new ArrayList<>();
        appendCollectedElements(result, element);
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    private static void appendCollectedElements(List<JsonElement> target, JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            for (JsonElement value : element.getAsJsonArray()) {
                if (value != null && !value.isJsonNull()) {
                    target.add(value);
                }
            }
            return;
        }
        if (element.isJsonObject() || element.isJsonPrimitive()) {
            target.add(element);
        }
    }

    private static String resolveTypeId(JsonObject object, String primaryKey, String legacyKey) {
        String raw = getString(object, primaryKey);
        if (raw.isBlank() && legacyKey != null) {
            raw = getString(object, legacyKey);
        }
        return normalizeMinecraftId(raw);
    }

    private static Identifier getTagIdentifier(JsonObject object, String key) {
        String value = getString(object, key);
        if (value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("#")) {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed.isBlank() ? null : Identifier.tryParse(trimmed);
    }

    private static long computeSeed(Identifier lootTableId, String entryPath) {
        long value = 0x9E3779B97F4A7C15L;
        if (lootTableId != null) {
            value ^= lootTableId.toString().hashCode();
        }
        if (entryPath != null && !entryPath.isBlank()) {
            value = value * 31L + entryPath.hashCode();
        }
        return value == 0L ? 1L : value;
    }

    private StructureIndexCache.LootTextEntry buildRelativeWeightNote(int weight, int totalWeight) {
        if (weight <= 0 || totalWeight <= 0) {
            return note("jei_structures.loot_note.relative_weight_unknown");
        }
        double percent = (double) weight * 100.0D / (double) totalWeight;
        return note("jei_structures.loot_note.relative_weight", String.valueOf(weight), String.valueOf(totalWeight), formatDecimal(percent));
    }

    private String describeNumberProvider(JsonElement element, String fallback) {
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        if (element.isJsonPrimitive()) {
            return element.getAsJsonPrimitive().getAsString();
        }
        if (!element.isJsonObject()) {
            return fallback;
        }
        JsonObject object = element.getAsJsonObject();
        String type = normalizeMinecraftId(getString(object, "type"));
        if (object.has("value")) {
            return describeNumberProvider(object.get("value"), fallback);
        }
        if ("minecraft:uniform".equals(type)) {
            return buildRangeText(object.get("min"), object.get("max"));
        }
        if ("minecraft:binomial".equals(type)) {
            return "n=" + describeNumberProvider(object.get("n"), "?") + ", p=" + describeNumberProvider(object.get("p"), "?");
        }
        if ("minecraft:score".equals(type)) {
            return "scoreboard";
        }
        if (object.has("min") || object.has("max")) {
            return buildRangeText(object.get("min"), object.get("max"));
        }
        return type.isBlank() ? fallback : simplifyKey(type);
    }

    private String buildRangeText(JsonElement minElement, JsonElement maxElement) {
        String minText = describeNumberProvider(minElement, "?");
        String maxText = describeNumberProvider(maxElement, "?");
        if (minText.equals(maxText)) {
            return minText;
        }
        return minText + "~" + maxText;
    }

    // 原版 minecraft:random_chance 使用 0~1 概率值，展示给带百分号的翻译键时换算为百分数（如 0.75 -> 75）。
    private String describeChancePercentage(JsonElement element, String fallback) {
        Double numeric = extractConstantNumber(element);
        if (numeric != null) {
            return formatCompactPercentage(numeric * 100.0D);
        }
        return describeNumberProvider(element, fallback);
    }

    private static Double extractConstantNumber(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            return element.getAsDouble();
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            String type = normalizeMinecraftId(getString(object, "type"));
            if (("minecraft:constant".equals(type) || type.isBlank()) && object.has("value") && object.get("value").isJsonPrimitive() && object.get("value").getAsJsonPrimitive().isNumber()) {
                return object.get("value").getAsDouble();
            }
        }
        return null;
    }

    private static String formatCompactPercentage(double percent) {
        double rounded = Math.rint(percent * 100.0D) / 100.0D;
        if (Math.abs(rounded - Math.rint(rounded)) < 1.0E-6D) {
            return Long.toString(Math.round(rounded));
        }
        String formatted = String.format(Locale.ROOT, "%.2f", rounded);
        while (formatted.contains(".") && (formatted.endsWith("0") || formatted.endsWith("."))) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        return formatted;
    }

    private List<StructureIndexCache.LootTextEntry> describeConditions(List<JsonElement> conditionElements) {
        if (conditionElements == null || conditionElements.isEmpty()) {
            return List.of();
        }
        List<StructureIndexCache.LootTextEntry> descriptions = new ArrayList<>();
        for (JsonElement conditionElement : conditionElements) {
            if (conditionElement == null || conditionElement.isJsonNull()) {
                continue;
            }
            if (conditionElement.isJsonPrimitive()) {
                String ref = normalizeMinecraftId(conditionElement.getAsString());
                if (!ref.isBlank()) {
                    descriptions.add(note("jei_structures.loot_note.condition_type", simplifyKey(ref)));
                }
                continue;
            }
            if (!conditionElement.isJsonObject()) {
                continue;
            }
            JsonObject condition = conditionElement.getAsJsonObject();
            String type = resolveTypeId(condition, "type", "condition");
            if (type.isBlank()) {
                continue;
            }
            if ("minecraft:random_chance".equals(type)) {
                descriptions.add(note("jei_structures.loot_note.condition_random_chance", describeChancePercentage(condition.get("chance"), "?")));
                continue;
            }
            if ("minecraft:random_chance_with_looting".equals(type)) {
                descriptions.add(note("jei_structures.loot_note.condition_random_chance_with_looting", describeNumberProvider(condition.get("chance"), "?"), describeNumberProvider(condition.get("looting_multiplier"), "?")));
                continue;
            }
            descriptions.add(note("jei_structures.loot_note.condition_type", simplifyKey(type)));
        }
        return List.copyOf(descriptions);
    }

    private List<StructureIndexCache.LootTextEntry> describeFunctions(List<JsonElement> functionElements) {
        if (functionElements == null || functionElements.isEmpty()) {
            return List.of();
        }
        List<StructureIndexCache.LootTextEntry> descriptions = new ArrayList<>();
        for (JsonElement functionElement : functionElements) {
            if (functionElement == null || functionElement.isJsonNull()) {
                continue;
            }
            if (functionElement.isJsonPrimitive()) {
                String ref = normalizeMinecraftId(functionElement.getAsString());
                if (!ref.isBlank()) {
                    descriptions.add(note("jei_structures.loot_note.function_type", simplifyKey(ref)));
                }
                continue;
            }
            if (!functionElement.isJsonObject()) {
                continue;
            }
            JsonObject function = functionElement.getAsJsonObject();
            String type = resolveTypeId(function, "type", "function");
            if (type.isBlank()) {
                continue;
            }
            if ("minecraft:set_count".equals(type)) {
                descriptions.add(note("jei_structures.loot_note.count_set", describeNumberProvider(function.get("count"), "?")));
                continue;
            }
            if ("minecraft:limit_count".equals(type)) {
                JsonObject limitObject = function.has("limit") && function.get("limit").isJsonObject()
                        ? function.getAsJsonObject("limit")
                        : function;
                descriptions.add(note("jei_structures.loot_note.count_limit", buildRangeText(limitObject.get("min"), limitObject.get("max"))));
                continue;
            }
            descriptions.add(note("jei_structures.loot_note.function_type", simplifyKey(type)));
        }
        return List.copyOf(descriptions);
    }

    private List<StructureIndexCache.LootTextEntry> finalizeCountNotes(List<StructureIndexCache.LootTextEntry> countNotes) {
        if (countNotes == null || countNotes.isEmpty()) {
            return List.of(note("jei_structures.loot_note.count_default"));
        }
        return copyNotes(countNotes);
    }

    private List<String> expandTag(Identifier tagId) {
        LinkedHashSet<String> itemIds = new LinkedHashSet<>();
        for (Holder<Item> holder : itemRegistry.getTagOrEmpty(TagKey.create(Registries.ITEM, tagId))) {
            Identifier itemId = itemRegistry.getKey(holder.value());
            if (itemId != null) {
                itemIds.add(itemId.toString());
            }
        }
        return itemIds.stream()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    private JsonObject readJson(Identifier location) {
        try {
            Optional<Resource> resource = resourceManager.getResource(location);
            if (resource.isEmpty()) {
                return null;
            }
            try (Reader reader = resource.get().openAsReader()) {
                JsonElement json = JsonParser.parseReader(reader);
                return json != null && json.isJsonObject() ? json.getAsJsonObject() : null;
            }
        } catch (Exception exception) {
            JeiStructures.LOGGER.warn("Failed to read loot table: {}", location, exception);
            return null;
        }
    }

    private Identifier toLootTableLocation(Identifier lootTableId) {
        return Identifier.fromNamespaceAndPath(lootTableId.getNamespace(), "loot_table/" + lootTableId.getPath() + ".json");
    }

    private Identifier toLegacyLootTableLocation(Identifier lootTableId) {
        return Identifier.fromNamespaceAndPath(lootTableId.getNamespace(), "loot_tables/" + lootTableId.getPath() + ".json");
    }

    private static StructureIndexCache.LootTableDetail copyDetail(StructureIndexCache.LootTableDetail source) {
        StructureIndexCache.LootTableDetail copy = new StructureIndexCache.LootTableDetail();
        if (source == null) {
            return copy;
        }
        copy.lootTableId = source.lootTableId != null ? source.lootTableId : "";
        for (StructureIndexCache.LootItemEntry sourceEntry : source.entries) {
            if (sourceEntry == null) {
                continue;
            }
            StructureIndexCache.LootItemEntry entry = new StructureIndexCache.LootItemEntry();
            entry.itemId = sourceEntry.itemId != null ? sourceEntry.itemId : "";
            entry.itemStackTag = sourceEntry.itemStackTag != null ? sourceEntry.itemStackTag : "";
            entry.weight = sourceEntry.weight;
            entry.quality = sourceEntry.quality;
            entry.rollsText = sourceEntry.rollsText != null ? sourceEntry.rollsText : "";
            entry.bonusRollsText = sourceEntry.bonusRollsText != null ? sourceEntry.bonusRollsText : "";
            entry.chanceText = sourceEntry.chanceText != null ? sourceEntry.chanceText : "";
            entry.countText = sourceEntry.countText != null ? sourceEntry.countText : "";
            entry.chanceNotes = copyNotes(sourceEntry.chanceNotes);
            entry.countNotes = copyNotes(sourceEntry.countNotes);
            copy.entries.add(entry);
        }
        return copy;
    }

    private static JsonArray getArray(JsonObject object, String key) {
        if (object == null || !object.has(key) || !object.get(key).isJsonArray()) {
            return null;
        }
        return object.getAsJsonArray(key);
    }

    private static String getString(JsonObject object, String key) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) {
            return "";
        }
        return object.get(key).getAsString();
    }

    private static int getInt(JsonObject object, String key, int fallback) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) {
            return fallback;
        }
        try {
            return object.get(key).getAsInt();
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static Identifier getIdentifier(JsonObject object, String key) {
        String value = getString(object, key);
        return value.isBlank() ? null : Identifier.tryParse(value);
    }

    private static String fallbackText(String text, String fallback) {
        return text == null || text.isBlank() ? fallback : text;
    }

    private static List<StructureIndexCache.LootTextEntry> mergeNotes(List<StructureIndexCache.LootTextEntry> first, List<StructureIndexCache.LootTextEntry> second) {
        List<StructureIndexCache.LootTextEntry> result = new ArrayList<>();
        result.addAll(copyNotes(first));
        result.addAll(copyNotes(second));
        return List.copyOf(result);
    }

    private static List<StructureIndexCache.LootTextEntry> copyNotes(List<StructureIndexCache.LootTextEntry> source) {
        if (source == null || source.isEmpty()) {
            return new ArrayList<>();
        }
        List<StructureIndexCache.LootTextEntry> result = new ArrayList<>(source.size());
        for (StructureIndexCache.LootTextEntry sourceEntry : source) {
            if (sourceEntry == null || sourceEntry.translationKey == null || sourceEntry.translationKey.isBlank()) {
                continue;
            }
            StructureIndexCache.LootTextEntry entry = new StructureIndexCache.LootTextEntry();
            entry.translationKey = sourceEntry.translationKey;
            entry.args = sourceEntry.args != null ? new ArrayList<>(sourceEntry.args) : new ArrayList<>();
            result.add(entry);
        }
        return result;
    }

    private static StructureIndexCache.LootTextEntry note(String translationKey, String... args) {
        StructureIndexCache.LootTextEntry entry = new StructureIndexCache.LootTextEntry();
        entry.translationKey = translationKey != null ? translationKey : "";
        if (args != null) {
            for (String arg : args) {
                entry.args.add(arg != null ? arg : "");
            }
        }
        return entry;
    }

    private static String notesToEnglish(List<StructureIndexCache.LootTextEntry> notes, String fallback) {
        if (notes == null || notes.isEmpty()) {
            return fallback;
        }
        List<String> parts = new ArrayList<>();
        for (StructureIndexCache.LootTextEntry note : notes) {
            String text = noteToEnglish(note);
            if (!text.isBlank()) {
                parts.add(text);
            }
        }
        return parts.isEmpty() ? fallback : String.join("; ", parts);
    }

    private static String noteToEnglish(StructureIndexCache.LootTextEntry note) {
        if (note == null || note.translationKey == null) {
            return "";
        }
        List<String> args = note.args != null ? note.args : List.of();
        return switch (note.translationKey) {
            case "jei_structures.loot_note.relative_weight_unknown" -> "Unknown relative weight";
            case "jei_structures.loot_note.relative_weight" -> "Relative weight " + arg(args, 0) + "/" + arg(args, 1) + " (~" + arg(args, 2) + "%)";
            case "jei_structures.loot_note.tag_expansion" -> "Tag expansion: " + arg(args, 0);
            case "jei_structures.loot_note.nested_loot_table" -> "Nested loot table: " + arg(args, 0);
            case "jei_structures.loot_note.condition_random_chance" -> "Random chance " + arg(args, 0) + "%";
            case "jei_structures.loot_note.condition_random_chance_with_looting" -> "Random chance " + arg(args, 0) + ", looting bonus " + arg(args, 1);
            case "jei_structures.loot_note.condition_type" -> "Condition: " + arg(args, 0);
            case "jei_structures.loot_note.count_default" -> "Default count";
            case "jei_structures.loot_note.count_set" -> "Count " + arg(args, 0);
            case "jei_structures.loot_note.count_limit" -> "Limit count " + arg(args, 0);
            case "jei_structures.loot_note.function_type" -> "Function: " + arg(args, 0);
            default -> "";
        };
    }

    private static String arg(List<String> args, int index) {
        if (args == null || index < 0 || index >= args.size()) {
            return "";
        }
        return args.get(index);
    }

    private static String simplifyKey(String key) {
        if (key == null || key.isBlank()) {
            return "";
        }
        Identifier id = Identifier.tryParse(key);
        String raw = id != null ? id.getPath() : key;
        return raw.replace('_', ' ').toLowerCase(Locale.ROOT);
    }

    private static String formatDecimal(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.00001D) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String StructureText(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return "";
        }
        Identifier id = Identifier.tryParse(itemId);
        if (id == null) {
            return itemId;
        }
        return BuiltInRegistries.ITEM.get(id)
                .map(reference -> reference.value().getName(reference.value().getDefaultInstance()).getString())
                .orElse(itemId);
    }
}
