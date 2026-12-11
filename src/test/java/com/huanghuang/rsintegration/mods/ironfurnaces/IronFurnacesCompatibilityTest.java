package com.huanghuang.rsintegration.mods.ironfurnaces;

import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.mods.vanilla.VanillaFurnaceFuelPolicy;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static com.huanghuang.rsintegration.mods.ironfurnaces.IronFurnacesBatchDelegate.*;
import static org.junit.jupiter.api.Assertions.*;

class IronFurnacesCompatibilityTest extends BootstrapTest {

    @Test
    void nativePhysicalBatchCanExceedTheGenericDispatchWindow() {
        assertTrue(new IronFurnacesBatchDelegate().expandsFlatBatchOperationLimit());
        assertEquals(32, expandedFlatBatchOperationLimit(32, 1));
        assertEquals(32, expandedFlatBatchOperationLimit(32, 6));
        assertEquals(64, expandedFlatBatchOperationLimit(32, 64));
        assertEquals(384, expandedFlatBatchOperationLimit(32, 384));
        assertEquals(512, expandedFlatBatchOperationLimit(512, 384));
    }

    @Test
    void smallAndWindowedOrdersUseBothFactoryWorkersWithinLaneCapacity() {
        assertEquals(1, parallelWorkerBatchSize(2, 2, 6));
        assertEquals(2, parallelWorkerBatchSize(3, 2, 6));
        assertEquals(6, parallelWorkerBatchSize(32, 2, 6));
        assertEquals(16, parallelWorkerBatchSize(32, 2, 384));
        assertEquals(1, parallelWorkerBatchSize(32, 2, 1));
    }

    @Test
    void factoryBatchSplitsAStackAcrossSixLanes() {
        var lanes = splitFactoryMaterials(stacks(Items.IRON_ORE, 6));
        assertEquals(6, lanes.size());
        assertTrue(lanes.stream().allMatch(s -> s.is(Items.IRON_ORE) && s.getCount() == 1));
    }

    @Test
    void rainbowFactoryBatchFillsSixFullLanes() {
        var lanes = splitFactoryMaterials(stacks(Items.CLAY_BALL, 64, 64, 64, 64, 64, 64), 64);
        assertEquals(6, lanes.size());
        assertTrue(lanes.stream().allMatch(s -> s.is(Items.CLAY_BALL) && s.getCount() == 64));
        assertEquals(6, requiredFactoryLanes(384, 64));
        assertEquals(2, requiredFactoryLanes(65, 64));
        assertEquals(384, plannedBatchSize(true, true, 400, 64));
        assertEquals(384, plannedBatchSize(true, false, 400, 64));
        assertEquals(64, plannedBatchSize(false, true, 400, 64));
        assertEquals(64, plannedBatchSize(false, false, 400, 64));
    }

    @Test
    void rainbowFactoryBatchUsesFullLaneBeforeRemainderLane() {
        var lanes = splitFactoryMaterials(stacks(Items.CLAY_BALL, 65), 64);
        assertEquals(2, lanes.size());
        assertEquals(64, lanes.get(0).getCount());
        assertEquals(1, lanes.get(1).getCount());
    }

    @Test
    void factoryLayoutMapsOneReservationOntoOwnedInputOutputPairs() {
        boolean[] leased = {false, true, false, true, true, false};
        boolean[] free = {true, true, true, true, true, true};
        IronFactoryLanePlan plan = IronFactoryLanePlan.plan(new ItemStack(Items.CLAY_BALL), 9, 4, false, leased, free);

        assertNotNull(plan);
        assertEquals(9, plan.operations());
        assertEquals(List.of(8, 10, 11), plan.lanes().stream().map(IronFactoryLanePlan.Lane::inputSlot).toList());
        assertEquals(List.of(14, 16, 17), plan.lanes().stream().map(IronFactoryLanePlan.Lane::outputSlot).toList());
        assertEquals(List.of(4, 4, 1), plan.lanes().stream().map(l -> l.input().getCount()).toList());
        assertNull(IronFactoryLanePlan.plan(new ItemStack(Items.CLAY_BALL),
                10, 4, false, leased, new boolean[]{true, true, true, false, true, true}));
    }

    @Test
    void ordinaryFactorySpreadsQueuedWorkAcrossAllSixLanes() {
        boolean[] all = {true, true, true, true, true, true};
        IronFactoryLanePlan plan = IronFactoryLanePlan.plan(new ItemStack(Items.IRON_ORE), 64, 64, true, all, all);

        assertNotNull(plan);
        assertEquals(List.of(11, 11, 11, 11, 10, 10), plan.lanes().stream().map(l -> l.input().getCount()).toList());
        assertEquals(6, requiredFactoryLanes(64, 64, false));
        assertEquals(1, requiredFactoryLanes(64, 64, true));
    }

    @Test
    void oversizedRainbowBatchesSplitByPhysicalMachineCapacity() {
        assertEquals(List.of(64, 1), physicalBatchSizes(65, 64));
        assertEquals(List.of(384, 1), physicalBatchSizes(385, 384));
        assertEquals(2, physicalCycleCount(65, 64));
        assertEquals(2, physicalCycleCount(385, 384));
    }

    @Test
    void ordinaryFurnaceProfilePreloadsButKeepsSerialCycleSemantics() {
        IronFurnaceBatchProfile profile = IronFurnaceBatchProfile.of(false, false, 64);
        assertEquals(64, profile.physicalCapacity());
        assertEquals(64, profile.plannedBatchSize(400));
        assertEquals(64, profile.processingCycles(64));
        assertTrue(profile.preloadsInput());
    }

    @Test
    void ordinaryFurnaceFuelChecksEveryLogicalInputCycle() {
        IronFurnaceBatchProfile profile = IronFurnaceBatchProfile.of(false, false, 64);
        assertEquals(64, profile.processingCycles(64));
        assertEquals(65, profile.processingCycles(65));
    }

    @Test
    void ordinaryFactoryProfilePreloadsEachLaneAndRunsSixLanesInParallel() {
        IronFurnaceBatchProfile profile = IronFurnaceBatchProfile.of(true, false, 64);
        assertEquals(384, profile.physicalCapacity());
        assertEquals(384, profile.plannedBatchSize(400));
        assertEquals(11, profile.processingCycles(64));
        assertTrue(profile.preloadsInput());
    }

    @Test
    void rainbowProfileUsesOneMultipliedCyclePerPhysicalBatch() {
        IronFurnaceBatchProfile profile = IronFurnaceBatchProfile.of(true, true, 64);
        assertEquals(384, profile.physicalCapacity());
        assertEquals(1, profile.processingCycles(384));
        assertEquals(2, profile.processingCycles(385));
    }

    @Test
    void graphBatchesShareOperationsAcrossWorkersWithinPhysicalCapacity() {
        assertEquals(129, parallelWorkerBatchSize(129, 1, 384));
        assertEquals(65, parallelWorkerBatchSize(129, 2, 384));
        assertEquals(64, parallelWorkerBatchSize(129, 1, 64));
        assertEquals(1, parallelWorkerBatchSize(0, 1, 64));
        assertEquals(1, parallelWorkerBatchSize(129, 0, 64));
        assertEquals(1, parallelWorkerBatchSize(129, 1, 0));
    }

    @Test
    void rainbowFactorySplitsA129OperationGraphBatchAcrossPhysicalLanes() {
        var lanes = splitFactoryMaterials(stacks(Items.CLAY_BALL, 64, 64, 1), 64);
        assertEquals(List.of(64, 64, 1), lanes.stream().map(ItemStack::getCount).toList());
    }

    @Test
    void rainbowBatchMergesAFullStackForOneSmeltCycle() {
        ItemStack merged = mergeBatchMaterials(stacks(Items.CLAY_BALL, 32, 32), 64);
        assertTrue(merged.is(Items.CLAY_BALL));
        assertEquals(64, merged.getCount());
        assertTrue(mergeBatchMaterials(stacks(Items.CLAY_BALL, 64, 1), 64).isEmpty());
    }

    @Test
    void factoryBatchRejectsInvalidLaneCounts() {
        assertTrue(splitFactoryMaterials(List.of(ItemStack.EMPTY)).isEmpty());
        assertTrue(splitFactoryMaterials(stacks(Items.IRON_ORE, 7)).isEmpty());
        assertTrue(splitFactoryMaterials(stacks(Items.IRON_ORE, 64, 64, 64, 64, 64, 64, 1), 64).isEmpty());
    }

    @Test
    void rainbowFuelUsesIronFurnacesScaledBurnTicks() {
        assertEquals(320, effectiveFuelTicks(1600, 40, 1, 1));
        assertEquals(640, effectiveFuelTicks(1600, 40, 2, 1));
        assertEquals(160, effectiveFuelTicks(1600, 40, 1, 2));
        assertEquals(0, effectiveFuelTicks(100, 1, 1, 1));
        assertEquals(80, requiredFuelTicks(40, 2, 0));
        assertEquals(30, requiredFuelTicks(40, 2, 50));
    }

    @Test
    void speedAugmentDoublesCoalNeededForTheReported125GlassOperations() {
        for (int tierCookTicks : List.of(200, 80, 40, 20)) {
            assertEquals(16, selectCoal(tierCookTicks, false, false, 0).amount());
            assertEquals(32, selectCoal(tierCookTicks, true, false, 0).amount());
            assertEquals(8, selectCoal(tierCookTicks, false, true, 0).amount());
        }
    }

    @Test
    void speedAugmentFuelBudgetCreditsAlreadyBurningFuel() {
        assertEquals(31, selectCoal(40, true, false, 80).amount());
        assertEquals(0, requiredFuelTicks(20, 125, 2500));
    }

    @Test
    void plannedRecipeTimeKeepsShortLivedFuelsUsableBeforeInputsArePlaced() {
        int cookTicks = cookingTicks(200, 100, false, false);
        int required = requiredFuelTicks(cookTicks, 32, 0);
        var selection = VanillaFurnaceFuelPolicy.select(List.of(new ItemStack(Items.STICK, 64)), List.of(), required,
                stack -> effectiveFuelTicks(100, cookTicks, false, false));

        assertEquals(100, cookTicks);
        assertNotNull(selection);
        assertFalse(selection.partial());
        assertEquals(64, selection.amount());
    }

    @Test
    void cookingAndBurnTimeRoundLikeIronFurnacesWithAugments() {
        assertEquals(28, cookingTicks(40, 145, false, false));
        assertEquals(61, cookingTicks(41, 300, false, false));
        assertEquals(30, cookingTicks(41, 300, true, false));
        assertEquals(77, cookingTicks(41, 300, false, true));
        assertEquals(1, cookingTicks(1, 100, true, false));
        assertEquals(0, effectiveFuelTicks(300, 1, true, false));
        assertEquals(2, effectiveFuelTicks(300, 1, false, true));
    }

    @Test
    void bindingModesOnlyMatchTheirCorrespondingCookingType() {
        ModType furnace = register("ironfurnaces_furnace"), blast = register("ironfurnaces_blast_furnace"),
                smoker = register("ironfurnaces_smoker"), vanillaFurnace = register("vanilla_furnace"),
                vanillaBlast = register("vanilla_blast_furnace"), vanillaSmoker = register("vanilla_smoker");

        assertTrue(AltarBindingRegistry.isCompatibleMachineType(vanillaFurnace, furnace));
        assertFalse(AltarBindingRegistry.isCompatibleMachineType(vanillaBlast, furnace));
        assertFalse(AltarBindingRegistry.isCompatibleMachineType(vanillaSmoker, furnace));
        assertTrue(AltarBindingRegistry.isCompatibleMachineType(vanillaBlast, blast));
        assertTrue(AltarBindingRegistry.isCompatibleMachineType(vanillaSmoker, smoker));
        assertFalse(AltarBindingRegistry.isCompatibleMachineType(register("goety"), furnace));
    }

    @Test
    void compatibleBindingPreservesConcreteDelegateType() {
        ModType requested = register("vanilla_furnace"), concrete = register("ironfurnaces_furnace"),
                unrelated = register("pmmo_salvage_owner");
        assertSame(concrete, AltarBindingRegistry.executionTypeForBinding(requested, concrete));
        assertSame(requested, AltarBindingRegistry.executionTypeForBinding(requested, unrelated));
    }

    @Test
    void concreteCookingRecipesMapToMatchingRecipeTypes() {
        assertEquals(RecipeType.SMELTING, recipeType(new SmeltingRecipe(
                new ResourceLocation("test", "smelting"), "test", CookingBookCategory.MISC, Ingredient.EMPTY, ItemStack.EMPTY, 0, 200)));
        assertEquals(RecipeType.BLASTING, recipeType(new BlastingRecipe(
                new ResourceLocation("test", "blasting"), "test", CookingBookCategory.MISC, Ingredient.EMPTY, ItemStack.EMPTY, 0, 100)));
        assertEquals(RecipeType.SMOKING, recipeType(new SmokingRecipe(
                new ResourceLocation("test", "smoking"), "test", CookingBookCategory.MISC, Ingredient.EMPTY, ItemStack.EMPTY, 0, 100)));
    }

    @Test
    void bindingPrefixMigrationPreservesMachineIdentity() {
        String original = "ironfurnaces_furnace||block.ironfurnaces.diamond_furnace";
        assertEquals("ironfurnaces_blast_furnace||block.ironfurnaces.diamond_furnace",
                BindingStorage.replaceBlockKeyPrefix(original, IronFurnacesRSModule.BLAST_TYPE_ID));
        assertTrue(IronFurnaceBindingUpdater.isIronFurnaceBlockKey(original));
        assertTrue(IronFurnaceBindingUpdater.isIronFurnaceBlockKey("ironfurnaces_smoker||block.ironfurnaces.diamond_furnace"));
        assertFalse(IronFurnaceBindingUpdater.isIronFurnaceBlockKey("vanilla_furnace||block.minecraft.furnace"));
    }

    @Test
    void allIronFurnaceCookingPrefixesRemainGuiVisible() {
        IronFurnacesRSModule.INSTANCE.registerModType();
        IronFurnacesRSModule.INSTANCE.registerBindingTargets();
        assertTrue(BindingEventHandler.supportsGuiByBlockKey("ironfurnaces_furnace||block.ironfurnaces.diamond_furnace"));
        assertTrue(BindingEventHandler.supportsGuiByBlockKey("ironfurnaces_blast_furnace||block.ironfurnaces.diamond_furnace"));
        assertTrue(BindingEventHandler.supportsGuiByBlockKey("ironfurnaces_smoker||block.ironfurnaces.diamond_furnace"));
    }

    @Test
    void cookingRecipeTypesMapToBindingPrefixes() {
        assertEquals(IronFurnacesRSModule.TYPE_ID, IronFurnaceBindingUpdater.prefixFor(RecipeType.SMELTING));
        assertEquals(IronFurnacesRSModule.BLAST_TYPE_ID, IronFurnaceBindingUpdater.prefixFor(RecipeType.BLASTING));
        assertEquals(IronFurnacesRSModule.SMOKER_TYPE_ID, IronFurnaceBindingUpdater.prefixFor(RecipeType.SMOKING));
        assertNull(IronFurnaceBindingUpdater.prefixFor(RecipeType.CAMPFIRE_COOKING));
    }

    private static List<ItemStack> stacks(Item item, int... counts) {
        return IntStream.of(counts).mapToObj(c -> new ItemStack(item, c)).toList();
    }

    private static VanillaFurnaceFuelPolicy.Selection selectCoal(int tierCookTicks, boolean speed, boolean fuel, int burnTime) {
        int cookTicks = cookingTicks(tierCookTicks, 200, speed, fuel);
        var selection = VanillaFurnaceFuelPolicy.select(List.of(new ItemStack(Items.COAL, 64)), List.of("minecraft:coal"),
                requiredFuelTicks(cookTicks, 125, burnTime), stack -> effectiveFuelTicks(1600, cookTicks, speed, fuel));
        assertNotNull(selection);
        assertFalse(selection.partial());
        return selection;
    }

    private static ModType register(String id) {
        return BatchDelegateRegistry.register(id, new String[0], new String[0], new String[0], () -> null);
    }
}
