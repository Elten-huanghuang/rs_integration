package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyBatchDelegate.CancellationRecoveryPlan;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeOutcome;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeStatus;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlock;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingInventory;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import com.simibubi.create.content.processing.sequenced.SequencedRecipe;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Comprehensive JUnit 5 verification of Create 6.0.8 Sequenced Assembly:
 * <ul>
 *     <li>{@code precision_mechanism} (5 loops × 3 deploying steps = 15 steps, 120/150 weighted pool + 8 scraps,
 *     genuine {@code SequencedAssembly} NBT stepping, mid-way cancellation honesty)</li>
 *     <li>{@code sturdy_sheet} (500 mB lava filling + 2 pressing steps, 100% deterministic pure graph)</li>
 *     <li>{@code track} (2 deploying steps + 1 pressing step, 100% deterministic pure graph)</li>
 *     <li>Custom generic sequence with {@code cutting}, {@code keepHeldItem} catalyst, and durability tool</li>
 *     <li>Sub-steps never exposed as standalone recipes + Saw filter &amp; Step 0 conflict guards</li>
 * </ul>
 */
class SequencedAssemblyPipelineTest extends BootstrapTest {

    private static Item testFluidToken() {
        return InkFluidTestFixtures.tokenItem();
    }

    @BeforeAll
    static void initRegistrations() {
        CreateAssemblyRegistration.registerModTypes();
        CreateAssemblyRegistration.registerHandlers();
        CreateAssemblyRegistration.registerExclusions();
    }

    // -------------------------------------------------------------------------
    // 1. precision_mechanism: 5 loops × 3 steps = 15 steps, 80% + 8 scraps
    // -------------------------------------------------------------------------

    @Test
    void precisionMechanismParses15Steps80PercentWeightedPoolAndHonestMidwayCancel() {
        SequencedAssemblyRecipe precision = buildPrecisionMechanismRecipe();
        SequencedAssemblyRecipeHandler handler = new SequencedAssemblyRecipeHandler(testFluidToken());

        assertTrue(handler.canHandle(precision));
        assertTrue(handler.hasCustomSecondaryOutputs(precision));
        assertTrue(handler.hasStructuredOutputContract(precision));

        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(precision, testFluidToken());
        assertNotNull(analyzed);
        assertEquals(5, analyzed.loops());
        assertEquals(3, analyzed.sequenceSteps().size());
        assertEquals(15, analyzed.totalSteps());
        assertEquals(Set.of(AssemblyStepKind.DEPLOYING), analyzed.requiredKinds());
        assertFalse(analyzed.hasFluidSteps());

        // Aggregated inputs: 1x golden_sheet + 5x cogwheel + 5x large_cogwheel + 5x iron_nugget
        List<IngredientSpec> specs = handler.getIngredients(precision);
        assertNotNull(specs);
        assertEquals(4, specs.size());
        assertEquals(1, specs.get(0).count());
        assertEquals(5, specs.get(1).count());
        assertEquals(5, specs.get(2).count());
        assertEquals(5, specs.get(3).count());
        assertTrue(specs.stream().allMatch(s -> s.role() == DemandRole.CONSUMED));

        // Weighted pool outputs (120+8+8+5+3+2+2+1+1 = 150.0 -> 80% primary + 20% 8 scraps)
        List<RecipeOutputSpec> declared = handler.getDeclaredOutputs(precision, RegistryAccess.EMPTY);
        assertEquals(9, declared.size());
        assertEquals(0.8D, declared.get(0).probability().chance(), 1e-9);
        assertEquals(0L, declared.get(0).guaranteedMinimum());
        assertFalse(declared.get(0).probability().isGuaranteed());

        Set<String> rollGroups = declared.stream()
                .map(s -> s.probability().rollGroup())
                .collect(Collectors.toSet());
        assertEquals(Set.of("create:weighted:" + precision.getId()), rollGroups);

        // Must route through ProbabilisticProduction + ACTUAL_OUTPUT (never pure deterministic!)
        assertFalse(handler.hasDeterministicPrimaryOutput(precision));
        assertTrue(handler.hasRandomizedOutputs(precision));
        assertFalse(handler.supportsDeterministicProjection(precision));
        assertEquals(ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT, handler.terminalMode(precision));
        assertTrue(handler.usesFrozenTerminalPrefix(precision));
        assertTrue(handler.requiresTargetedProduction(precision, new ItemStack(Items.COMPARATOR)));
        assertTrue(handler.requiresTargetedProduction(precision, new ItemStack(Items.CLOCK)));
        assertTrue(handler.getSecondaryOutputs(precision, RegistryAccess.EMPTY).isEmpty());

        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                precision.getId(), declared, OutputContract.Source.SLOT);
        assertTrue(contract.permitsEmptyResult());

        // Verify genuine Create "SequencedAssembly" NBT progression across 15 steps
        for (int step = 1; step < 15; step++) {
            ItemStack halfBuilt = new ItemStack(Items.GOLD_NUGGET); // transitional item
            halfBuilt.setTag(SequencedAssemblyRecipeSupport.createSequencedAssemblyTag(
                    precision.getId(), step, 15));
            assertTrue(SequencedAssemblyRecipeSupport.isExpectedTransitionalAtStep(halfBuilt, precision, step));
            assertEquals(step, SequencedAssemblyRecipeSupport.readAssemblyStep(halfBuilt));
            assertEquals(step / 15.0F, SequencedAssemblyRecipeSupport.readAssemblyProgress(halfBuilt), 1e-6F);
            assertFalse(SequencedAssemblyRecipeSupport.isPossibleFinalOutput(precision, halfBuilt));
        }

        // Real final output (main OR scrap) carries no SequencedAssembly tag
        assertTrue(SequencedAssemblyRecipeSupport.isPossibleFinalOutput(precision, new ItemStack(Items.COMPARATOR)));
        assertTrue(SequencedAssemblyRecipeSupport.isPossibleFinalOutput(precision, new ItemStack(Items.CLOCK)));

        // Mid-way cancellation at Step 7 (after 7 real steps completed: 3 cogwheels, 2 large_cogwheels, 2 nuggets used):
        ItemStack halfBuiltStep7 = new ItemStack(Items.GOLD_NUGGET);
        halfBuiltStep7.setTag(SequencedAssemblyRecipeSupport.createSequencedAssemblyTag(
                precision.getId(), 7, 15));
        List<ItemStack> remainingFuture = List.of(
                ItemStack.EMPTY,                    // base gold sheet already consumed in step 0!
                new ItemStack(Items.OAK_BUTTON, 2), // 2 remaining cogwheels
                new ItemStack(Items.STONE_BUTTON, 3), // 3 remaining large cogwheels
                new ItemStack(Items.IRON_NUGGET, 3)); // 3 remaining iron nuggets

        CancellationRecoveryPlan cancelStep7 = SequencedAssemblyBatchDelegate.buildCancellationRecovery(
                7, false,
                halfBuiltStep7,
                new ItemStack(Items.STONE_BUTTON, 1), // step 7 active held not yet settled
                false,
                ItemStack.EMPTY,
                remainingFuture,
                specs,
                Map.of(),
                List.of());

        // Consumed MUST be true (never double-refund gold sheet or steps 0..6!)
        assertTrue(cancelStep7.inputsConsumed());
        // Half-built item with exact Step=7 NBT is preserved in transformedAndByproductReturns!
        assertEquals(1, cancelStep7.transformedAndByproductReturns().size());
        ItemStack returnedHalfBuilt = cancelStep7.transformedAndByproductReturns().get(0);
        assertTrue(SequencedAssemblyRecipeSupport.isExpectedTransitionalAtStep(returnedHalfBuilt, precision, 7));
        // Unconsumed original inputs contain ONLY the remaining unexecuted steps + unsettled step 7 held item!
        assertEquals(4, cancelStep7.unconsumedOriginalInputs().size());
        assertTrue(cancelStep7.unconsumedOriginalInputs().stream()
                .noneMatch(s -> s.getItem() == Items.GOLD_INGOT), "Must NEVER double-refund consumed gold sheet!");
    }

    // -------------------------------------------------------------------------
    // 2. sturdy_sheet: 500 mB lava filling + 2 pressing steps, 100% deterministic
    // -------------------------------------------------------------------------

    @Test
    void sturdySheetParses500MbLavaAndTwoPressesAs100PercentDeterministicAndRecoversFluidHonestly() {
        SequencedAssemblyRecipe sturdy = buildSturdySheetRecipe();
        SequencedAssemblyRecipeHandler handler = new SequencedAssemblyRecipeHandler(testFluidToken());

        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(sturdy, testFluidToken());
        assertNotNull(analyzed);
        assertEquals(1, analyzed.loops());
        assertEquals(3, analyzed.totalSteps());
        assertEquals(Set.of(AssemblyStepKind.FILLING, AssemblyStepKind.PRESSING), analyzed.requiredKinds());
        assertTrue(analyzed.hasFluidSteps());
        assertEquals(500, analyzed.sequenceSteps().get(0).requiredFluidMb());

        // Inputs: 1x obsidian dust + 500 mB minecraft:lava fluid token
        List<IngredientSpec> specs = handler.getIngredients(sturdy);
        assertNotNull(specs);
        assertEquals(2, specs.size());
        assertEquals(1, specs.get(0).count());
        assertEquals(500, specs.get(1).count());
        ItemStack lavaToken = FluidTokenItem.token(testFluidToken(), new FluidStack(Fluids.LAVA, 500));
        assertTrue(specs.get(1).ingredient().test(lavaToken));

        // 100% deterministic -> enters pure recursive graph!
        assertTrue(handler.hasDeterministicPrimaryOutput(sturdy));
        assertFalse(handler.hasRandomizedOutputs(sturdy));
        assertTrue(handler.supportsDeterministicProjection(sturdy));
        assertNull(handler.terminalMode(sturdy));
        assertFalse(handler.usesFrozenTerminalPrefix(sturdy));
        assertEquals(Items.OBSIDIAN, handler.getResultItem(sturdy, RegistryAccess.EMPTY).getItem());

        // Cancel BEFORE Step 0 settles (Spout processingTicks > 5): full refund of obsidian dust + 500 mB lava token!
        CancellationRecoveryPlan cancelBeforeSettle = SequencedAssemblyBatchDelegate.buildCancellationRecovery(
                0, false,
                new ItemStack(Items.CRYING_OBSIDIAN),
                ItemStack.EMPTY, false,
                lavaToken,
                List.of(ItemStack.EMPTY, ItemStack.EMPTY),
                specs, Map.of(), List.of());
        assertFalse(cancelBeforeSettle.inputsConsumed());
        assertTrue(cancelBeforeSettle.transformedAndByproductReturns().isEmpty());
        assertEquals(2, cancelBeforeSettle.unconsumedOriginalInputs().size());
        assertTrue(cancelBeforeSettle.unconsumedOriginalInputs().stream()
                .anyMatch(FluidTokenItem::isToken), "Unconsumed 500 mB lava must be returned as fluid token");

        // Cancel AFTER Step 0 settles (lava consumed, waiting for Press #1): returns half-built NBT, NO lava double-refund!
        ItemStack halfBuiltSturdy = new ItemStack(Items.NETHERITE_SCRAP);
        halfBuiltSturdy.setTag(SequencedAssemblyRecipeSupport.createSequencedAssemblyTag(
                sturdy.getId(), 1, 3));
        CancellationRecoveryPlan cancelAfterLava = SequencedAssemblyBatchDelegate.buildCancellationRecovery(
                1, false,
                halfBuiltSturdy,
                ItemStack.EMPTY, false,
                ItemStack.EMPTY,
                List.of(ItemStack.EMPTY, ItemStack.EMPTY),
                specs, Map.of(), List.of());
        assertTrue(cancelAfterLava.inputsConsumed());
        assertTrue(cancelAfterLava.unconsumedOriginalInputs().isEmpty(), "Consumed lava & dust must NOT be refunded!");
        assertEquals(1, cancelAfterLava.transformedAndByproductReturns().size());
        assertTrue(SequencedAssemblyRecipeSupport.isExpectedTransitionalAtStep(
                cancelAfterLava.transformedAndByproductReturns().get(0), sturdy, 1));
    }

    // -------------------------------------------------------------------------
    // 3. track: 2 deploying (iron/zinc nugget) + 1 pressing, 100% deterministic
    // -------------------------------------------------------------------------

    @Test
    void trackParsesTwoDeployersAndOnePressAs100PercentDeterministic() {
        SequencedAssemblyRecipe track = buildTrackRecipe();
        SequencedAssemblyRecipeHandler handler = new SequencedAssemblyRecipeHandler(testFluidToken());

        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(track, testFluidToken());
        assertNotNull(analyzed);
        assertEquals(1, analyzed.loops());
        assertEquals(3, analyzed.totalSteps());
        assertEquals(Set.of(AssemblyStepKind.DEPLOYING, AssemblyStepKind.PRESSING), analyzed.requiredKinds());
        assertFalse(analyzed.hasFluidSteps());

        List<IngredientSpec> specs = handler.getIngredients(track);
        assertNotNull(specs);
        assertEquals(3, specs.size()); // 1 sleeper + 1 nugget (step 0) + 1 nugget (step 1)
        assertTrue(specs.get(1).ingredient().test(new ItemStack(Items.IRON_NUGGET)));
        assertTrue(specs.get(1).ingredient().test(new ItemStack(Items.GOLD_NUGGET)));

        assertTrue(handler.hasDeterministicPrimaryOutput(track));
        assertFalse(handler.hasRandomizedOutputs(track));
        assertTrue(handler.supportsDeterministicProjection(track));
        assertNull(handler.terminalMode(track));
        assertEquals(Items.RAIL, handler.getResultItem(track, RegistryAccess.EMPTY).getItem());

        // Cancel after Step 1: returns half-built incomplete_track (Step=1) + ONLY the 1 unexecuted nugget!
        ItemStack halfTrack = new ItemStack(Items.POWERED_RAIL);
        halfTrack.setTag(SequencedAssemblyRecipeSupport.createSequencedAssemblyTag(track.getId(), 1, 3));
        CancellationRecoveryPlan cancelStep1 = SequencedAssemblyBatchDelegate.buildCancellationRecovery(
                1, false,
                halfTrack,
                ItemStack.EMPTY, false,
                ItemStack.EMPTY,
                List.of(ItemStack.EMPTY, ItemStack.EMPTY, new ItemStack(Items.IRON_NUGGET, 1)),
                specs, Map.of(), List.of());
        assertTrue(cancelStep1.inputsConsumed());
        assertEquals(1, cancelStep1.transformedAndByproductReturns().size());
        assertTrue(SequencedAssemblyRecipeSupport.isExpectedTransitionalAtStep(
                cancelStep1.transformedAndByproductReturns().get(0), track, 1));
        assertEquals(1, cancelStep1.unconsumedOriginalInputs().size());
        assertEquals(Items.IRON_NUGGET, cancelStep1.unconsumedOriginalInputs().get(0).getItem());
    }

    // -------------------------------------------------------------------------
    // 4. Generic custom sequence: cutting + keepHeldItem catalyst + durability tool
    //    + sub-step non-exposure + Saw filter & Step 0 guards + anchor bindings
    // -------------------------------------------------------------------------

    @Test
    void customCuttingKeepHeldAndDurabilitySequenceWorksGenericallyWithGuardsAndNoSubStepExposure() {
        SequencedAssemblyRecipe custom = new TestSequencedAssemblyRecipe(
                new ResourceLocation("custompack", "sequenced_assembly/precision_blade"),
                Ingredient.of(Items.IRON_BLOCK),
                new ItemStack(Items.IRON_INGOT),
                3,
                List.of(
                        mockCuttingStep("custom_cut", Items.IRON_INGOT),
                        mockDeployingStep("custom_star", Ingredient.of(Items.NETHER_STAR), true, Items.IRON_INGOT),
                        mockDeployingStep("custom_shears", Ingredient.of(Items.SHEARS), false, Items.IRON_INGOT)),
                List.of(new ProcessingOutput(new ItemStack(Items.DIAMOND_SWORD), 1.0F)));

        SequencedAssemblyRecipeHandler handler = new SequencedAssemblyRecipeHandler(testFluidToken());
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(custom, testFluidToken());
        assertNotNull(analyzed);
        assertEquals(9, analyzed.totalSteps());
        assertEquals(Set.of(AssemblyStepKind.CUTTING, AssemblyStepKind.DEPLOYING), analyzed.requiredKinds());

        List<IngredientSpec> specs = handler.getIngredients(custom);
        assertNotNull(specs);
        assertEquals(3, specs.size());
        // Slot 0: base item (consumed, count=1)
        assertEquals(DemandRole.CONSUMED, specs.get(0).role());
        assertEquals(1, specs.get(0).count());
        // Slot 1: keepHeldItem catalyst (CATALYST, count=1 across all 3 loops!)
        assertEquals(DemandRole.CATALYST, specs.get(1).role());
        assertEquals(1, specs.get(1).count());
        // Slot 2: durability tool (DURABILITY, count=1, unitsPerOperation = loops = 3!)
        assertEquals(DemandRole.DURABILITY, specs.get(2).role());
        assertEquals(1, specs.get(2).count());
        assertEquals(3L, specs.get(2).consumption().unitsPerOperation());

        // Sub-steps MUST NEVER be claimed by SequencedAssemblyRecipeHandler as standalone recipes!
        for (var sequencedStep : custom.getSequence()) {
            assertFalse(handler.canHandle(sequencedStep.getRecipe()),
                    "Sub-step " + sequencedStep.getRecipe().getId() + " must never be exposed as standalone assembly");
        }

        // Anchor compatibility accepts ONLY machines required by this recipe (Saw & Deployer), rejects Press/Spout/Millstone!
        assertTrue(handler.isCompatibleBinding(custom, CreateModIds.ID_SAW + "||block.create.mechanical_saw"));
        assertTrue(handler.isCompatibleBinding(custom, CreateModIds.ID_DEPLOYER + "||block.create.deployer"));
        assertTrue(handler.isCompatibleBinding(custom, CreateModIds.ID_SEQUENCED_ASSEMBLY + "||block.create.deployer"));
        assertFalse(handler.isCompatibleBinding(custom, CreateModIds.ID_PRESS + "||block.create.mechanical_press"));
        assertFalse(handler.isCompatibleBinding(custom, CreateModIds.ID_SPOUT + "||block.create.spout"));
        assertFalse(handler.isCompatibleBinding(custom, CreateModIds.ID_MILLSTONE + "||block.create.millstone"));

        // Dynamic anchor entry matcher accepts all 4 participating Create machines and rejects non-participants
        assertTrue(SequencedAssemblyMachineSupport.isAnchorBindingEntry(
                new BindingStorage.BindingEntry(Level.OVERWORLD.location(), BlockPos.ZERO,
                        CreateModIds.ID_DEPLOYER + "||block.create.deployer", CreateModIds.BLOCK_DEPLOYER.toString(),
                        ItemStack.EMPTY)));
        assertTrue(SequencedAssemblyMachineSupport.isAnchorBindingEntry(
                new BindingStorage.BindingEntry(Level.OVERWORLD.location(), BlockPos.ZERO,
                        CreateModIds.ID_PRESS + "||block.create.mechanical_press", CreateModIds.BLOCK_MECHANICAL_PRESS.toString(),
                        ItemStack.EMPTY)));
        assertTrue(SequencedAssemblyMachineSupport.isAnchorBindingEntry(
                new BindingStorage.BindingEntry(Level.OVERWORLD.location(), BlockPos.ZERO,
                        CreateModIds.ID_SPOUT + "||block.create.spout", CreateModIds.BLOCK_SPOUT.toString(),
                        ItemStack.EMPTY)));
        assertTrue(SequencedAssemblyMachineSupport.isAnchorBindingEntry(
                new BindingStorage.BindingEntry(Level.OVERWORLD.location(), BlockPos.ZERO,
                        CreateModIds.ID_SAW + "||block.create.mechanical_saw", CreateModIds.BLOCK_MECHANICAL_SAW.toString(),
                        ItemStack.EMPTY)));
        assertFalse(SequencedAssemblyMachineSupport.isAnchorBindingEntry(
                new BindingStorage.BindingEntry(Level.OVERWORLD.location(), BlockPos.ZERO,
                        CreateModIds.ID_MILLSTONE + "||block.create.millstone", CreateModIds.BLOCK_MILLSTONE.toString(),
                        ItemStack.EMPTY)));

        // Interference guard #1: Saw filter rejecting transitional item MUST fail with FILTER_CONFLICT!
        ServerLevel mockLevel = mock(ServerLevel.class);
        BlockPos sawPos = new BlockPos(4, 64, 4);
        when(mockLevel.dimension()).thenReturn(Level.OVERWORLD);
        when(mockLevel.isLoaded(sawPos)).thenReturn(true);

        SawBlockEntity saw = mock(SawBlockEntity.class);
        BlockState sawUp = mock(BlockState.class);
        when(sawUp.hasProperty(SawBlock.FACING)).thenReturn(true);
        when(sawUp.getValue(SawBlock.FACING)).thenReturn(Direction.UP);
        when(saw.getBlockPos()).thenReturn(sawPos);
        when(saw.getBlockState()).thenReturn(sawUp);
        when(saw.isRemoved()).thenReturn(false);
        when(saw.getSpeed()).thenReturn(32.0F);
        when(saw.isOverStressed()).thenReturn(false);
        saw.inventory = new ProcessingInventory(s -> {});
        when(mockLevel.getBlockEntity(sawPos)).thenReturn(saw);

        FilteringBehaviour blockingFilter = mock(FilteringBehaviour.class);
        when(blockingFilter.isActive()).thenReturn(true);
        when(blockingFilter.getFilter()).thenReturn(new ItemStack(Items.OAK_PLANKS));
        when(blockingFilter.test(any(ItemStack.class))).thenReturn(false);
        when(saw.getBehaviour(FilteringBehaviour.TYPE)).thenReturn(blockingFilter);

        ProbeOutcome blockedProbe = SequencedAssemblyMachineSupport.probeMachine(
                mockLevel, sawPos, AssemblyStepKind.CUTTING, analyzed, null, true);
        assertEquals(ProbeStatus.FILTER_CONFLICT, blockedProbe.status());

        // Clearing Saw filter -> READY!
        when(blockingFilter.getFilter()).thenReturn(ItemStack.EMPTY);
        ProbeOutcome readyProbe = SequencedAssemblyMachineSupport.probeMachine(
                mockLevel, sawPos, AssemblyStepKind.CUTTING, analyzed, null, true);
        assertEquals(ProbeStatus.READY, readyProbe.status());

        // Interference guard #3: Step 0 collision between two sequences sharing base item & Step 0 machine
        SequencedAssemblyRecipe conflictingEarlier = new TestSequencedAssemblyRecipe(
                new ResourceLocation("otherpack", "sequenced_assembly/earlier_iron_cut"),
                Ingredient.of(Items.IRON_BLOCK),
                new ItemStack(Items.IRON_NUGGET),
                1,
                List.of(mockCuttingStep("earlier_cut", Items.IRON_NUGGET)),
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_TRAPDOOR), 1.0F)));

        ResourceLocation conflict = SequencedAssemblyMachineSupport.findConflictingStepZeroRecipe(
                List.of(conflictingEarlier, custom),
                custom, AssemblyStepKind.CUTTING,
                new ItemStack(Items.IRON_BLOCK), null, null);
        assertEquals(conflictingEarlier.getId(), conflict);

        // If target comes first, there is NO conflict
        ResourceLocation noConflict = SequencedAssemblyMachineSupport.findConflictingStepZeroRecipe(
                List.of(custom, conflictingEarlier),
                custom, AssemblyStepKind.CUTTING,
                new ItemStack(Items.IRON_BLOCK), null, null);
        assertNull(noConflict);
    }

    // -------------------------------------------------------------------------
    // Headless Create 6.0.8 canonical recipe fixtures (avoids unbound AllRecipeTypes RegistryObject)
    // -------------------------------------------------------------------------

    private static final RecipeType<SequencedAssemblyRecipe> TEST_SEQ_TYPE = new RecipeType<>() {
        @Override
        public String toString() {
            return "create:sequenced_assembly";
        }
    };

    static final class TestSequencedAssemblyRecipe extends SequencedAssemblyRecipe {
        TestSequencedAssemblyRecipe(
                ResourceLocation id,
                Ingredient baseIngredient,
                ItemStack transitional,
                int loops,
                List<SequencedRecipe<?>> steps,
                List<ProcessingOutput> outputs) {
            super(id, null);
            this.ingredient = baseIngredient;
            this.transitionalItem = new ProcessingOutput(transitional.copy(), 1.0F);
            this.loops = loops;
            this.sequence.addAll(steps);
            this.resultPool.addAll(outputs);
        }

        @Override
        public RecipeType<?> getType() {
            return TEST_SEQ_TYPE;
        }

        @Override
        public RecipeSerializer<?> getSerializer() {
            return null;
        }
    }

    static SequencedRecipe<DeployerApplicationRecipe> mockDeployingStep(
            String path, Ingredient held, boolean keepHeld, Item transitionalResult) {
        DeployerApplicationRecipe sub = mock(DeployerApplicationRecipe.class);
        when(sub.getId()).thenReturn(new ResourceLocation("create", "seq_step/" + path));
        when(sub.getRequiredHeldItem()).thenReturn(held);
        when(sub.shouldKeepHeldItem()).thenReturn(keepHeld);
        when(sub.getRollableResults()).thenReturn(List.of(new ProcessingOutput(new ItemStack(transitionalResult), 1.0F)));
        return new SequencedRecipe<>(sub);
    }

    static SequencedRecipe<PressingRecipe> mockPressingStep(String path, Item transitionalResult) {
        PressingRecipe sub = mock(PressingRecipe.class);
        when(sub.getId()).thenReturn(new ResourceLocation("create", "seq_step/" + path));
        when(sub.getRollableResults()).thenReturn(List.of(new ProcessingOutput(new ItemStack(transitionalResult), 1.0F)));
        return new SequencedRecipe<>(sub);
    }

    static SequencedRecipe<FillingRecipe> mockFillingStep(
            String path, FluidIngredient fluid, Item transitionalResult) {
        FillingRecipe sub = mock(FillingRecipe.class);
        when(sub.getId()).thenReturn(new ResourceLocation("create", "seq_step/" + path));
        when(sub.getRequiredFluid()).thenReturn(fluid);
        when(sub.getRollableResults()).thenReturn(List.of(new ProcessingOutput(new ItemStack(transitionalResult), 1.0F)));
        return new SequencedRecipe<>(sub);
    }

    static SequencedRecipe<CuttingRecipe> mockCuttingStep(String path, Item transitionalResult) {
        CuttingRecipe sub = mock(CuttingRecipe.class);
        when(sub.getId()).thenReturn(new ResourceLocation("create", "seq_step/" + path));
        when(sub.getRollableResults()).thenReturn(List.of(new ProcessingOutput(new ItemStack(transitionalResult), 1.0F)));
        return new SequencedRecipe<>(sub);
    }

    private static SequencedAssemblyRecipe buildPrecisionMechanismRecipe() {
        return new TestSequencedAssemblyRecipe(
                new ResourceLocation("create", "sequenced_assembly/precision_mechanism"),
                Ingredient.of(Items.GOLD_INGOT),              // forge:plates/gold
                new ItemStack(Items.GOLD_NUGGET),             // create:incomplete_precision_mechanism
                5,
                List.of(
                        mockDeployingStep("pm_0", Ingredient.of(Items.OAK_BUTTON), false, Items.GOLD_NUGGET),
                        mockDeployingStep("pm_1", Ingredient.of(Items.STONE_BUTTON), false, Items.GOLD_NUGGET),
                        mockDeployingStep("pm_2", Ingredient.of(Items.IRON_NUGGET), false, Items.GOLD_NUGGET)),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.COMPARATOR), 120.0F), // create:precision_mechanism
                        new ProcessingOutput(new ItemStack(Items.GOLD_INGOT), 8.0F),   // create:golden_sheet
                        new ProcessingOutput(new ItemStack(Items.ANDESITE), 8.0F),     // create:andesite_alloy
                        new ProcessingOutput(new ItemStack(Items.OAK_BUTTON), 5.0F),   // create:cogwheel
                        new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 3.0F),  // minecraft:gold_nugget
                        new ProcessingOutput(new ItemStack(Items.STICK), 2.0F),        // create:shaft
                        new ProcessingOutput(new ItemStack(Items.RAW_GOLD), 2.0F),     // create:crushed_raw_gold
                        new ProcessingOutput(new ItemStack(Items.IRON_INGOT), 1.0F),   // minecraft:iron_ingot
                        new ProcessingOutput(new ItemStack(Items.CLOCK), 1.0F)));      // minecraft:clock
    }

    private static SequencedAssemblyRecipe buildSturdySheetRecipe() {
        return new TestSequencedAssemblyRecipe(
                new ResourceLocation("create", "sequenced_assembly/sturdy_sheet"),
                Ingredient.of(Items.CRYING_OBSIDIAN),         // forge:dusts/obsidian
                new ItemStack(Items.NETHERITE_SCRAP),         // create:unprocessed_obsidian_sheet
                1,
                List.of(
                        mockFillingStep("ss_0", FluidIngredient.fromFluid(Fluids.LAVA, 500), Items.NETHERITE_SCRAP),
                        mockPressingStep("ss_1", Items.NETHERITE_SCRAP),
                        mockPressingStep("ss_2", Items.NETHERITE_SCRAP)),
                List.of(new ProcessingOutput(new ItemStack(Items.OBSIDIAN), 1.0F)));   // create:sturdy_sheet
    }

    private static SequencedAssemblyRecipe buildTrackRecipe() {
        Ingredient ironOrZinc = Ingredient.of(Items.IRON_NUGGET, Items.GOLD_NUGGET);
        return new TestSequencedAssemblyRecipe(
                new ResourceLocation("create", "sequenced_assembly/track"),
                Ingredient.of(Items.SMOOTH_STONE_SLAB),       // create:sleepers
                new ItemStack(Items.POWERED_RAIL),            // create:incomplete_track
                1,
                List.of(
                        mockDeployingStep("tr_0", ironOrZinc, false, Items.POWERED_RAIL),
                        mockDeployingStep("tr_1", ironOrZinc, false, Items.POWERED_RAIL),
                        mockPressingStep("tr_2", Items.POWERED_RAIL)),
                List.of(new ProcessingOutput(new ItemStack(Items.RAIL), 1.0F)));       // create:track
    }
}
