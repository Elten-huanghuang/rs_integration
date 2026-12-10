package com.huanghuang.rsintegration.mods.quark;

import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * Quark 台阶转方块：普通 {@code CustomRecipe}，没有 {@code getIngredients()} 数据，
 * 实际材料由目标方块反查台阶映射得到。
 */
final class QuarkSlabToBlockRecipeHandler implements ModRecipeHandler {
    static final ResourceLocation SERIALIZER_ID =
            new ResourceLocation("quark", "slab_to_block");

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.GENERIC;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return SlabToBlockSupport.hasSlabToBlockSerializer(recipe);
    }

    @Override
    public boolean cacheByRecipeClass() {
        // 认领依据是配方实例上的序列化器，不能只按类缓存。
        return false;
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe,
                                   @Nonnull RegistryAccess access) {
        // 产物取决于放进去的台阶，配方本身没有固定产物。
        return ItemStack.EMPTY;
    }

    @Nonnull
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        return List.of();
    }

    @Nonnull
    @Override
    public List<IngredientSpec> getTargetIngredients(
            @Nonnull Recipe<?> recipe, @Nullable ItemStack targetOutput) {
        if (targetOutput == null || targetOutput.isEmpty()) return List.of();
        Item slab = SlabToBlockSupport.slabFor(null, targetOutput);
        return slab == null ? List.of() : SlabToBlockSupport.ingredients(slab);
    }

    @Override
    public boolean indexPrimaryOutput(@Nonnull Recipe<?> recipe) {
        // 同一配方服务所有台阶，不能把空产物当成通用方块生产者。
        return false;
    }
}
