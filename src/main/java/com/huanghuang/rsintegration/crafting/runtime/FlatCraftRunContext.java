package com.huanghuang.rsintegration.crafting.runtime;
import com.huanghuang.rsintegration.crafting.graph.CraftingCatalystState;

import com.huanghuang.rsintegration.util.CraftLogContext;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.Map;

/** 扁平工作台批量执行共享上下文接口，断开 FlatCraftExecutor 与 StableRecipeBatch 的双向依赖。 */
public interface FlatCraftRunContext {
    ServerLevel level();
    CraftLogContext logContext();
    @Nullable ResourceLocation terminalRecipe();
    @Nullable ItemStack targetOutput();
    Map<String, ItemStack> materialLocks();
    @Nullable CraftingCatalystState catalystState();
    void reportMissing(Ingredient ingredient, ResourceLocation stepId);
    void reportCrafted(ItemStack output, long amount);
}
