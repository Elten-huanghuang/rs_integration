package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/** 兼容机器别名转换扩展点（如 Miner's Delight 铜锅复用农夫乐事烹饪锅配方）。 */
public final class RecipeAliasHooks {
    public interface AliasSupport {
        String aliasModTypeId();
        boolean isCompatibleRecipe(@Nullable Recipe<?> recipe);
        boolean isRequestedAlias(ServerPlayer player, Recipe<?> recipe,
                                 @Nullable ResourceLocation dimension, @Nullable BlockPos position);
        ItemStack convertResult(ItemStack original);
        @Nullable List<IngredientSpec> adaptIngredientSpecs(
                @Nullable ModType type, @Nullable List<IngredientSpec> specs, Recipe<?> recipe, RegistryAccess access);
        @Nullable List<IngredientSpec> adaptIngredientSpecs(
                @Nullable List<IngredientSpec> specs, Recipe<?> recipe, RegistryAccess access);
    }

    private static final List<AliasSupport> SUPPORTS = new CopyOnWriteArrayList<>();

    private RecipeAliasHooks() {}

    public static void register(AliasSupport support) {
        Objects.requireNonNull(support, "support");
        if (!SUPPORTS.contains(support)) SUPPORTS.add(support);
    }

    public static List<AliasSupport> all() {
        return SUPPORTS;
    }

    public static boolean hasCompatibleAlias(@Nullable Recipe<?> recipe) {
        for (int i = 0, n = SUPPORTS.size(); i < n; i++) {
            if (SUPPORTS.get(i).isCompatibleRecipe(recipe)) return true;
        }
        return false;
    }

    @Nullable
    public static AliasSupport findRequestedAlias(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dimension,
                                                  @Nullable BlockPos position) {
        for (int i = 0, n = SUPPORTS.size(); i < n; i++) {
            AliasSupport support = SUPPORTS.get(i);
            if (support.isRequestedAlias(player, recipe, dimension, position)) return support;
        }
        return null;
    }

    public static ItemStack convertResultForType(@Nullable ModType type, ItemStack output) {
        if (type == null || output == null || output.isEmpty()) return output;
        for (int i = 0, n = SUPPORTS.size(); i < n; i++) {
            AliasSupport support = SUPPORTS.get(i);
            if (support.aliasModTypeId().equals(type.id())) {
                return support.convertResult(output);
            }
        }
        return output;
    }

    @Nullable
    public static List<IngredientSpec> adaptIngredientSpecs(
            @Nullable ModType type, @Nullable List<IngredientSpec> specs,
            Recipe<?> recipe, RegistryAccess access) {
        List<IngredientSpec> current = specs;
        for (int i = 0, n = SUPPORTS.size(); i < n; i++) {
            current = SUPPORTS.get(i).adaptIngredientSpecs(type, current, recipe, access);
        }
        return current;
    }

    @Nullable
    public static List<IngredientSpec> adaptIngredientSpecs(
            @Nullable List<IngredientSpec> specs, Recipe<?> recipe, RegistryAccess access) {
        List<IngredientSpec> current = specs;
        for (int i = 0, n = SUPPORTS.size(); i < n; i++) {
            current = SUPPORTS.get(i).adaptIngredientSpecs(current, recipe, access);
        }
        return current;
    }
}
