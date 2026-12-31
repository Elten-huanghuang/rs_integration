package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import dev.tc4port.thaumcraft.api.recipe.ArcaneCraftingRecipe;
import dev.tc4port.thaumcraft.recipe.ArcaneRecipe;
import dev.tc4port.thaumcraft.recipe.CrucibleRecipe;
import dev.tc4port.thaumcraft.recipe.InfusionRecipe;
import dev.tc4port.thaumcraft.recipe.ShapelessArcaneRecipe;
import dev.tc4port.thaumcraft.recipe.WandAssemblyRecipe;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Unified {@link com.huanghuang.rsintegration.recipe.ModRecipeHandler} covering Thaumcraft 4R's
 * three automatable crafting families (including Thaumic Tinkerer & Thaumic Bases recipes that
 * register into the same standard recipe types):
 * <ul>
 *   <li>Arcane Worktable ({@link ArcaneCraftingRecipe}, excluding {@link WandAssemblyRecipe})</li>
 *   <li>Crucible / Thaumatorium ({@link CrucibleRecipe})</li>
 *   <li>Infusion Altar ({@link InfusionRecipe} with a concrete static {@link InfusionRecipe#result()})</li>
 * </ul>
 */
public final class TcRecipeHandler extends AbstractRecipeHandler {
    public static final TcRecipeHandler INSTANCE = new TcRecipeHandler();

    private TcRecipeHandler() {}

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.byId(ModIds.THAUMCRAFT_ARCANE);
    }

    @Nonnull
    @Override
    public ModType modType(@Nonnull Recipe<?> recipe) {
        String id = machineTypeId(recipe);
        return id == null ? ModType.GENERIC : ModType.byId(id);
    }

    @Nullable
    static String machineTypeId(@Nullable Recipe<?> recipe) {
        if (!isSupportedRecipe(recipe)) return null;
        if (recipe instanceof ArcaneCraftingRecipe) return ModIds.THAUMCRAFT_ARCANE;
        if (recipe instanceof CrucibleRecipe) return ModIds.THAUMCRAFT_CRUCIBLE;
        if (recipe instanceof InfusionRecipe) return ModIds.THAUMCRAFT_INFUSION;
        return null;
    }

    /**
     * Exact recipe eligibility check:
     * <ul>
     *   <li>Excludes {@link WandAssemblyRecipe} (dynamic grid-assembled wand/staff/sceptre whose
     *       {@code getResultItem} returns an unconfigured blank wand and {@code getIngredients} is empty).</li>
     *   <li>Excludes dynamic {@link InfusionRecipe} variants ({@code component_patch}, {@code input_patch},
     *       {@code input_transformation}) by verifying {@code !infusion.result().isEmpty()} — NEVER
     *       {@code !isSpecial()}, because {@link InfusionRecipe#isSpecial()} always returns {@code true}.</li>
     * </ul>
     */
    static boolean isSupportedRecipe(@Nullable Recipe<?> recipe) {
        if (recipe == null) return false;
        if (recipe instanceof WandAssemblyRecipe) return false;
        if (recipe instanceof ArcaneCraftingRecipe arcane) {
            return hasNonEmptyIngredient(arcane.getIngredients());
        }
        if (recipe instanceof CrucibleRecipe crucible) {
            return hasNonEmptyIngredient(crucible.getIngredients());
        }
        if (recipe instanceof InfusionRecipe infusion) {
            return !infusion.result().isEmpty() && !IngredientSpec.isEmptySlot(infusion.central());
        }
        return false;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return isSupportedRecipe(recipe);
    }

    @Override
    public boolean cacheByRecipeClass() {
        // InfusionRecipe shares one class for both static-result and dynamic-patch recipes.
        return false;
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Override
    public boolean isAvailableForPlanning(@Nonnull Recipe<?> recipe, @Nullable ServerPlayer player) {
        if (player == null) return true;
        return TcResearchHelper.isRecipeUnlocked(player, recipe);
    }

    @Override
    public boolean isCompatibleBinding(@Nonnull Recipe<?> recipe, @Nullable String blockKey) {
        return isCompatibleBindingKey(recipe, blockKey);
    }

    static boolean isCompatibleBindingKey(@Nullable Recipe<?> recipe, @Nullable String blockKey) {
        if (recipe == null || blockKey == null || blockKey.isBlank()) return false;
        String lower = blockKey.toLowerCase(Locale.ROOT);
        if (recipe instanceof ArcaneCraftingRecipe && !(recipe instanceof WandAssemblyRecipe)) {
            return lower.startsWith(ModIds.THAUMCRAFT_ARCANE + "||") || lower.contains("arcane_worktable");
        }
        if (recipe instanceof CrucibleRecipe) {
            return lower.startsWith(ModIds.THAUMCRAFT_CRUCIBLE + "||")
                    || lower.contains("crucible")
                    || lower.contains("thaumatorium");
        }
        if (recipe instanceof InfusionRecipe infusion && !infusion.result().isEmpty()) {
            return lower.startsWith(ModIds.THAUMCRAFT_INFUSION + "||") || lower.contains("runic_matrix");
        }
        return false;
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!isSupportedRecipe(recipe)) return ItemStack.EMPTY;
        if (recipe instanceof InfusionRecipe infusion) {
            return infusion.result();
        }
        ItemStack result = recipe.getResultItem(access);
        return result == null ? ItemStack.EMPTY : result.copy();
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!isSupportedRecipe(recipe)) return null;
        if (recipe instanceof ArcaneCraftingRecipe arcane) {
            return extractArcaneIngredients(arcane);
        }
        if (recipe instanceof CrucibleRecipe crucible) {
            return extractCrucibleIngredients(crucible);
        }
        if (recipe instanceof InfusionRecipe infusion) {
            return extractInfusionIngredients(infusion);
        }
        return null;
    }

    static List<IngredientSpec> extractArcaneIngredients(ArcaneCraftingRecipe recipe) {
        NonNullList<Ingredient> raw = recipe.getIngredients();
        Set<Integer> retained = retainedIndices(recipe);
        List<IngredientSpec> specs = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            Ingredient ing = raw.get(i);
            if (IngredientSpec.isEmptySlot(ing)) continue;
            boolean reusable = retained.contains(i) || isSelfReturningContainer(ing);
            specs.add(new IngredientSpec(ing, 1,
                    reusable ? InputConsumption.catalyst() : InputConsumption.consumed()));
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    static Set<Integer> retainedIndices(ArcaneCraftingRecipe recipe) {
        if (recipe instanceof ArcaneRecipe shaped) {
            return new HashSet<>(shaped.retainedSlots());
        }
        if (recipe instanceof ShapelessArcaneRecipe shapeless) {
            return new HashSet<>(shapeless.retainedIngredientIndices());
        }
        return Set.of();
    }

    /**
     * Detects reusable tool ingredients whose crafting remainder is the same item (for example
     * {@code thaumicbases:mortar} or pestles) so N batch iterations only demand 1 copy.
     */
    static boolean isSelfReturningContainer(@Nullable Ingredient ingredient) {
        if (ingredient == null || IngredientSpec.isEmptySlot(ingredient)) return false;
        ItemStack[] stacks;
        try {
            stacks = ingredient.getItems();
        } catch (RuntimeException ignored) {
            return false;
        }
        if (stacks == null || stacks.length == 0) return false;
        for (ItemStack stack : stacks) {
            if (stack == null || stack.isEmpty() || !stack.hasCraftingRemainingItem()) {
                return false;
            }
            ItemStack remainder = stack.getCraftingRemainingItem();
            if (remainder.isEmpty() || !ItemStack.isSameItem(stack, remainder)) {
                return false;
            }
            if (stack.isDamageableItem() && remainder.getDamageValue() != stack.getDamageValue()) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    static List<IngredientSpec> extractCrucibleIngredients(CrucibleRecipe recipe) {
        NonNullList<Ingredient> raw = recipe.getIngredients();
        List<IngredientSpec> specs = new ArrayList<>(1);
        for (Ingredient ing : raw) {
            if (!IngredientSpec.isEmptySlot(ing)) {
                specs.add(new IngredientSpec(ing, 1));
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    @Nullable
    static List<IngredientSpec> extractInfusionIngredients(InfusionRecipe recipe) {
        Ingredient central = recipe.central();
        if (IngredientSpec.isEmptySlot(central)) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        specs.add(new IngredientSpec(central, 1));
        for (Ingredient comp : recipe.pedestalComponents()) {
            if (!IngredientSpec.isEmptySlot(comp)) {
                specs.add(new IngredientSpec(comp, 1));
            }
        }
        return List.copyOf(specs);
    }

    @Override
    public boolean supportsBackgroundPlanning(@Nonnull Recipe<?> recipe) {
        return isSupportedRecipe(recipe) && super.supportsBackgroundPlanning(recipe);
    }

    private static boolean hasNonEmptyIngredient(@Nullable List<Ingredient> ingredients) {
        if (ingredients == null || ingredients.isEmpty()) return false;
        for (Ingredient ing : ingredients) {
            if (!IngredientSpec.isEmptySlot(ing)) return true;
        }
        return false;
    }
}
