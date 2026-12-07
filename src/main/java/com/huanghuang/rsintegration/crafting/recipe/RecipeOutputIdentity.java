package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.batch.VirtualExchangeRecipe;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;

/** 声明配方产物，缓存可安全识别的隐藏产物。 */
public final class RecipeOutputIdentity {
    private RecipeOutputIdentity() {}

    /** 缓存隐藏产物，避免遍历候选时反复扫描配方字段。 */
    private static final ConcurrentHashMap<ResourceLocation, ItemStack>
            HIDDEN_OUTPUT_CACHE = new ConcurrentHashMap<>();

    /** 配方重载后丢弃按配方 ID 缓存的隐藏产物。 */
    public static void clearHiddenOutputCache() {
        HIDDEN_OUTPUT_CACHE.clear();
    }

    public static ItemStack extractHiddenOutput(Recipe<?> recipe) {
        return extractHiddenOutput(recipe, ItemStack.EMPTY);
    }

    /**
     * @param visibleResult 该配方对外的可见产物；非空时只接受与它同物品的隐藏栈，
     *                      避免把材料/支付物这类同样带 NBT 的字段误当成产物。
     */
    public static ItemStack extractHiddenOutput(Recipe<?> recipe, ItemStack visibleResult) {
        ResourceLocation id = recipe.getId();
        boolean identityKnown = visibleResult != null && !visibleResult.isEmpty();
        ItemStack cached = HIDDEN_OUTPUT_CACHE.get(id);
        if (cached != null) {
            // 缓存里的值只有在物品与可见产物一致时才是真产物。
            if (cached.isEmpty() || !identityKnown
                    || cached.getItem() == visibleResult.getItem()) {
                return cached.copy();
            }
        }

        Class<?> clazz = recipe.getClass();
        while (clazz != null && clazz != Object.class) {
            for (Field f : clazz.getDeclaredFields()) {
                if (f.getType() != ItemStack.class) continue;
                f.setAccessible(true);
                try {
                    ItemStack stack = (ItemStack) f.get(recipe);
                    if (stack != null && !stack.isEmpty() && stack.hasTag()
                            && (!identityKnown || stack.getItem() == visibleResult.getItem())) {
                        ItemStack result = stack.copy();
                        HIDDEN_OUTPUT_CACHE.put(id, result.copy());
                        return result;
                    }
                } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-Resolver] reflection read failed", e); }
            }
            clazz = clazz.getSuperclass();
        }
        // 缓存未命中结果，避免重扫同一个配方。
        HIDDEN_OUTPUT_CACHE.put(id, ItemStack.EMPTY);
        return ItemStack.EMPTY;
    }

    /** 确定规划用的产物身份；运行时生成的 NBT 保持未指定。 */
    public static ItemStack resolveDeclaredOutput(Recipe<?> recipe, ItemStack staticResult) {
        return resolveDeclaredOutput(recipe, staticResult,
                ModRecipeHandlers.claimFor(recipe).winner());
    }

    public static ItemStack resolveDeclaredOutput(
            Recipe<?> recipe, ItemStack staticResult,
            @Nullable ModRecipeHandler handler) {
        if (staticResult.isEmpty()) return ItemStack.EMPTY;
        if (handler != null && handler.hasRuntimeDependentPrimaryNbt(recipe)) {
            ItemStack dynamic = staticResult.copy();
            dynamic.setTag(null);
            return dynamic;
        }
        // 虚拟交换配方（市场交易等）的产物就是字段里写死的可见结果，支付物同样以
        // ItemStack 字段保存；反射扫描会把支付物当成“隐藏产物”（例如把护手当成
        // 探险家指南针），导致节点声明的产物与实际产出不符，执行时必然报
        // OUTPUT_MISSING。这类配方的产物是权威的，直接使用可见结果。
        if (!staticResult.hasTag() && !(recipe instanceof VirtualExchangeRecipe)) {
            ItemStack hidden = extractHiddenOutput(recipe, staticResult);
            if (!hidden.isEmpty()) return hidden;
        }
        return staticResult.copy();
    }
}
