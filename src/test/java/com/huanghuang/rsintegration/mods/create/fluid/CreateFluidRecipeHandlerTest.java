package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link CreateFillingRecipeHandler} and {@link CreateEmptyingRecipeHandler}
 * for static recipes, probabilistic outputs, capacity guards, exclusions, and intermediate
 * recursive projection boundaries.
 */
class CreateFluidRecipeHandlerTest extends BootstrapTest {
    private static Item testFluidToken() {
        return InkFluidTestFixtures.tokenItem();
    }

    private static FillingRecipe mockFilling(
            ResourceLocation id,
            Ingredient itemInput,
            FluidIngredient fluidInput,
            List<ProcessingOutput> outputs) {
        FillingRecipe recipe = mock(FillingRecipe.class);
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, itemInput));
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.of(FluidIngredient.EMPTY, fluidInput));
        when(recipe.getRequiredFluid()).thenReturn(fluidInput);
        when(recipe.getRollableResults()).thenReturn(outputs);
        when(recipe.getFluidResults()).thenReturn(NonNullList.create());
        return recipe;
    }

    private static EmptyingRecipe mockEmptying(
            ResourceLocation id,
            Ingredient itemInput,
            FluidStack fluidOutput,
            List<ProcessingOutput> itemOutputs) {
        EmptyingRecipe recipe = mock(EmptyingRecipe.class);
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, itemInput));
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
        when(recipe.getRollableResults()).thenReturn(itemOutputs);
        when(recipe.getFluidResults()).thenReturn(NonNullList.of(FluidStack.EMPTY, fluidOutput));
        when(recipe.getResultingFluid()).thenReturn(fluidOutput);
        return recipe;
    }

    @Test
    void staticDeterministicFillingRecipeSupportsIntermediateProjectionAndExactFluidIngredient() {
        CreateFillingRecipeHandler handler = new CreateFillingRecipeHandler(ModType.GENERIC);
        FillingRecipe blazeCake = mockFilling(
                CreateModIds.id("filling/blaze_cake"),
                Ingredient.of(Items.CAKE),
                FluidIngredient.fromFluid(Fluids.LAVA, 250),
                List.of(new ProcessingOutput(new ItemStack(Items.BLAZE_POWDER, 1), 1.0F)));

        assertTrue(handler.canHandle(blazeCake));
        assertTrue(handler.hasCustomSecondaryOutputs(blazeCake));
        assertTrue(handler.hasStructuredOutputContract(blazeCake));
        assertFalse(handler.hasFluidOutputs(blazeCake));
        assertTrue(handler.hasDeterministicPrimaryOutput(blazeCake));
        assertFalse(handler.hasRandomizedOutputs(blazeCake));
        assertTrue(handler.supportsIntermediateProjection(blazeCake));
        assertNull(handler.terminalMode(blazeCake));

        List<IngredientSpec> specs = handler.getIngredientsWithToken(blazeCake, testFluidToken());
        assertNotNull(specs);
        assertEquals(2, specs.size());
        assertEquals(1, specs.get(0).count());
        assertTrue(IngredientMatcher.test(specs.get(0).ingredient(), new ItemStack(Items.CAKE)));
        assertEquals(250, specs.get(1).count());
        assertTrue(IngredientMatcher.test(specs.get(1).ingredient(),
                FluidTokenItem.token(testFluidToken(), new FluidStack(Fluids.LAVA, 250))));
        assertFalse(IngredientMatcher.test(specs.get(1).ingredient(),
                FluidTokenItem.token(testFluidToken(), new FluidStack(Fluids.WATER, 250))));

        ItemStack result = handler.getResultItem(blazeCake, RegistryAccess.EMPTY);
        assertEquals(Items.BLAZE_POWDER, result.getItem());
        assertEquals(1, result.getCount());
    }

    @Test
    void fillingRecipeOver1000MbAndDynamicIdsDoNotEnterIntermediateProjection() {
        CreateFillingRecipeHandler handler = new CreateFillingRecipeHandler(ModType.GENERIC);

        FillingRecipe overCap = mockFilling(
                CreateModIds.id("filling/huge_tank"),
                Ingredient.of(Items.BUCKET),
                FluidIngredient.fromFluid(Fluids.WATER, 1500),
                List.of(new ProcessingOutput(new ItemStack(Items.WATER_BUCKET), 1.0F)));
        assertTrue(handler.canHandle(overCap));
        assertFalse(handler.supportsIntermediateProjection(overCap));

        FillingRecipe dynamicBucket = mockFilling(
                CreateModIds.id("fill_minecraft_bucket_with_minecraft_water"),
                Ingredient.of(Items.BUCKET),
                FluidIngredient.fromFluid(Fluids.WATER, 1000),
                List.of(new ProcessingOutput(new ItemStack(Items.WATER_BUCKET), 1.0F)));
        assertTrue(handler.canHandle(dynamicBucket));
        // Must stay out of recursive graph so RSI's FluidContainerCatalog is undisturbed.
        assertFalse(handler.supportsIntermediateProjection(dynamicBucket));
    }

    @Test
    void probabilisticFillingRecipeUsesActualOutputTerminalModeAndPermitsEmptyContract() {
        CreateFillingRecipeHandler handler = new CreateFillingRecipeHandler(ModType.GENERIC);
        FillingRecipe chanceRecipe = mockFilling(
                CreateModIds.id("filling/chance_test"),
                Ingredient.of(Items.PAPER),
                FluidIngredient.fromFluid(Fluids.WATER, 250),
                List.of(new ProcessingOutput(new ItemStack(Items.MAP), 0.5F)));

        assertTrue(handler.canHandle(chanceRecipe));
        assertFalse(handler.hasDeterministicPrimaryOutput(chanceRecipe));
        assertTrue(handler.hasRandomizedOutputs(chanceRecipe));
        assertTrue(handler.usesFrozenTerminalPrefix(chanceRecipe));
        assertEquals(ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT, handler.terminalMode(chanceRecipe));
        assertFalse(handler.supportsIntermediateProjection(chanceRecipe));

        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                chanceRecipe.getId(),
                handler.getDeclaredOutputs(chanceRecipe, RegistryAccess.EMPTY),
                OutputContract.Source.SLOT,
                testFluidToken());
        assertTrue(contract.permitsEmptyResult());
    }

    @Test
    void manualOnlyFillingAndEmptyingRecipesAreExcluded() {
        CreateFillingRecipeHandler fillingHandler = new CreateFillingRecipeHandler(ModType.GENERIC);
        FillingRecipe manualFilling = mockFilling(
                CreateModIds.id("filling/secret_manual_only"),
                Ingredient.of(Items.APPLE),
                FluidIngredient.fromFluid(Fluids.WATER, 250),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLDEN_APPLE), 1.0F)));
        assertFalse(fillingHandler.canHandle(manualFilling));
        assertNull(fillingHandler.getIngredientsWithToken(manualFilling, testFluidToken()));

        CreateEmptyingRecipeHandler emptyingHandler = new CreateEmptyingRecipeHandler(ModType.GENERIC);
        EmptyingRecipe manualEmptying = mockEmptying(
                CreateModIds.id("emptying/secret_manual_only"),
                Ingredient.of(Items.HONEY_BOTTLE),
                new FluidStack(Fluids.WATER, 250),
                List.of(new ProcessingOutput(new ItemStack(Items.GLASS_BOTTLE), 1.0F)));
        assertFalse(emptyingHandler.canHandle(manualEmptying));
    }

    @Test
    void emptyingRecipeDeclaresFluidAsPrimaryAndReturnedContainerAsSecondary() {
        CreateEmptyingRecipeHandler handler = new CreateEmptyingRecipeHandler(ModType.GENERIC);
        EmptyingRecipe honeyBottle = mockEmptying(
                CreateModIds.id("emptying/honey_bottle"),
                Ingredient.of(Items.HONEY_BOTTLE),
                new FluidStack(Fluids.WATER, 250),
                List.of(new ProcessingOutput(new ItemStack(Items.GLASS_BOTTLE), 1.0F)));

        assertTrue(handler.canHandle(honeyBottle));
        assertTrue(handler.hasFluidOutputs(honeyBottle));
        assertTrue(handler.hasDeterministicPrimaryOutput(honeyBottle));
        assertTrue(handler.supportsIntermediateProjection(honeyBottle));

        List<RecipeOutputSpec> declared = handler.getDeclaredOutputs(honeyBottle, RegistryAccess.EMPTY);
        assertEquals(2, declared.size());
        assertEquals(OutputKind.PRIMARY, declared.get(0).kind());
        assertEquals(IntegrationResourceKey.ResourceKind.FLUID, declared.get(0).resource().kind());
        assertEquals(250L, declared.get(0).guaranteedMinimum());
        assertEquals(OutputKind.SECONDARY, declared.get(1).kind());
        assertEquals(IntegrationResourceKey.ResourceKind.ITEM, declared.get(1).resource().kind());
        assertEquals(1L, declared.get(1).guaranteedMinimum());

        List<ItemStack> secondaries = handler.getSecondaryOutputs(honeyBottle, RegistryAccess.EMPTY);
        assertEquals(1, secondaries.size());
        assertEquals(Items.GLASS_BOTTLE, secondaries.get(0).getItem());

        // Emptying recipe with no returned item (only fluid output)
        EmptyingRecipe fluidOnly = mockEmptying(
                CreateModIds.id("emptying/slime_squeeze"),
                Ingredient.of(Items.SLIME_BALL),
                new FluidStack(Fluids.WATER, 100),
                List.of());
        List<RecipeOutputSpec> fluidOnlyDeclared = handler.getDeclaredOutputs(fluidOnly, RegistryAccess.EMPTY);
        assertEquals(1, fluidOnlyDeclared.size());
        assertEquals(OutputKind.PRIMARY, fluidOnlyDeclared.get(0).kind());
        assertEquals(IntegrationResourceKey.ResourceKind.FLUID, fluidOnlyDeclared.get(0).resource().kind());
        assertTrue(handler.getSecondaryOutputs(fluidOnly, RegistryAccess.EMPTY).isEmpty());

        // Dynamic draining ID stays out of intermediate projection; >1500 mB rejected from projection
        EmptyingRecipe dynamicBucket = mockEmptying(
                CreateModIds.id("empty_minecraft_water_bucket_of_minecraft_water"),
                Ingredient.of(Items.WATER_BUCKET),
                new FluidStack(Fluids.WATER, 1000),
                List.of(new ProcessingOutput(new ItemStack(Items.BUCKET), 1.0F)));
        assertFalse(handler.supportsIntermediateProjection(dynamicBucket));

        EmptyingRecipe over1500 = mockEmptying(
                CreateModIds.id("emptying/oversized"),
                Ingredient.of(Items.WATER_BUCKET),
                new FluidStack(Fluids.WATER, 2000),
                List.of(new ProcessingOutput(new ItemStack(Items.BUCKET), 1.0F)));
        assertFalse(handler.supportsIntermediateProjection(over1500));
    }
}
