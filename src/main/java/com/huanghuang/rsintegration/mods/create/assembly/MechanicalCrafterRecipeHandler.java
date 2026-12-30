package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.FireworkRocketRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraftforge.common.crafting.IShapedRecipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Specialized {@code ModRecipeHandler} for Create 6.0.8 {@link MechanicalCraftingRecipe}.
 *
 * <p>Uses {@link #CLAIM_PRIORITY_SPECIALIZED} ({@code 0}) so {@link MechanicalCraftingRecipe}
 * (which extends vanilla {@link ShapedRecipe}, including
 * grids larger than 3×3 up to 9×9 such as Crushing Wheels) NEVER degrades to
 * {@link ModType#GENERIC}.</p>
 *
 * <p>Regular vanilla {@link CraftingRecipe}s stay owned by {@code GenericRecipeHandler} for
 * normal crafting tables and are routed to the Mechanical Crafter ONLY when explicitly
 * requested against a bound Mechanical Crafter via {@code create:automatic_shaped} (obeying
 * {@link CreateKineticSupport#allowRegularCraftingInCrafter()} and
 * {@link CreateKineticSupport#maxFireworkIngredientsInCrafter()}).</p>
 */
public final class MechanicalCrafterRecipeHandler extends AbstractRecipeHandler {
    private static final AtomicBoolean ALIAS_REGISTERED = new AtomicBoolean();

    private static final RecipeAliasHooks.AliasSupport AUTOMATIC_SHAPED_ALIAS =
            new RecipeAliasHooks.AliasSupport() {
                @Override
                public String aliasModTypeId() {
                    return CreateModIds.ID_MECHANICAL_CRAFTER;
                }

                /**
                 * Keep {@code false} so {@code RecipeIndex} never duplicates all vanilla
                 * crafting-table recipes into {@code create_mechanical_crafter}.
                 */
                @Override
                public boolean isCompatibleRecipe(@Nullable Recipe<?> recipe) {
                    return false;
                }

                @Override
                public boolean isRequestedAlias(
                        ServerPlayer player,
                        Recipe<?> recipe,
                        @Nullable ResourceLocation dimension,
                        @Nullable BlockPos position) {
                    return isRequestedAutomaticShaped(player, recipe, dimension, position);
                }

                @Override
                public ItemStack convertResult(ItemStack original) {
                    return original == null ? ItemStack.EMPTY : original.copy();
                }

                @Nullable
                @Override
                public List<IngredientSpec> adaptIngredientSpecs(
                        @Nullable ModType type,
                        @Nullable List<IngredientSpec> specs,
                        Recipe<?> recipe,
                        RegistryAccess access) {
                    return specs;
                }

                @Nullable
                @Override
                public List<IngredientSpec> adaptIngredientSpecs(
                        @Nullable List<IngredientSpec> specs,
                        Recipe<?> recipe,
                        RegistryAccess access) {
                    return specs;
                }
            };

    public static void registerAutomaticShapedAlias() {
        if (ALIAS_REGISTERED.compareAndSet(false, true)) {
            RecipeAliasHooks.register(AUTOMATIC_SHAPED_ALIAS);
        }
    }

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.byId(CreateModIds.ID_MECHANICAL_CRAFTER);
    }

    @Override
    public int claimPriority() {
        return CLAIM_PRIORITY_SPECIALIZED;
    }

    @Override
    public boolean cacheByRecipeClass() {
        return false;
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof MechanicalCraftingRecipe
                && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean hasCustomSecondaryOutputs(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Override
    public boolean hasStructuredOutputContract(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return ItemStack.EMPTY;
        ItemStack result = recipe.getResultItem(access);
        return result == null ? ItemStack.EMPTY : result.copy();
    }

    @Nonnull
    @Override
    public List<ItemStack> getSecondaryOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        return List.of();
    }

    @Nonnull
    @Override
    public List<RecipeOutputSpec> getDeclaredOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return List.of();
        ItemStack primary = getResultItem(recipe, access);
        if (primary.isEmpty()) return List.of();
        int count = primary.getCount();
        return List.of(RecipeOutputSpec.item(
                MaterialKey.of(primary),
                count,
                count,
                count,
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                null));
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!canHandle(recipe)) return null;
        return extractNonEmptyIngredients(recipe);
    }

    @Override
    public boolean supportsDeterministicProjection(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe) && super.supportsDeterministicProjection(recipe);
    }

    // -------------------------------------------------------------------------
    // Shared Crafter recipe eligibility helpers (mechanical_crafting + automatic_shaped)
    // -------------------------------------------------------------------------

    @Nullable
    public static List<IngredientSpec> extractNonEmptyIngredients(@Nullable Recipe<?> recipe) {
        if (recipe == null) return null;
        List<Ingredient> raw = recipe.getIngredients();
        if (raw == null || raw.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ingredient : raw) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1, InputConsumption.consumed()));
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    /**
     * Checks whether a regular (non-{@link MechanicalCraftingRecipe}) {@link CraftingRecipe}
     * is eligible to execute on a Mechanical Crafter via {@code create:automatic_shaped}.
     */
    public static boolean isAutomaticShapedCandidate(@Nullable Recipe<?> recipe) {
        return isAutomaticShapedCandidate(
                recipe,
                CreateKineticSupport.allowRegularCraftingInCrafter(),
                CreateKineticSupport.maxFireworkIngredientsInCrafter());
    }

    /** Pure overload for unit testing config toggles and firework limits. */
    public static boolean isAutomaticShapedCandidate(
            @Nullable Recipe<?> recipe,
            boolean allowRegularCrafting,
            int maxFireworkIngredients) {
        if (!allowRegularCrafting
                || !(recipe instanceof CraftingRecipe crafting)
                || recipe instanceof MechanicalCraftingRecipe
                || CreateExclusionRules.isExcludedRecipe(recipe)) {
            return false;
        }
        List<IngredientSpec> specs = extractNonEmptyIngredients(crafting);
        if (specs == null || specs.isEmpty()) return false;
        if (!isAllowedByFireworkLimit(crafting, specs.size(), maxFireworkIngredients)) {
            return false;
        }
        // Matches Create's automatic_shaped JEI category (all IShapedRecipe + single-ingredient shapeless)
        // while also guarding against dynamic SpecialRecipe implementations.
        if (crafting.isSpecial()) return false;
        return crafting instanceof IShapedRecipe<?> || specs.size() == 1;
    }

    public static boolean isAllowedByFireworkLimit(
            @Nullable Recipe<?> recipe, int nonEmptyIngredientCount, int maxFireworkIngredients) {
        if (!(recipe instanceof FireworkRocketRecipe)) return true;
        return nonEmptyIngredientCount > 0 && nonEmptyIngredientCount <= Math.max(0, maxFireworkIngredients);
    }

    public static boolean isSupportedByCrafter(@Nullable Recipe<?> recipe) {
        if (recipe == null || CreateExclusionRules.isExcludedRecipe(recipe)) return false;
        if (recipe instanceof MechanicalCraftingRecipe) return true;
        return isAutomaticShapedCandidate(recipe);
    }

    static boolean isRequestedAutomaticShaped(
            @Nullable ServerPlayer player,
            @Nullable Recipe<?> recipe,
            @Nullable ResourceLocation dimension,
            @Nullable BlockPos position) {
        if (player == null || dimension == null || position == null || !isAutomaticShapedCandidate(recipe)) {
            return false;
        }
        ModType crafterType = ModType.findById(CreateModIds.ID_MECHANICAL_CRAFTER);
        if (crafterType != null) {
            boolean boundAtPosition = AltarBindingRegistry.getBoundMachinesForType(player, crafterType)
                    .stream()
                    .anyMatch(machine -> dimension.equals(machine.dim()) && position.equals(machine.pos()));
            if (boundAtPosition) return true;
        }
        if (player.getServer() == null) return false;
        ServerLevel level = player.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        if (!CreateKineticSupport.isPosLoaded(level, position)) return false;
        return level.getBlockEntity(position) instanceof MechanicalCrafterBlockEntity;
    }
}
