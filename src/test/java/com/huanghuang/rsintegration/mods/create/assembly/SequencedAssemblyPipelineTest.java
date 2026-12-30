package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyBatchDelegate.CancellationRecoveryPlan;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.MachineAddress;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeOutcome;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeStatus;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.simibubi.create.content.fluids.spout.FillingBySpout;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.belt.behaviour.BeltProcessingBehaviour;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlock;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingInventory;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import com.simibubi.create.content.processing.sequenced.SequencedRecipe;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.Containers;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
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

    @AfterEach
    void tearDown() {
        CreateMultiMachineLifecycle.clearAllOnServerStop();
        CreateWorkstationLocks.clearAll();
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
    // 5. Wave 2 真实 prepare() + startPreparedOperation()：
    //    覆盖 precision_mechanism / sturdy_sheet / track 进入加工阶段、
    //    辅助机器领地权限拒绝、多机跨区块保活票据互不覆盖与全量释放
    // -------------------------------------------------------------------------

    @Test
    void realPrepareAndStartSucceedForPrecisionMechanismSturdySheetAndTrackWithMultiChunkTicketsAndProtection() {
        ResourceLocation overworldId = Level.OVERWORLD.location();
        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getGameTime()).thenReturn(100L);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);
        when(level.getBlockState(any(BlockPos.class))).thenReturn(Blocks.AIR.defaultBlockState());
        when(server.getLevel(Level.OVERWORLD)).thenReturn(level);

        // 将 3 类真实机器放在不同区块，验证多机跨区块票据互不覆盖：
        // Deployer @ (2, 66, 2) [chunk 0,0], Press @ (34, 66, 2) [chunk 2,0], Spout @ (66, 66, 2) [chunk 4,0]
        BlockPos deployerPos = new BlockPos(2, 66, 2);
        BlockPos pressPos = new BlockPos(34, 66, 2);
        BlockPos spoutPos = new BlockPos(66, 66, 2);

        DeployerBlockEntity deployer = mockReadyDeployer(level, deployerPos);
        MechanicalPressBlockEntity press = mockReadyPress(level, pressPos);
        SpoutBlockEntity spout = mockReadySpout(level, spoutPos);

        SequencedAssemblyRecipe precision = buildPrecisionMechanismRecipe();
        SequencedAssemblyRecipe sturdy = buildSturdySheetRecipe();
        SequencedAssemblyRecipe track = buildTrackRecipe();

        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(precision)).when(manager).byKey(precision.getId());
        doReturn(Optional.of(sturdy)).when(manager).byKey(sturdy.getId());
        doReturn(Optional.of(track)).when(manager).byKey(track.getId());
        when(level.getRecipeManager()).thenReturn(manager);

        ServerPlayer player = mock(ServerPlayer.class);
        UUID ownerId = UUID.randomUUID();
        when(player.getUUID()).thenReturn(ownerId);
        when(player.hasDisconnected()).thenReturn(false);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);

        CraftStorageEndpoint fluidCapableEndpoint = mock(CraftStorageEndpoint.class);
        StorageSession fluidSession = mock(StorageSession.class);
        when(fluidSession.supports(StorageCapability.FLUID_STORAGE)).thenReturn(true);
        when(fluidCapableEndpoint.session()).thenReturn(fluidSession);

        try (MockedStatic<AltarBindingRegistry> bindings = mockStatic(AltarBindingRegistry.class);
             MockedStatic<ProtectionChecker> protection = mockStatic(ProtectionChecker.class);
             MockedStatic<BeltProcessingBehaviour> beltCheck = mockStatic(BeltProcessingBehaviour.class);
             MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class);
             MockedStatic<FillingBySpout> filling = mockStatic(FillingBySpout.class)) {
            protection.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);
            beltCheck.when(() -> BeltProcessingBehaviour.isBlocked(any(), any())).thenReturn(false);
            tickets.when(() -> ForcedChunkTicketManager.retain(any(), any())).thenReturn(true);
            tickets.when(() -> ForcedChunkTicketManager.release(any(), any())).thenReturn(true);
            filling.when(() -> FillingBySpout.canItemBeFilled(any(), any())).thenReturn(true);
            filling.when(() -> FillingBySpout.getRequiredAmountForItem(any(), any(), any())).thenReturn(500);

            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForType(eq(player), any()))
                    .thenAnswer(inv -> {
                        var mt = (ModType) inv.getArgument(1);
                        if (mt == null) return List.of();
                        return switch (mt.id()) {
                            case CreateModIds.ID_DEPLOYER -> List.of(
                                    new AltarBindingRegistry.BoundMachine(overworldId, deployerPos, mt,
                                            CreateModIds.ID_DEPLOYER + "||block.create.deployer"));
                            case CreateModIds.ID_PRESS -> List.of(
                                    new AltarBindingRegistry.BoundMachine(overworldId, pressPos, mt,
                                            CreateModIds.ID_PRESS + "||block.create.mechanical_press"));
                            case CreateModIds.ID_SPOUT -> List.of(
                                    new AltarBindingRegistry.BoundMachine(overworldId, spoutPos, mt,
                                            CreateModIds.ID_SPOUT + "||block.create.spout"));
                            case CreateModIds.ID_SEQUENCED_ASSEMBLY -> List.of(
                                    new AltarBindingRegistry.BoundMachine(overworldId, deployerPos, mt,
                                            CreateModIds.ID_DEPLOYER + "||block.create.deployer"),
                                    new AltarBindingRegistry.BoundMachine(overworldId, pressPos, mt,
                                            CreateModIds.ID_PRESS + "||block.create.mechanical_press"),
                                    new AltarBindingRegistry.BoundMachine(overworldId, spoutPos, mt,
                                            CreateModIds.ID_SPOUT + "||block.create.spout"));
                            default -> List.of();
                        };
                    });

            // A) 辅助机器（Press）位于他人领地 -> track 真实 prepare() 必须 FATAL 拒绝且不留任何锁！
            CreateMultiMachineLifecycle.InteractionPolicy denyPress =
                    (p, l, target) -> !target.equals(pressPos) && !target.equals(pressPos.below(2));
            SequencedAssemblyBatchDelegate deniedTrack = new SequencedAssemblyBatchDelegate(denyPress, testFluidToken());
            deniedTrack.setStorageEndpoint(fluidCapableEndpoint);
            PreparationResult deniedResult = deniedTrack.prepare(player, track.getId(), overworldId, deployerPos);
            assertEquals(PreparationState.FATAL, deniedResult.state(), "无辅助压机领地权限必须 FATAL 拒绝");
            assertFalse(CreateWorkstationLocks.isLocked(overworldId, deployerPos), "准备失败不得遗留任何锁");
            assertFalse(CreateWorkstationLocks.isLocked(overworldId, pressPos));

            // B) 权限通过 -> precision_mechanism（5 轮 15 步）真实 prepare() + startPreparedOperation() 进入加工！
            CreateMultiMachineLifecycle.InteractionPolicy allowAll = (p, l, target) -> true;
            SequencedAssemblyBatchDelegate precisionDelegate =
                    new SequencedAssemblyBatchDelegate(allowAll, testFluidToken());
            precisionDelegate.setStorageEndpoint(fluidCapableEndpoint);
            PreparationResult precisionPrep = precisionDelegate.prepare(player, precision.getId(), overworldId, deployerPos);
            assertEquals(PreparationState.READY, precisionPrep.state(), precisionPrep.detail());
            assertTrue(precisionDelegate.startPreparedOperation(
                    player,
                    List.of(
                            new ItemStack(Items.GOLD_INGOT, 1),
                            new ItemStack(Items.OAK_BUTTON, 5),
                            new ItemStack(Items.STONE_BUTTON, 5),
                            new ItemStack(Items.IRON_NUGGET, 5)),
                    mock(ExtractionLedger.class)));
            assertEquals(1, precisionDelegate.pipelineLifecycleForTest().retainedChunkCount());
            precisionDelegate.cleanup(player);
            assertEquals(0, precisionDelegate.pipelineLifecycleForTest().retainedChunkCount());
            assertFalse(CreateWorkstationLocks.isLocked(overworldId, deployerPos));

            // 清空机械手和置物台供下一配方复用
            clearMockDeployerAndDepot(level, deployerPos);

            // C) track（Deployer chunk 0 + Press chunk 2）：真实 prepare() + startPreparedOperation()
            //    同时保活 2 个不同区块，互不覆盖，cleanup 后全量释放！
            SequencedAssemblyBatchDelegate trackDelegate =
                    new SequencedAssemblyBatchDelegate(allowAll, testFluidToken());
            trackDelegate.setStorageEndpoint(fluidCapableEndpoint);
            PreparationResult trackPrep = trackDelegate.prepare(player, track.getId(), overworldId, deployerPos);
            assertEquals(PreparationState.READY, trackPrep.state(), trackPrep.detail());
            assertTrue(trackDelegate.startPreparedOperation(
                    player,
                    List.of(
                            new ItemStack(Items.SMOOTH_STONE_SLAB, 1),
                            new ItemStack(Items.IRON_NUGGET, 1),
                            new ItemStack(Items.GOLD_NUGGET, 1)),
                    mock(ExtractionLedger.class)));
            assertEquals(2, trackDelegate.pipelineLifecycleForTest().retainedChunkCount(),
                    "机械手与压机分处不同区块，必须同时保活 2 张票据且互不覆盖");
            assertTrue(trackDelegate.pipelineLifecycleForTest().isChunkRetained(level, deployerPos));
            assertTrue(trackDelegate.pipelineLifecycleForTest().isChunkRetained(level, pressPos));
            trackDelegate.cleanup(player);
            assertEquals(0, trackDelegate.pipelineLifecycleForTest().retainedChunkCount());
            assertFalse(CreateWorkstationLocks.isLocked(overworldId, pressPos));

            // D) sturdy_sheet（Spout chunk 4 + Press chunk 2，含 500 mB 岩浆注液）：
            //    真实 prepare() + startPreparedOperation() 同时保活 2 个区块并注入 500 mB 岩浆！
            SequencedAssemblyBatchDelegate sturdyDelegate =
                    new SequencedAssemblyBatchDelegate(allowAll, testFluidToken());
            sturdyDelegate.setStorageEndpoint(fluidCapableEndpoint);
            PreparationResult sturdyPrep = sturdyDelegate.prepare(player, sturdy.getId(), overworldId, spoutPos);
            assertEquals(PreparationState.READY, sturdyPrep.state(), sturdyPrep.detail());
            ItemStack lava500 = FluidTokenItem.token(testFluidToken(), new FluidStack(Fluids.LAVA, 500));
            assertTrue(sturdyDelegate.startPreparedOperation(
                    player,
                    List.of(new ItemStack(Items.CRYING_OBSIDIAN, 1), lava500),
                    mock(ExtractionLedger.class)));
            assertEquals(2, sturdyDelegate.pipelineLifecycleForTest().retainedChunkCount(),
                    "注液器与压机分处不同区块，必须同时保活 2 张票据");
            assertTrue(sturdyDelegate.pipelineLifecycleForTest().isChunkRetained(level, spoutPos));
            assertTrue(sturdyDelegate.pipelineLifecycleForTest().isChunkRetained(level, pressPos));
            sturdyDelegate.cleanup(player);
            assertEquals(0, sturdyDelegate.pipelineLifecycleForTest().retainedChunkCount());
            assertFalse(CreateWorkstationLocks.isLocked(overworldId, spoutPos));
            assertFalse(CreateWorkstationLocks.isLocked(overworldId, pressPos));
        }
    }

    // -------------------------------------------------------------------------
    // 6. Wave 2 P1-2 & P2-8: player == null（玩家离线）中途取消返还半成品 NBT 与受损工具绝不丢失
    // -------------------------------------------------------------------------

    @Test
    void offlineNullPlayerMidwayCancelReturnsHalfBuiltNbtItemAndWornToolSafely() {
        ServerLevel level = mock(ServerLevel.class);
        BlockPos anchorPos = new BlockPos(5, 65, 5);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.isLoaded(anchorPos)).thenReturn(true);

        UUID ownerId = UUID.randomUUID();
        MinecraftServer server = mock(MinecraftServer.class);
        PlayerList playerList = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(playerList);
        when(playerList.getPlayer(ownerId)).thenReturn(null); // 玩家已离线

        SequencedAssemblyRecipe custom = new TestSequencedAssemblyRecipe(
                new ResourceLocation("custompack", "sequenced_assembly/offline_recovery_blade"),
                Ingredient.of(Items.IRON_BLOCK),
                new ItemStack(Items.IRON_INGOT),
                3,
                List.of(
                        mockDeployingStep("off_shears", Ingredient.of(Items.SHEARS), false, Items.IRON_INGOT),
                        mockPressingStep("off_press", Items.IRON_INGOT)),
                List.of(new ProcessingOutput(new ItemStack(Items.DIAMOND_SWORD), 1.0F)));
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(custom, testFluidToken());
        assertNotNull(analyzed);

        // 半成品带真实 Step=3 NBT，剪刀已磨损 2 点耐久
        ItemStack halfBuilt = new ItemStack(Items.IRON_INGOT, 1);
        halfBuilt.setTag(SequencedAssemblyRecipeSupport.createSequencedAssemblyTag(custom.getId(), 3, 6));
        ItemStack wornShears = new ItemStack(Items.SHEARS, 1);
        wornShears.setDamageValue(2);

        // 模拟原存储已满（拒收）+ 玩家离线 -> 必须安全在机器坐标掉落而非静默吞物！
        CraftStorageEndpoint fullEndpoint = mock(CraftStorageEndpoint.class);
        when(fullEndpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack st = inv.getArgument(0);
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, st, st.copy());
        });

        SequencedAssemblyBatchDelegate delegate = new SequencedAssemblyBatchDelegate(null, testFluidToken());
        delegate.setStorageEndpoint(fullEndpoint);
        delegate.seedMidwayStateForTest(level, anchorPos, server, ownerId, custom, analyzed, 3, halfBuilt, wornShears);

        List<ItemStack> droppedStacks = new ArrayList<>();
        try (MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            containers.when(() -> Containers.dropItemStack(
                            eq(level), anyDouble(), anyDouble(), anyDouble(), any(ItemStack.class)))
                    .thenAnswer(inv -> {
                        droppedStacks.add(((ItemStack) inv.getArgument(4)).copy());
                        return null;
                    });

            // 模拟 CraftNodeRuntime.cleanupFailure() 传入 player == null
            delegate.clearMachineState(null, null);
        }

        // 必须安全退还带精确 Step=3 NBT 的半成品 + 磨损 2 点耐久的剪刀，绝不静默丢弃！
        assertEquals(2, droppedStacks.size(), "离线且存储满时半成品与受损工具都必须安全掉落，绝不静默吞物");
        assertTrue(droppedStacks.stream().anyMatch(
                s -> SequencedAssemblyRecipeSupport.isExpectedTransitionalAtStep(s, custom, 3)),
                "半成品必须保留完整 SequencedAssembly Step=3 NBT");
        assertTrue(droppedStacks.stream().anyMatch(
                s -> s.getItem() == Items.SHEARS && s.getDamageValue() == 2),
                "受损耐久工具必须完整归还");
    }

    // -------------------------------------------------------------------------
    // 7. Wave 3 实机 GameTest 回归：空手机械手对着空置物台自动空拍（EXPANDING/RETRACTING）
    //    不再导致 precision_mechanism prepare() 假性 BUSY 超时，并等回到 WAITING 后真实投料
    // -------------------------------------------------------------------------

    @Test
    void idleEmptyHandDeployerDryCyclingStillPreparesAndDispatchesStepZeroOnceWaiting() {
        ResourceLocation overworldId = Level.OVERWORLD.location();
        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getGameTime()).thenReturn(200L);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);
        when(level.getBlockState(any(BlockPos.class))).thenReturn(Blocks.AIR.defaultBlockState());
        when(server.getLevel(Level.OVERWORLD)).thenReturn(level);

        BlockPos deployerPos = new BlockPos(4, 66, 4);
        AtomicReference<String> deployerState = new AtomicReference<>("EXPANDING");
        DeployerBlockEntity deployer = mockReadyDeployer(level, deployerPos);
        doAnswer(i -> {
            CompoundTag tag = i.getArgument(0);
            tag.putString("Mode", "USE");
            tag.putString("State", deployerState.get());
            tag.putInt("Timer", 500);
            tag.putBoolean("Powered", false);
            return null;
        }).when(deployer).write(any(CompoundTag.class), anyBoolean());

        SequencedAssemblyRecipe precision = buildPrecisionMechanismRecipe();
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(precision)).when(manager).byKey(precision.getId());
        when(level.getRecipeManager()).thenReturn(manager);

        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.hasDisconnected()).thenReturn(false);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);

        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        try (MockedStatic<AltarBindingRegistry> bindings = mockStatic(AltarBindingRegistry.class);
             MockedStatic<ProtectionChecker> protection = mockStatic(ProtectionChecker.class);
             MockedStatic<BeltProcessingBehaviour> beltCheck = mockStatic(BeltProcessingBehaviour.class);
             MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            protection.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);
            beltCheck.when(() -> BeltProcessingBehaviour.isBlocked(any(), any())).thenReturn(false);
            tickets.when(() -> ForcedChunkTicketManager.retain(any(), any())).thenReturn(true);
            tickets.when(() -> ForcedChunkTicketManager.release(any(), any())).thenReturn(true);
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForType(eq(player), any()))
                    .thenAnswer(inv -> {
                        var mt = (ModType) inv.getArgument(1);
                        if (mt == null) return List.of();
                        return List.of(new AltarBindingRegistry.BoundMachine(
                                overworldId, deployerPos, mt, CreateModIds.ID_DEPLOYER + "||block.create.deployer"));
                    });

            SequencedAssemblyBatchDelegate delegate =
                    new SequencedAssemblyBatchDelegate((p, l, pos) -> true, testFluidToken());
            delegate.setStorageEndpoint(endpoint);

            // 机械手空手对着空 Depot 处于 EXPANDING 空拍中 -> prepare() 必须 READY，绝不假性 BUSY！
            PreparationResult prep = delegate.prepare(player, precision.getId(), overworldId, deployerPos);
            assertEquals(PreparationState.READY, prep.state(), prep.detail());

            // 启动时仍处 EXPANDING -> 等待收手（WAIT_IDLE），绝不提前写入主手/置物台，也不失败！
            assertTrue(delegate.startPreparedOperation(
                    player,
                    List.of(
                            new ItemStack(Items.GOLD_INGOT, 1),
                            new ItemStack(Items.OAK_BUTTON, 5),
                            new ItemStack(Items.STONE_BUTTON, 5),
                            new ItemStack(Items.IRON_NUGGET, 5)),
                    mock(ExtractionLedger.class)));
            DepotBlockEntity depotBe = (DepotBlockEntity) level.getBlockEntity(deployerPos.below(2));
            assertTrue(depotBe.getBehaviour(DepotBehaviour.TYPE).isEmpty(), "空拍期间不得提前塞入置物台");

            // 仍在 RETRACTING -> 继续耐心等待
            deployerState.set("RETRACTING");
            assertFalse(delegate.isProcessingFinished(level, deployer));
            assertTrue(depotBe.getBehaviour(DepotBehaviour.TYPE).isEmpty());

            // 回到 WAITING -> 立即正式派发 Step 0（写入齿轮主手 + 金板到置物台）！
            deployerState.set("WAITING");
            assertFalse(delegate.isProcessingFinished(level, deployer));
            assertFalse(depotBe.getBehaviour(DepotBehaviour.TYPE).isEmpty(), "回到 WAITING 后必须自动真实投料");
            assertEquals(Items.GOLD_INGOT, depotBe.getBehaviour(DepotBehaviour.TYPE).getHeldItemStack().getItem());

            delegate.cleanup(player);
        }
    }

    // -------------------------------------------------------------------------
    // 物理机器夹具辅助（真实 prepare/start 测试用）
    // -------------------------------------------------------------------------

    private static DeployerBlockEntity mockReadyDeployer(ServerLevel level, BlockPos pos) {
        DeployerBlockEntity deployer = mock(DeployerBlockEntity.class);
        BlockState downState = mock(BlockState.class);
        when(downState.hasProperty(DirectionalKineticBlock.FACING)).thenReturn(true);
        when(downState.getValue(DirectionalKineticBlock.FACING)).thenReturn(Direction.DOWN);
        when(deployer.getBlockPos()).thenReturn(pos);
        when(deployer.getBlockState()).thenReturn(downState);
        when(deployer.isRemoved()).thenReturn(false);
        when(deployer.getSpeed()).thenReturn(64.0F);
        when(deployer.isOverStressed()).thenReturn(false);
        when(deployer.getPlayer()).thenReturn(allocateStubFakePlayer());

        AtomicReference<ItemStack> held = new AtomicReference<>(ItemStack.EMPTY);
        DeployerItemHandler handler = mock(DeployerItemHandler.class);
        when(handler.getSlots()).thenReturn(1);
        when(handler.getHeld()).thenAnswer(i -> held.get());
        doAnswer(i -> {
            held.set(((ItemStack) i.getArgument(0)).copy());
            return null;
        }).when(handler).set(any(ItemStack.class));
        when(deployer.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                .thenAnswer(i -> LazyOptional.of(() -> handler));
        doAnswer(i -> {
            CompoundTag tag = i.getArgument(0);
            tag.putString("Mode", "USE");
            tag.putString("State", "WAITING");
            tag.putInt("Timer", 0);
            tag.putBoolean("Powered", false);
            return null;
        }).when(deployer).write(any(CompoundTag.class), anyBoolean());
        DeployerApplicationRecipe matchRecipe = mock(DeployerApplicationRecipe.class);
        doReturn(matchRecipe).when(deployer).getRecipe(any(ItemStack.class));

        when(level.getBlockEntity(pos)).thenReturn(deployer);
        attachEmptyDepotBelow(level, pos);
        return deployer;
    }

    private static void clearMockDeployerAndDepot(ServerLevel level, BlockPos deployerPos) {
        DeployerBlockEntity deployer = (DeployerBlockEntity) level.getBlockEntity(deployerPos);
        if (deployer != null) {
            DeployerItemHandler h = SequencedAssemblyMachineSupport.resolveDeployerHandler(deployer);
            if (h != null) h.set(ItemStack.EMPTY);
        }
        DepotBlockEntity depot = (DepotBlockEntity) level.getBlockEntity(deployerPos.below(2));
        if (depot != null) {
            DepotBehaviour b = depot.getBehaviour(DepotBehaviour.TYPE);
            if (b != null) b.removeHeldItem();
        }
    }

    private static MechanicalPressBlockEntity mockReadyPress(ServerLevel level, BlockPos pos) {
        MechanicalPressBlockEntity press = mock(MechanicalPressBlockEntity.class);
        PressingBehaviour pb = mock(PressingBehaviour.class);
        pb.running = false;
        when(press.getBlockPos()).thenReturn(pos);
        when(press.isRemoved()).thenReturn(false);
        when(press.getSpeed()).thenReturn(64.0F);
        when(press.isOverStressed()).thenReturn(false);
        when(press.getPressingBehaviour()).thenReturn(pb);
        when(level.getBlockEntity(pos)).thenReturn(press);
        attachEmptyDepotBelow(level, pos);
        return press;
    }

    private static SpoutBlockEntity mockReadySpout(ServerLevel level, BlockPos pos) {
        SpoutBlockEntity spout = mock(SpoutBlockEntity.class);
        SmartFluidTankBehaviour tankBehaviour = mock(SmartFluidTankBehaviour.class);
        SmartFluidTank tank = new SmartFluidTank(1000, f -> {});
        when(tankBehaviour.getPrimaryHandler()).thenReturn(tank);
        when(spout.getBlockPos()).thenReturn(pos);
        when(spout.isRemoved()).thenReturn(false);
        when(spout.getBehaviour(SmartFluidTankBehaviour.TYPE)).thenReturn(tankBehaviour);
        spout.processingTicks = -1;
        when(level.getBlockEntity(pos)).thenReturn(spout);
        attachEmptyDepotBelow(level, pos);
        return spout;
    }

    private static void attachEmptyDepotBelow(ServerLevel level, BlockPos machinePos) {
        BlockPos depotPos = machinePos.below(2);
        DepotBlockEntity depotBe = mock(DepotBlockEntity.class);
        DepotBehaviour depot = mock(DepotBehaviour.class);
        AtomicReference<ItemStack> held = new AtomicReference<>(ItemStack.EMPTY);
        when(depotBe.getBlockPos()).thenReturn(depotPos);
        when(depotBe.isRemoved()).thenReturn(false);
        when(depotBe.getBehaviour(DepotBehaviour.TYPE)).thenReturn(depot);
        when(depot.isEmpty()).thenAnswer(i -> held.get().isEmpty());
        when(depot.getHeldItemStack()).thenAnswer(i -> held.get());
        doAnswer(i -> {
            var transported = (TransportedItemStack) i.getArgument(0);
            held.set(transported.stack.copy());
            return null;
        }).when(depot).setCenteredHeldItem(any());
        doAnswer(i -> {
            held.set(ItemStack.EMPTY);
            return null;
        }).when(depot).removeHeldItem();
        ItemStackHandler inv = new ItemStackHandler(1);
        when(depotBe.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                .thenAnswer(i -> LazyOptional.of(() -> inv));
        when(level.getBlockEntity(depotPos)).thenReturn(depotBe);
    }

    private static DeployerFakePlayer allocateStubFakePlayer() {
        try {
            var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
            return (DeployerFakePlayer) unsafe.allocateInstance(DeployerFakePlayer.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to allocate DeployerFakePlayer stub", e);
        }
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
