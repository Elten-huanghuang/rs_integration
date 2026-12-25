package com.huanghuang.rsintegration.feature.sidepanel.model;

import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.Collections;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.UUID;

/** 侧栏条目的只读投影。预测归零时仍保留可渲染的物品。 */
public final class PanelStack {

    private final UUID id;
    private final ItemStack stack;
    public final long timestamp;
    public final boolean craftable;
    public final boolean zeroed;

    private String cachedName;
    private String cachedModId;
    private String cachedModName;
    private String cachedRegistryId;
    private String cachedSearchKey;

    public PanelStack(UUID id, ItemStack stack, long timestamp, boolean craftable) {
        this(id, stack.copy(), timestamp, craftable, false);
    }

    private PanelStack(UUID id, ItemStack stack, long timestamp, boolean craftable, boolean zeroed) {
        this.id = id;
        this.stack = stack;
        this.zeroed = zeroed;
        this.timestamp = timestamp;
        this.craftable = craftable;
    }

    public UUID getId()          { return id; }

    /** 与 RS {@code IGridStack.getQuantity()} 一致：归零时返回 0。 */
    public int getCount()        { return zeroed ? 0 : stack.getCount(); }

    public PanelStack withQuantity(int count, long timestamp, boolean craftable) {        PanelStack next = new PanelStack(id, count > 0 ? stack.copyWithCount(count) : stack,
                timestamp, craftable, count <= 0);
        // 仅数量变化时身份与模组归属不变，直接继承不可变缓存；显示名称仍按新数量解析以兼容自定义物品。
        next.cachedSearchKey = cachedSearchKey;
        next.cachedRegistryId = cachedRegistryId;
        next.cachedModId = cachedModId;
        next.cachedModName = cachedModName;
        return next;
    }

    /** 始终返回可渲染的副本（数量 ≥ 1）。 */
    public ItemStack getStack()  { return stack.copy(); }

    /** 只读视图；仅供渲染、排序等只读消费者使用，调用方不得修改返回的 {@link ItemStack}。 */
    public ItemStack getStackView() { return stack; }

    public String getName() {
        if (cachedName == null) cachedName = stack.getHoverName().getString();
        return cachedName;
    }

    /** 物品注册键（含命名空间），按 ID 排序使用。 */
    public String getRegistryId() {
        if (cachedRegistryId == null) {
            var key = ForgeRegistries.ITEMS.getKey(stack.getItem());
            cachedRegistryId = key != null ? key.toString() : "";
        }
        return cachedRegistryId;
    }

    public String getModId() {
        if (cachedModId == null) {
            // 部分模组物品的 getCreatorModId 会返回 null，回退为 "minecraft"，
            // 避免下游排序、搜索比较器出现空指针。
            String id = stack.getItem().getCreatorModId(stack);
            cachedModId = id != null ? id : "minecraft";
        }
        return cachedModId;
    }

    public String getModName() {
        if (cachedModName == null) {
            String modId = getModId();
            cachedModName = ModList.get()
                    .getModContainerById(modId)
                    .map(c -> c.getModInfo().getDisplayName())
                    .orElse(modId);
        }
        return cachedModName;
    }

    public String searchKey() {
        if (cachedSearchKey == null) {
            cachedSearchKey = searchKeyOf(stack);
        }
        return cachedSearchKey;
    }

    public static String searchKeyOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        var itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String key = itemId != null ? itemId.toString() : "";
        String nbt = stableNbtString(stack.getTag());
        return nbt.isEmpty() ? key : key + "|" + nbt;
    }

    /** 将 CompoundTag 逐层排序后生成稳定字符串，
     *  避免 {@code CompoundTag.toString()} 因 HashMap 遍历顺序不同而不稳定。 */
    public static String stableNbtString(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) return "";
        var keys = new ArrayList<>(tag.getAllKeys());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (String key : keys) {
            if (!sb.isEmpty()) sb.append(',');
            sb.append(key).append('=');
            Tag val = tag.get(key);
            if (val instanceof CompoundTag child) {
                sb.append('{').append(stableNbtString(child)).append('}');
            } else if (val instanceof ListTag list) {
                sb.append('[');
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) sb.append(',');
                    Tag elem = list.get(i);
                    if (elem instanceof CompoundTag c) {
                        sb.append('{').append(stableNbtString(c)).append('}');
                    } else {
                        sb.append(elem);
                    }
                }
                sb.append(']');
            } else {
                sb.append(val);
            }
        }
        return sb.toString();
    }
}
