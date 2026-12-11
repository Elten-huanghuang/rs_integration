package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftIngredientPlanMath;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenericCraftPacketFailureReasonTest extends BootstrapTest {
    @Test
    void differentFluidStockIsNotReportedAsAnItemNbtMismatch() {
        ItemStack water = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.WATER, 2000));
        ItemStack lava = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.LAVA, 5000));
        assertFalse(CraftPlanDecisionRules.hasNbtMismatch(Map.of(IngredientKey.of(water),
                new PlanResponse.Availability(2000, 0)), Map.of(water.getItem(), 5000)));
        var demand = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(
                StrictNBTIngredient.of(water.copyWithCount(1)), 2000));
        assertFalse(CraftPlanDecisionRules.hasPureNbtMismatch(List.of(demand),
                Map.of(new StackKey(lava.getItem(), lava.getTag().toString()), 5000)));
    }

    @Test
    void plannedNbtIntermediateDoesNotBecomeNbtMismatch() {
        ItemStack intermediate = new ItemStack(Items.POTION);
        intermediate.getOrCreateTag().putString("Potion", "minecraft:water");
        assertFalse(CraftPlanDecisionRules.hasNbtMismatch(Map.of(IngredientKey.of(intermediate),
                new PlanResponse.Availability(3, 0, 0)), Map.of(Items.POTION, 3)));
    }

    @Test
    void identifiesExactNbtShortageWhenEnoughSameItemExists() {
        ItemStack expected = new ItemStack(Items.POTION);
        expected.getOrCreateTag().putString("Potion", "minecraft:water");
        Map<IngredientKey, PlanResponse.Availability> materials = Map.of(
                IngredientKey.of(expected), new PlanResponse.Availability(3, 0));
        Map<Item, Integer> available = Map.of(Items.POTION, 3);

        assertTrue(CraftPlanDecisionRules.hasNbtMismatch(materials, available));
    }

    @Test
    void ordinaryCountShortageIsNotReportedAsNbtMismatch() {
        ItemStack expected = new ItemStack(Items.POTION);
        expected.getOrCreateTag().putString("Potion", "minecraft:water");
        Map<IngredientKey, PlanResponse.Availability> materials = Map.of(
                IngredientKey.of(expected), new PlanResponse.Availability(3, 1));

        assertFalse(CraftPlanDecisionRules.hasNbtMismatch(materials, Map.of(Items.POTION, 2)));
    }

    @Test
    void onlyExplicitPlannerCycleBecomesCycleOutcome() {
        PureRecipePlanner.Result cycle = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.INFEASIBLE, List.of(), List.of(), Map.of(),
                List.of(), PureRecipePlanner.Status.UNRESOLVABLE, 0, 0, 0,
                PureRecipePlanner.FailureReason.CYCLE);
        PureRecipePlanner.Result missing = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.INFEASIBLE, List.of(), List.of(), Map.of(),
                List.of(), PureRecipePlanner.Status.UNRESOLVABLE, 0, 0, 0,
                PureRecipePlanner.FailureReason.MISSING_INPUTS);

        assertTrue(CraftPlanDecisionRules.hasCyclicPureFailure(cycle));
        assertFalse(CraftPlanDecisionRules.hasCyclicPureFailure(missing));
    }

    @Test
    void craftingRecipeUsesSpecializedHandlerIngredients() {
        ModRecipeHandlers.register(new SpecializedCraftingHandler());
        SpecializedCraftingRecipe recipe = new SpecializedCraftingRecipe();

        List<IngredientSpec> specs = CraftIngredientPlanMath.extractPlanIngredientSpecs(recipe);

        assertTrue(specs.stream().anyMatch(spec -> spec.ingredient().test(new ItemStack(Items.STICK))));
        assertTrue(specs.stream().anyMatch(spec -> spec.ingredient().test(new ItemStack(Items.DIAMOND))));
        IngredientSpec catalyst = specs.stream()
                .filter(spec -> spec.ingredient().test(new ItemStack(Items.DIAMOND)))
                .findFirst().orElseThrow();
        assertEquals(DemandRole.CATALYST, catalyst.role());
        assertEquals(1, CraftIngredientPlanMath.scaleIngredientSpecs(List.of(catalyst), 65).get(0).count());
    }

    private static final class SpecializedCraftingRecipe extends ShapelessRecipe {
        private SpecializedCraftingRecipe() {
            super(new ResourceLocation("rs_integration", "handler_aware_test"), "",
                    CraftingBookCategory.MISC, new ItemStack(Items.EMERALD),
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.STICK)));
        }
    }

    private static final class SpecializedCraftingHandler implements ModRecipeHandler {
        @Override public ModType modType() { return ModType.byId("generic"); }
        @Override public boolean canHandle(Recipe<?> recipe) { return recipe instanceof SpecializedCraftingRecipe; }
        @Override public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
            return new ItemStack(Items.EMERALD);
        }
        @Override public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
            return List.of(new IngredientSpec(Ingredient.of(Items.STICK), 1),
                    new IngredientSpec(Ingredient.of(Items.DIAMOND), 1, DemandRole.CATALYST));
        }
    }
}
