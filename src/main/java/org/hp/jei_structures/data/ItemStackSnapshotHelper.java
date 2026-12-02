package org.hp.jei_structures.data;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public final class ItemStackSnapshotHelper {

    private ItemStackSnapshotHelper() {
    }

    public static StructureIndexCache.ItemStackSnapshot createSnapshot(ItemStack stack) {
        return createSnapshot(stack, null);
    }

    // 保留物品注册名与 26.1.2 DataComponentPatch 数据组件，使附魔书、药水、不祥之瓶等物品在 JEI 中完整还原。
    public static StructureIndexCache.ItemStackSnapshot createSnapshot(ItemStack stack, HolderLookup.Provider provider) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        StructureIndexCache.ItemStackSnapshot snapshot = new StructureIndexCache.ItemStackSnapshot();
        Identifier itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        snapshot.itemId = itemId != null ? itemId.toString() : "";
        if (provider != null && !stack.getComponentsPatch().isEmpty()) {
            try {
                ItemStack encodedStack = stack.copy();
                int safeCount = Math.max(1, Math.min(encodedStack.getCount(), Math.min(99, Math.max(1, encodedStack.getMaxStackSize()))));
                encodedStack.setCount(safeCount);
                Tag encoded = ItemStack.CODEC.encodeStart(provider.createSerializationContext(NbtOps.INSTANCE), encodedStack).result().orElse(null);
                if (encoded instanceof CompoundTag compoundTag && !compoundTag.isEmpty()) {
                    snapshot.stackTag = compoundTag.toString();
                }
            } catch (Exception ignored) {
            }
        }
        return isEmptySnapshot(snapshot) ? null : snapshot;
    }

    public static ItemStack parseSnapshot(StructureIndexCache.ItemStackSnapshot snapshot) {
        return parseSnapshot(snapshot, null);
    }

    public static ItemStack parseSnapshot(StructureIndexCache.ItemStackSnapshot snapshot, HolderLookup.Provider provider) {
        if (snapshot == null) {
            return ItemStack.EMPTY;
        }
        if (provider != null && snapshot.stackTag != null && !snapshot.stackTag.isBlank()) {
            try {
                CompoundTag compoundTag = TagParser.parseCompoundFully(snapshot.stackTag);
                ItemStack parsed = ItemStack.CODEC.parse(provider.createSerializationContext(NbtOps.INSTANCE), compoundTag).result().orElse(ItemStack.EMPTY);
                if (!parsed.isEmpty()) {
                    return parsed;
                }
            } catch (Exception ignored) {
            }
        }
        return createFallbackStack(snapshot.itemId);
    }

    public static String snapshotItemId(StructureIndexCache.ItemStackSnapshot snapshot) {
        return snapshot != null && snapshot.itemId != null ? snapshot.itemId : "";
    }

    public static boolean isEmptySnapshot(StructureIndexCache.ItemStackSnapshot snapshot) {
        return snapshot == null
                || ((snapshot.itemId == null || snapshot.itemId.isBlank())
                && (snapshot.stackTag == null || snapshot.stackTag.isBlank()));
    }

    public static ItemStack createFallbackStack(String itemId) {
        Identifier id = Identifier.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id).map(reference -> reference.value()).orElse(null);
        if (item == null || item == Items.AIR) {
            return ItemStack.EMPTY;
        }
        return new ItemStack(item);
    }
}
