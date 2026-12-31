package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer;
import com.simibubi.create.content.kinetics.deployer.ItemApplicationRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * {@code ModRecipeHandler} for Create {@link DeployerApplicationRecipe} ({@code create:deploying}).
 *
 * <p>Accurately distinguishes:</p>
 * <ul>
 *     <li>{@code ingredients[0]} = base item placed on the Depot ({@link DemandRole#CONSUMED})</li>
 *     <li>{@code ingredients[1]} = held item placed in the Deployer's main hand:
 *         <ul>
 *             <li>{@code keepHeldItem == true} -> {@link DemandRole#CATALYST} (omitted from
 *                 planning when a bound Deployer already holds a matching item)</li>
 *             <li>{@code keepHeldItem == false} &amp; damageable tool -> {@code durability(1L)}
 *                 (projected via {@code projectFixedMachineWear})</li>
 *             <li>Otherwise -> {@link DemandRole#CONSUMED}</li>
 *         </ul>
 *     </li>
 * </ul>
 */
public final class DeployerRecipeHandler extends CreateProcessingRecipeHandlerBase {

    public DeployerRecipeHandler() {
        super(ModType.byId(CreateModIds.ID_DEPLOYER));
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof DeployerApplicationRecipe
                && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean isCompatibleBinding(@Nonnull Recipe<?> recipe, @Nullable String blockKey) {
        return blockKey != null && blockKey.contains(CreateModIds.ID_DEPLOYER);
    }

    @Nullable
    @Override
    protected List<IngredientSpec> extractItemIngredients(ProcessingRecipe<?> recipe) {
        CreateDeployerSupport.RecipeInputs inputs = CreateDeployerSupport.extractRecipeInputs(recipe);
        if (inputs == null) return null;
        IngredientSpec baseSpec = new IngredientSpec(inputs.base(), 1, DemandRole.CONSUMED);
        IngredientSpec heldSpec = CreateDeployToolSemantics.heldItemSpec(inputs.held(), inputs.keepHeldItem());
        if (heldSpec.isEmpty()) return null;
        return List.of(baseSpec, heldSpec);
    }

    @Nonnull
    @Override
    public List<IngredientSpec> getPlanningIngredients(
            @Nonnull Recipe<?> recipe,
            @Nullable ServerPlayer player,
            @Nullable List<IngredientSpec> ingredients) {
        if (ingredients == null || ingredients.isEmpty()) {
            return List.of();
        }
        if (recipe instanceof ItemApplicationRecipe app
                && app.shouldKeepHeldItem()
                && hasMatchingInstalledCatalyst(player, app)) {
            int last = ingredients.size() - 1;
            if (ingredients.get(last).role() == DemandRole.CATALYST) {
                return List.copyOf(ingredients.subList(0, last));
            }
        }
        return List.copyOf(ingredients);
    }

    /**
     * Checks whether any bound, loaded, valid downward-facing Deployer+Depot already holds an item
     * matching this {@code keepHeldItem} catalyst so planning avoids crafting a redundant copy.
     */
    public static boolean hasMatchingInstalledCatalyst(
            @Nullable ServerPlayer player, @Nullable ItemApplicationRecipe recipe) {
        return findInstalledCatalyst(player, recipe, false) != null;
    }

    /** 规划和执行只查是否已装。预览优先展示可工作的匹配机器，全部停机时保留等待提示。 */
    @Nullable
    static CreateDeployerSupport.StructureCheck findInstalledCatalyst(
            @Nullable ServerPlayer player, @Nullable ItemApplicationRecipe recipe, boolean preview) {
        if (player == null || player.getInventory() == null || recipe == null || !recipe.shouldKeepHeldItem()) {
            return null;
        }
        var server = player.getServer() != null ? player.getServer() : player.server;
        if (server == null) return null;
        Ingredient heldIngredient = recipe.getRequiredHeldItem();
        if (heldIngredient == null || heldIngredient.isEmpty()) return null;
        ModType deployerType = ModType.byId(CreateModIds.ID_DEPLOYER);
        CreateDeployerSupport.StructureCheck waiting = null;
        int logged = 0;
        for (AltarBindingRegistry.BoundMachine bound : AltarBindingRegistry.getBoundMachinesForRecipe(
                player, deployerType, recipe.getId())) {
            ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, bound.dim()));
            BlockPos pos = bound.pos();
            if (!CreateKineticSupport.arePositionsLoaded(level, pos, pos.below(), pos.below(2))) continue;
            CreateDeployerSupport.StructureCheck check = CreateDeployerSupport.validateStructure(level, pos);
            if (!check.valid() || check.deployer() == null) continue;
            DeployerBlockEntity deployer = check.deployer();
            CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(deployer);
            DeployerFakePlayer fakePlayer = deployer.getPlayer();
            if (fakePlayer == null) continue;
            ItemStack currentHeld = fakePlayer.getMainHandItem();
            boolean matches = !currentHeld.isEmpty() && heldIngredient.test(currentHeld);
            boolean allowed = matches && CreateDeployerSupport.filterAllowsHeldItem(deployer, currentHeld);
            if (preview && logged++ < 8 && RsiCore.LOGGER.isDebugEnabled()) {
                RsiCore.LOGGER.debug("[RSI-Deployer] recipe={} dim={} pos={} held={} useMode={} matches={} reusable={}",
                        recipe.getId(), bound.dim(), pos, BuiltInRegistries.ITEM.getKey(currentHeld.getItem()),
                        state.isUseMode(), matches, allowed && state.isUseMode());
            }
            if (!state.isUseMode() || !allowed) continue;
            if (!preview || CreateDeployerSupport.checkPreFeedBlockReason(deployer, state,
                    CreateDeployerSupport.itemHandler(deployer), currentHeld, heldIngredient) == null) return check;
            if (waiting == null) waiting = check;
        }
        return waiting;
    }

    @Override
    public boolean usesFrozenTerminalPrefix(@Nonnull Recipe<?> recipe) {
        if (super.usesFrozenTerminalPrefix(recipe)) return true;
        List<IngredientSpec> specs = getIngredients(recipe);
        return CreateDeployToolSemantics.containsDurabilitySpec(specs);
    }

    @Nullable
    @Override
    public List<RecipeNode> projectImmutableRecipes(@Nonnull Recipe<?> recipe) {
        List<IngredientSpec> specs = getIngredients(recipe);
        if (!CreateDeployToolSemantics.containsDurabilitySpec(specs)) {
            return null;
        }
        if (!supportsDeterministicProjection(recipe)) {
            return List.of();
        }
        ItemStack primary = getResultItem(recipe, RegistryAccess.EMPTY);
        List<ItemStack> secondaries = getSecondaryOutputs(recipe, RegistryAccess.EMPTY);
        return CreateDeployToolSemantics.projectWithWear(
                recipe,
                specs,
                primary,
                secondaries,
                CreateModIds.ID_DEPLOYER,
                CreateModIds.RECIPE_TYPE_DEPLOYING);
    }
}
