package com.huanghuang.rsintegration.feature.deepaether;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.lychee.LycheeVirtualCatalysts;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.InstantRecipePolicy;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;

/** 使用共振盘内的毒液桶虚拟执行深层天境毒液转换。 */
public final class DeepAetherPoisonRecipeHandler extends AbstractRecipeHandler {
    public static final String TYPE_ID = "deep_aether_poison";
    public static final String RECIPE_CLASS = "teamrazor.deepaether.recipe.poison.PoisonRecipe";

    static {
        registerRecipePrefixes(DeepAetherPoisonRecipeHandler.class, RECIPE_CLASS);
    }

    @Override
    public ModType modType() {
        return ModType.byId(TYPE_ID);
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Override
    public InstantRecipePolicy instantRecipePolicy(Recipe<?> recipe) {
        return InstantRecipePolicy.ledgerTransactionPolicy();
    }

    @Override
    public boolean isAvailableForPlanning(Recipe<?> recipe, @Nullable ServerPlayer player) {
        return LycheeVirtualCatalysts.hasCatalyst(
                player, LycheeVirtualCatalysts.DEEP_AETHER_POISON_BUCKET);
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        // 1.0.4 的 getResultItem 返回空，统一探测器会读取公开的 getResult。
        return ModRecipeHandlers.probeResultItem(recipe, access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<IngredientSpec> ingredients = recipe.getIngredients().stream()
                .filter(ingredient -> !ingredient.isEmpty())
                .map(ingredient -> new IngredientSpec(ingredient, 1))
                .toList();
        return ingredients.isEmpty() ? null : ingredients;
    }
}
