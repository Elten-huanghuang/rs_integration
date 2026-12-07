package com.huanghuang.rsintegration.crafting.support;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 构造保留翻译键的合成提示和缺料说明。 */
public final class CraftingText {
    private CraftingText() {}

    /** 保持物品名翻译组件未展开，交给客户端按本地语言渲染。 */
    public static Component craftCompletedMessage(@Nullable ItemStack output, int executions) {
        Component name = output == null || output.isEmpty()
                ? Component.translatable("rsi.plan.unknown_item") : output.getHoverName().copy();
        return Component.translatable("rsi.generic.craft_completed", name, Math.max(1, executions));
    }

    public static Component describeIngredient(Ingredient ingredient) {
        for (ItemStack stack : ingredient.getItems()) {
            if (!stack.isEmpty()) {
                if (!stack.hasTag()) {
                    return missingMaterialName(stack.getDescriptionId());
                }
                // 带 NBT 的物品可能走客户端逻辑取名，服务端只发翻译键。
                return Component.translatable(stack.getDescriptionId());
            }
        }
        return Component.translatable("rsi.plan.unknown_item");
    }

    /** 生成客户端渲染的物品名，兼容带占位符的模板翻译键（如药水护符）。 */
    public static Component missingMaterialName(@Nonnull String descriptionId) {
        if ("item.apotheosis.potion_charm".equals(descriptionId)) {
            return Component.translatable(descriptionId,
                    Component.translatable("item.minecraft.potion"));
        }
        return Component.translatable(descriptionId);
    }

    public static String missingMaterialKey(@Nonnull ResourceLocation itemId) {
        return BuiltInRegistries.ITEM.getOptional(itemId)
                .map(Item::getDescriptionId)
                .orElse(itemId.toString());
    }

    /** 合并重复缺料并限制最多展示 24 项，保留翻译键由客户端渲染。 */
    @Nonnull
    public static Component formatMissingSummary(@Nonnull List<String> missing) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (String name : missing) {
            counts.merge(name, 1, Integer::sum);
        }
        int total = counts.size();
        int shown = 0;
        MutableComponent result = Component.empty();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (shown > 0) result.append(", ");
            String key = entry.getKey();
            result.append(looksLikeTranslationKey(key)
                    ? missingMaterialName(key)
                    : Component.literal(key));
            if (entry.getValue() > 1) {
                result.append(" x").append(String.valueOf(entry.getValue()));
            }
            shown++;
            if (shown >= MISSING_SUMMARY_LIMIT && shown < total) {
                result.append(" ").append(Component.translatable(
                        "rsi.plan.missing_more", total - shown));
                break;
            }
        }
        return result;
    }

    private static final int MISSING_SUMMARY_LIMIT = 24;

    private static boolean looksLikeTranslationKey(String value) {
        return value.indexOf('.') > 0 && value.indexOf(' ') < 0;
    }
}
