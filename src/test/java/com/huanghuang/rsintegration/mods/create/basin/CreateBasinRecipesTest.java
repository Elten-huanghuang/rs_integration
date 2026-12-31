package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.feature.pattern.PatternDependencyBoundaries;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.kinetics.mixer.CompactingRecipe;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import com.simibubi.create.content.processing.basin.BasinRecipe;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies Create 6.0.8 Basin recipe classification, heat matrix, {@code automatic_shapeless}
 * &amp; {@code automatic_packing} filtering, standalone {@code create:basin} exclusion,
 * capacity bounds, filter matching, and native selection conflict detection.
 */
class CreateBasinRecipesTest extends BootstrapTest {
    private static Item testFluidToken() {
        return InkFluidTestFixtures.tokenItem();
    }

    static MixingRecipe mockMixing(
            ResourceLocation id,
            List<Ingredient> itemInputs,
            List<FluidIngredient> fluidInputs,
            List<ProcessingOutput> itemOutputs,
            List<FluidStack> fluidOutputs,
            HeatCondition heat) {
        MixingRecipe recipe = mock(MixingRecipe.class);
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(toNonNullList(itemInputs, Ingredient.EMPTY));
        when(recipe.getFluidIngredients()).thenReturn(toNonNullList(fluidInputs, FluidIngredient.EMPTY));
        when(recipe.getRollableResults()).thenReturn(List.copyOf(itemOutputs));
        when(recipe.getFluidResults()).thenReturn(toNonNullList(fluidOutputs, FluidStack.EMPTY));
        when(recipe.getRequiredHeat()).thenReturn(heat);
        ItemStack primary = itemOutputs.isEmpty() ? ItemStack.EMPTY : itemOutputs.get(0).getStack();
        when(recipe.getResultItem(RegistryAccess.EMPTY)).thenReturn(primary);
        return recipe;
    }

    static CompactingRecipe mockCompacting(
            ResourceLocation id,
            List<Ingredient> itemInputs,
            List<FluidIngredient> fluidInputs,
            List<ProcessingOutput> itemOutputs,
            List<FluidStack> fluidOutputs,
            HeatCondition heat) {
        CompactingRecipe recipe = mock(CompactingRecipe.class);
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(toNonNullList(itemInputs, Ingredient.EMPTY));
        when(recipe.getFluidIngredients()).thenReturn(toNonNullList(fluidInputs, FluidIngredient.EMPTY));
        when(recipe.getRollableResults()).thenReturn(List.copyOf(itemOutputs));
        when(recipe.getFluidResults()).thenReturn(toNonNullList(fluidOutputs, FluidStack.EMPTY));
        when(recipe.getRequiredHeat()).thenReturn(heat);
        ItemStack primary = itemOutputs.isEmpty() ? ItemStack.EMPTY : itemOutputs.get(0).getStack();
        when(recipe.getResultItem(RegistryAccess.EMPTY)).thenReturn(primary);
        return recipe;
    }

    private static <T> NonNullList<T> toNonNullList(List<T> items, T fill) {
        NonNullList<T> list = NonNullList.create();
        list.addAll(items);
        return list;
    }

    @Test
    void brassIngotMixingRecipeProjectsDeterministicallyForRecursiveTrees() {
        // Copper + Zinc (simulated via iron ingot in headless test) + HEATED -> 2 Brass Ingots (gold ingot)
        MixingRecipe brass = mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        CreateBasinRegistration.registerModTypes();
        ModType mixerType = ModType.byId(CreateModIds.ID_MIXER);
        CreateMixingRecipeHandler handler = new CreateMixingRecipeHandler(mixerType, testFluidToken());

        assertTrue(handler.canHandle(brass));
        assertTrue(handler.supportsBackgroundPlanning(brass));
        assertTrue(handler.supportsDeterministicProjection(brass));
        assertTrue(handler.hasDeterministicPrimaryOutput(brass));
        assertFalse(handler.hasRandomizedOutputs(brass));
        assertFalse(handler.usesFrozenTerminalPrefix(brass));
        assertNull(handler.terminalMode(brass));
        assertEquals(HeatCondition.HEATED, CreateBasinRecipes.requiredHeat(brass));

        List<IngredientSpec> specs = handler.getIngredients(brass);
        assertNotNull(specs);
        assertEquals(2, specs.size());
        ItemStack result = handler.getResultItem(brass, RegistryAccess.EMPTY);
        assertEquals(Items.GOLD_INGOT, result.getItem());
        assertEquals(2, result.getCount());
        assertTrue(handler.getSecondaryOutputs(brass, RegistryAccess.EMPTY).isEmpty());
    }

    @Test
    void heatConditionsEnforceCreate608ExactMatrix() {
        // NONE accepts every heat level
        for (BlazeBurnerBlock.HeatLevel level : BlazeBurnerBlock.HeatLevel.values()) {
            assertTrue(CreateBasinRecipes.satisfiesHeat(
                    mockMixing(new ResourceLocation("create", "mixing/none"),
                            List.of(), List.of(), List.of(), List.of(), HeatCondition.NONE),
                    level));
        }

        // HEATED strictly rejects NONE and SMOULDERING; accepts FADING, KINDLED, SEETHING
        MixingRecipe heated = mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT)), List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(), HeatCondition.HEATED);
        assertFalse(CreateBasinRecipes.satisfiesHeat(heated, BlazeBurnerBlock.HeatLevel.NONE));
        assertFalse(CreateBasinRecipes.satisfiesHeat(heated, BlazeBurnerBlock.HeatLevel.SMOULDERING));
        assertTrue(CreateBasinRecipes.satisfiesHeat(heated, BlazeBurnerBlock.HeatLevel.FADING));
        assertTrue(CreateBasinRecipes.satisfiesHeat(heated, BlazeBurnerBlock.HeatLevel.KINDLED));
        assertTrue(CreateBasinRecipes.satisfiesHeat(heated, BlazeBurnerBlock.HeatLevel.SEETHING));

        // SUPERHEATED accepts ONLY SEETHING
        CompactingRecipe superheated = mockCompacting(
                new ResourceLocation("create", "compacting/blaze_cake_base"),
                List.of(Ingredient.of(Items.COAL)), List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.DIAMOND, 1), 1.0F)),
                List.of(), HeatCondition.SUPERHEATED);
        assertFalse(CreateBasinRecipes.satisfiesHeat(superheated, BlazeBurnerBlock.HeatLevel.NONE));
        assertFalse(CreateBasinRecipes.satisfiesHeat(superheated, BlazeBurnerBlock.HeatLevel.SMOULDERING));
        assertFalse(CreateBasinRecipes.satisfiesHeat(superheated, BlazeBurnerBlock.HeatLevel.FADING));
        assertFalse(CreateBasinRecipes.satisfiesHeat(superheated, BlazeBurnerBlock.HeatLevel.KINDLED));
        assertTrue(CreateBasinRecipes.satisfiesHeat(superheated, BlazeBurnerBlock.HeatLevel.SEETHING));
    }

    @Test
    void standaloneBasinBaseWrapperNeverLeaksIntoMixingOrCompactingHandlers() {
        BasinRecipe baseWrapper = mock(BasinRecipe.class);
        when(baseWrapper.getId()).thenReturn(new ResourceLocation("create", "basin/synthetic"));
        when(baseWrapper.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.SUGAR)));
        when(baseWrapper.getFluidIngredients()).thenReturn(NonNullList.create());
        when(baseWrapper.getRollableResults()).thenReturn(List.of(new ProcessingOutput(new ItemStack(Items.PAPER), 1.0F)));
        when(baseWrapper.getFluidResults()).thenReturn(NonNullList.create());

        assertTrue(CreateBasinRecipes.isStandaloneBasinBaseRecipe(baseWrapper));
        assertFalse(CreateBasinRecipes.isMixingRecipe(baseWrapper));
        assertFalse(CreateBasinRecipes.isCompactingRecipe(baseWrapper));
        assertNull(CreateBasinRecipes.ingredientSpecsFor(baseWrapper, testFluidToken()));

        ModType mixerType = ModType.byId(CreateModIds.ID_MIXER);
        ModType compactType = ModType.byId(CreateModIds.ID_COMPACTING);
        assertFalse(new CreateMixingRecipeHandler(mixerType, testFluidToken()).canHandle(baseWrapper));
        assertFalse(new CreateCompactingRecipeHandler(compactType, testFluidToken()).canHandle(baseWrapper));
    }

    @Test
    void automaticShapelessAndAutomaticPackingFollowCreate608ExactFilters() {
        // Multi-ingredient shapeless recipe (e.g. fermented spider eye) -> automatic_shapeless
        ShapelessRecipe shapelessValid = new ShapelessRecipe(
                new ResourceLocation("minecraft", "fermented_spider_eye"),
                "", CraftingBookCategory.MISC,
                new ItemStack(Items.FERMENTED_SPIDER_EYE),
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.SPIDER_EYE),
                        Ingredient.of(Items.BROWN_MUSHROOM),
                        Ingredient.of(Items.SUGAR)));

        // Single-ingredient shapeless recipe -> rejected by mixer (belongs to crafter automatic_shaped)
        ShapelessRecipe shapelessSingle = new ShapelessRecipe(
                new ResourceLocation("minecraft", "oak_planks"),
                "", CraftingBookCategory.BUILDING,
                new ItemStack(Items.OAK_PLANKS, 4),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.OAK_LOG)));

        // 2x2 identical square (4 clay balls -> clay block) -> automatic_packing, NOT automatic_shapeless
        ShapedRecipe pack2x2 = new ShapedRecipe(
                new ResourceLocation("minecraft", "clay"),
                "", CraftingBookCategory.BUILDING, 2, 2,
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.CLAY_BALL), Ingredient.of(Items.CLAY_BALL),
                        Ingredient.of(Items.CLAY_BALL), Ingredient.of(Items.CLAY_BALL)),
                new ItemStack(Items.CLAY));

        // 3x3 identical square (9 iron ingots -> iron block) -> automatic_packing
        ShapedRecipe pack3x3 = new ShapedRecipe(
                new ResourceLocation("minecraft", "iron_block"),
                "", CraftingBookCategory.BUILDING, 3, 3,
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT),
                        Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT),
                        Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT)),
                new ItemStack(Items.IRON_BLOCK));

        // 4 identical items in a shapeless recipe -> canCompress == true -> press claims it, NOT mixer
        ShapelessRecipe shapeless4Identical = new ShapelessRecipe(
                new ResourceLocation("test", "shapeless_compress_4"),
                "", CraftingBookCategory.MISC,
                new ItemStack(Items.SNOW_BLOCK),
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.SNOWBALL), Ingredient.of(Items.SNOWBALL),
                        Ingredient.of(Items.SNOWBALL), Ingredient.of(Items.SNOWBALL)));

        // Non-identical 2x2 shaped recipe -> neither automatic_shapeless nor automatic_packing
        ShapedRecipe nonIdentical2x2 = new ShapedRecipe(
                new ResourceLocation("minecraft", "coarse_dirt"),
                "", CraftingBookCategory.BUILDING, 2, 2,
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.DIRT), Ingredient.of(Items.GRAVEL),
                        Ingredient.of(Items.GRAVEL), Ingredient.of(Items.DIRT)),
                new ItemStack(Items.COARSE_DIRT, 4));

        // MechanicalCraftingRecipe with 4 identical items -> explicitly excluded from automatic_packing
        MechanicalCraftingRecipe mechCrafting4 = mock(MechanicalCraftingRecipe.class);
        when(mechCrafting4.getId()).thenReturn(new ResourceLocation("create", "mechanical_crafting/quad"));
        when(mechCrafting4.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY,
                Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT),
                Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT)));

        // _manual_only shapeless and packing -> ignored in automation
        ShapelessRecipe manualOnlyShapeless = new ShapelessRecipe(
                new ResourceLocation("test", "mix_manual_only"),
                "", CraftingBookCategory.MISC,
                new ItemStack(Items.COOKIE),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.WHEAT), Ingredient.of(Items.COCOA_BEANS)));
        ShapedRecipe manualOnlyPack = new ShapedRecipe(
                new ResourceLocation("test", "pack_manual_only"),
                "", CraftingBookCategory.MISC, 2, 2,
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.CLAY_BALL), Ingredient.of(Items.CLAY_BALL),
                        Ingredient.of(Items.CLAY_BALL), Ingredient.of(Items.CLAY_BALL)),
                new ItemStack(Items.CLAY));

        // Verify automatic_shapeless
        assertTrue(CreateBasinRecipes.isAutomaticShapelessRecipe(shapelessValid, true, true));
        assertFalse(CreateBasinRecipes.isAutomaticShapelessRecipe(shapelessValid, false, true)); // config off
        assertFalse(CreateBasinRecipes.isAutomaticShapelessRecipe(shapelessSingle, true, true));
        assertFalse(CreateBasinRecipes.isAutomaticShapelessRecipe(pack2x2, true, true)); // IShapedRecipe
        assertFalse(CreateBasinRecipes.isAutomaticShapelessRecipe(shapeless4Identical, true, true)); // press canCompress
        assertTrue(CreateBasinRecipes.isAutomaticShapelessRecipe(shapeless4Identical, true, false)); // press toggle off -> falls back
        assertFalse(CreateBasinRecipes.isAutomaticShapelessRecipe(nonIdentical2x2, true, true));
        assertFalse(CreateBasinRecipes.isAutomaticShapelessRecipe(manualOnlyShapeless, true, true));

        // Verify automatic_packing
        assertTrue(CreateBasinRecipes.isAutomaticPackingRecipe(pack2x2, true));
        assertTrue(CreateBasinRecipes.isAutomaticPackingRecipe(pack3x3, true));
        assertTrue(CreateBasinRecipes.isAutomaticPackingRecipe(shapeless4Identical, true));
        assertFalse(CreateBasinRecipes.isAutomaticPackingRecipe(pack2x2, false)); // config off
        assertFalse(CreateBasinRecipes.isAutomaticPackingRecipe(nonIdentical2x2, true));
        assertFalse(CreateBasinRecipes.isAutomaticPackingRecipe(shapelessValid, true));
        assertFalse(CreateBasinRecipes.isAutomaticPackingRecipe(mechCrafting4, true));
        assertFalse(CreateBasinRecipes.isAutomaticPackingRecipe(manualOnlyPack, true));

        // Vanilla crafting table priority is preserved when no explicit machine binding coordinate is provided
        assertFalse(CreateBasinAliasSupport.isRequestedMixerAlias(null, shapelessValid, null, null));
        assertFalse(CreateBasinAliasSupport.isRequestedCompactingAlias(null, pack3x3, null, null));
    }

    @Test
    void basinCapacityValidatesNineStackedItemSlotsAndTwo1000MbFluidTanks() {
        // 9 identical items for 3x3 packing stack into 1 slot -> valid
        assertTrue(CreateBasinRecipes.validateBasinItemInputCapacity(List.of(
                new ItemStack(Items.IRON_INGOT, 1), new ItemStack(Items.IRON_INGOT, 1),
                new ItemStack(Items.IRON_INGOT, 1), new ItemStack(Items.IRON_INGOT, 1),
                new ItemStack(Items.IRON_INGOT, 1), new ItemStack(Items.IRON_INGOT, 1),
                new ItemStack(Items.IRON_INGOT, 1), new ItemStack(Items.IRON_INGOT, 1),
                new ItemStack(Items.IRON_INGOT, 1))));

        // 10 distinct items exceed 9 input slots -> rejected
        assertFalse(CreateBasinRecipes.validateBasinItemInputCapacity(List.of(
                new ItemStack(Items.STONE), new ItemStack(Items.DIRT), new ItemStack(Items.SAND),
                new ItemStack(Items.GRAVEL), new ItemStack(Items.COBBLESTONE), new ItemStack(Items.OAK_LOG),
                new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.GLASS), new ItemStack(Items.COAL),
                new ItemStack(Items.IRON_INGOT))));

        // 2 distinct fluids <= 1000 mB each -> valid
        assertTrue(CreateBasinRecipes.validateBasinFluidInputCapacity(List.of(
                new FluidStack(Fluids.WATER, 1000),
                new FluidStack(Fluids.LAVA, 500))));

        // Same fluid split into two 500 mB chunks totals 1000 mB in 1 tank -> valid
        assertTrue(CreateBasinRecipes.validateBasinFluidInputCapacity(List.of(
                new FluidStack(Fluids.WATER, 500),
                new FluidStack(Fluids.WATER, 500))));

        // Single fluid > 1000 mB -> rejected (enforceVariety prevents spilling into tank 2)
        assertFalse(CreateBasinRecipes.validateBasinFluidInputCapacity(List.of(
                new FluidStack(Fluids.WATER, 1001))));
        assertFalse(CreateBasinRecipes.validateBasinFluidInputCapacity(List.of(
                new FluidStack(Fluids.WATER, 600),
                new FluidStack(Fluids.WATER, 500))));

        // More than 2 distinct fluids (distinguished by NBT) -> rejected
        FluidStack f1 = new FluidStack(Fluids.WATER, 250);
        FluidStack f2 = new FluidStack(Fluids.LAVA, 250);
        FluidStack f3 = new FluidStack(Fluids.WATER, 250);
        f3.getOrCreateTag().putString("Potion", "minecraft:awkward");
        assertFalse(CreateBasinRecipes.validateBasinFluidInputCapacity(List.of(f1, f2, f3)));
    }

    @Test
    void nativeSelectionDetectsPriorityStealAmbiguousTieAndFilterResolution() {
        // Two recipes matching {copper_ingot, iron_ingot} at HEATED:
        // 1) target mixing recipe -> 2 gold_ingot (brass)
        // 2) competing shapeless recipe -> 1 raw_gold (same 2 ingredients -> ambiguous tie!)
        MixingRecipe brass = mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);
        ShapelessRecipe competingShapeless = new ShapelessRecipe(
                new ResourceLocation("test", "shapeless_alloy"),
                "", CraftingBookCategory.MISC,
                new ItemStack(Items.RAW_GOLD),
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.COPPER_INGOT),
                        Ingredient.of(Items.IRON_INGOT)));

        List<ItemStack> inputs = List.of(new ItemStack(Items.COPPER_INGOT), new ItemStack(Items.IRON_INGOT));

        // Without filter: ambiguous tie blocks mis-crafting before placing inputs
        CreateBasinRecipes.SelectionOutcome tie = CreateBasinRecipes.evaluateNativeSelection(
                CreateBasinRecipes.OperatorKind.MIXER,
                brass,
                List.of(brass, competingShapeless),
                List.of(),
                inputs,
                List.of(),
                BlazeBurnerBlock.HeatLevel.KINDLED,
                stack -> true,
                fluid -> true,
                RegistryAccess.EMPTY,
                true, true, true);
        assertEquals(CreateBasinRecipes.SelectionStatus.AMBIGUOUS_TIE, tie.status());
        assertFalse(tie.isSafe());
        assertEquals(competingShapeless, tie.competingRecipe());

        // With Basin filter set to target output (gold_ingot): competing shapeless is filtered out -> UNIQUE_TARGET
        CreateBasinRecipes.SelectionOutcome resolved = CreateBasinRecipes.evaluateNativeSelection(
                CreateBasinRecipes.OperatorKind.MIXER,
                brass,
                List.of(brass, competingShapeless),
                List.of(),
                inputs,
                List.of(),
                BlazeBurnerBlock.HeatLevel.KINDLED,
                stack -> stack.is(Items.GOLD_INGOT),
                fluid -> false,
                RegistryAccess.EMPTY,
                true, true, true);
        assertEquals(CreateBasinRecipes.SelectionStatus.UNIQUE_TARGET, resolved.status());
        assertTrue(resolved.isSafe());

        // Higher-ingredient recipe beats lower-ingredient recipe (Create sorts descending by getIngredients().size())
        MixingRecipe smallRecipe = mockMixing(
                new ResourceLocation("create", "mixing/small"),
                List.of(Ingredient.of(Items.COPPER_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 1.0F)),
                List.of(),
                HeatCondition.NONE);
        CreateBasinRecipes.SelectionOutcome overridden = CreateBasinRecipes.evaluateNativeSelection(
                CreateBasinRecipes.OperatorKind.MIXER,
                smallRecipe,
                List.of(smallRecipe, brass),
                List.of(),
                inputs,
                List.of(),
                BlazeBurnerBlock.HeatLevel.KINDLED,
                stack -> true,
                fluid -> true,
                RegistryAccess.EMPTY,
                true, true, true);
        assertEquals(CreateBasinRecipes.SelectionStatus.OVERRIDDEN_BY_HIGHER_PRIORITY, overridden.status());
        assertEquals(brass, overridden.competingRecipe());

        // Base mixing recipe has priority over appended potion brewing recipe
        MixingRecipe potionBrew = mockMixing(
                new ResourceLocation("create", "potion_mixing_vanilla_0"),
                List.of(Ingredient.of(Items.NETHER_WART)),
                List.of(FluidIngredient.fromFluid(Fluids.WATER, 1000)),
                List.of(),
                List.of(new FluidStack(Fluids.LAVA, 1000)),
                HeatCondition.HEATED);
        MixingRecipe baseCompeting = mockMixing(
                new ResourceLocation("create", "mixing/custom_wart_water"),
                List.of(Ingredient.of(Items.NETHER_WART)),
                List.of(FluidIngredient.fromFluid(Fluids.WATER, 1000)),
                List.of(new ProcessingOutput(new ItemStack(Items.REDSTONE), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        CreateBasinRecipes.SelectionOutcome potionStolen = CreateBasinRecipes.evaluateNativeSelection(
                CreateBasinRecipes.OperatorKind.MIXER,
                potionBrew,
                List.of(baseCompeting),
                List.of(potionBrew),
                List.of(new ItemStack(Items.NETHER_WART)),
                List.of(new FluidStack(Fluids.WATER, 1000)),
                BlazeBurnerBlock.HeatLevel.KINDLED,
                stack -> true,
                fluid -> true,
                RegistryAccess.EMPTY,
                true, true, true);
        assertEquals(CreateBasinRecipes.SelectionStatus.OVERRIDDEN_BY_HIGHER_PRIORITY, potionStolen.status());
        assertEquals(baseCompeting, potionStolen.competingRecipe());

        // Fluid filter pointing at potion output resolves conflict in favor of potionBrew
        CreateBasinRecipes.SelectionOutcome potionFiltered = CreateBasinRecipes.evaluateNativeSelection(
                CreateBasinRecipes.OperatorKind.MIXER,
                potionBrew,
                List.of(baseCompeting),
                List.of(potionBrew),
                List.of(new ItemStack(Items.NETHER_WART)),
                List.of(new FluidStack(Fluids.WATER, 1000)),
                BlazeBurnerBlock.HeatLevel.KINDLED,
                stack -> false,
                fluid -> fluid.getFluid() == Fluids.LAVA,
                RegistryAccess.EMPTY,
                true, true, true);
        assertTrue(potionFiltered.isSafe());
    }

    @Test
    void fluidOnlyCompactingKeepsMillibucketsWhenNativePatternsAreEnabled() {
        var recipe = mockCompacting(ResourceLocation.parse("create:compacting/test_fluid"), List.of(),
                List.of(FluidIngredient.fromFluid(Fluids.WATER, 1000)),
                List.of(new ProcessingOutput(new ItemStack(Items.ICE), 1.0F)), List.of(), HeatCondition.NONE);
        CreateBasinRegistration.registerModTypes();
        var handler = new CreateCompactingRecipeHandler(ModType.byId(CreateModIds.ID_COMPACTING), testFluidToken());
        var specs = handler.getIngredients(recipe);
        assertEquals(1, specs.size());
        var input = ImmutableRecipeGraphProjector.projectIngredient(specs.get(0));
        assertNotNull(input);
        assertEquals(1000L, input.count());
        assertTrue(input.alternatives().get(0).isFluid());
        var consumer = new RecipeNode(recipe.getId(), ImmutableRecipeGraphProjector.material(new ItemStack(Items.ICE), true),
                1, List.of(input));
        var request = mock(PatternRequest.class);
        when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1, 0));
        var boundaries = new PatternDependencyBoundaries(request, Map.of(), PlanningPreferences.empty(), Map.of(), id -> Map.of());
        assertNull(boundaries.resolve(consumer, 0, input));
    }

    @Test
    void compactingHandlerHandlesMultiOutputProbabilisticAndFluidInputs() {
        CompactingRecipe recipe = mockCompacting(
                new ResourceLocation("create", "compacting/blaze_cake_mix"),
                List.of(Ingredient.of(Items.NETHERRACK), Ingredient.of(Items.SUGAR)),
                List.of(FluidIngredient.fromFluid(Fluids.LAVA, 250)),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.MAGMA_BLOCK, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.BLAZE_POWDER, 1), 0.25F)),
                List.of(),
                HeatCondition.HEATED);

        CreateBasinRegistration.registerModTypes();
        ModType compactType = ModType.byId(CreateModIds.ID_COMPACTING);
        CreateCompactingRecipeHandler handler = new CreateCompactingRecipeHandler(compactType, testFluidToken());

        assertTrue(handler.canHandle(recipe));
        assertTrue(handler.supportsDeterministicProjection(recipe));
        assertTrue(handler.usesFrozenTerminalPrefix(recipe));
        assertNull(handler.terminalMode(recipe));
        assertTrue(handler.getSecondaryOutputs(recipe, RegistryAccess.EMPTY).isEmpty()); // 25% is NOT guaranteed
        assertTrue(handler.requiresTargetedProduction(recipe, new ItemStack(Items.BLAZE_POWDER)));

        List<IngredientSpec> specs = handler.getIngredients(recipe);
        assertNotNull(specs);
        assertEquals(3, specs.size());
        ItemStack lavaToken = FluidTokenItem.token(testFluidToken(), new FluidStack(Fluids.LAVA, 250));
        assertTrue(specs.get(2).ingredient().test(lavaToken));
        assertEquals(250, specs.get(2).count());

        // All-probabilistic compacting recipe switches to TerminalMode.ACTUAL_OUTPUT
        CompactingRecipe allRandom = mockCompacting(
                new ResourceLocation("create", "compacting/chance_only"),
                List.of(Ingredient.of(Items.SAND)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.5F)),
                List.of(),
                HeatCondition.NONE);
        assertFalse(handler.supportsDeterministicProjection(allRandom));
        assertEquals(ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT, handler.terminalMode(allRandom));
    }

    @Test
    void collectTypedBasinPoolFallsBackGracefullyAndNativeSelectionRespectsBrewingToggle() {
        MixingRecipe brass = mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        RecipeManager manager = mock(RecipeManager.class);
        when(manager.getRecipes()).thenReturn(List.<Recipe<?>>of(brass));

        var pool = CreateBasinRecipes.collectTypedBasinPool(
                manager, CreateBasinRecipes.OperatorKind.MIXER, true, true);
        assertEquals(1, pool.size());
        assertTrue(pool.contains(brass));

        // allowBrewingInMixer = false 时，原生选方禁止命中动态酿造配方
        MixingRecipe potionBrew = mockMixing(
                new ResourceLocation("create", "potion_mixing_vanilla_0"),
                List.of(Ingredient.of(Items.NETHER_WART)),
                List.of(FluidIngredient.fromFluid(Fluids.WATER, 1000)),
                List.of(),
                List.of(new FluidStack(Fluids.LAVA, 1000)),
                HeatCondition.HEATED);
        CreateBasinRecipes.SelectionOutcome disabledBrew = CreateBasinRecipes.evaluateNativeSelection(
                CreateBasinRecipes.OperatorKind.MIXER,
                potionBrew,
                List.of(),
                List.of(potionBrew),
                List.of(new ItemStack(Items.NETHER_WART)),
                List.of(new FluidStack(Fluids.WATER, 1000)),
                BlazeBurnerBlock.HeatLevel.KINDLED,
                stack -> true,
                fluid -> true,
                RegistryAccess.EMPTY,
                true, true, false);
        assertEquals(CreateBasinRecipes.SelectionStatus.NO_MATCH, disabledBrew.status());
        assertFalse(disabledBrew.isSafe());
    }
}
