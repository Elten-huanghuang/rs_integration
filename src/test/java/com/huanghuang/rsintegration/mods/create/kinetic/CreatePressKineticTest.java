package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.simibubi.create.content.kinetics.belt.BeltBlock;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.BeltSlope;
import com.simibubi.create.content.kinetics.belt.transport.BeltInventory;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests Create 6.0.8 single-item Mechanical Press ({@code create:pressing}):
 * Depot vs Basin separation, open/stopped/non-horizontal/non-empty belt rejection before
 * material deduction, workstation locking, centered Depot placement, forbidding mid-cycle
 * slot 0 extraction, double-clearing slot 0 + slots 1..8, SequencedAssembly preemption check,
 * and pre-/post-tick-120 cancel rollback.
 */
class CreatePressKineticTest extends BootstrapTest {
    private MockedStatic<ModList> modListMock;

    @BeforeEach
    void setUp() {
        modListMock = mockStatic(ModList.class);
        modListMock.when(ModList::get).thenReturn(mock(ModList.class));
    }

    @AfterEach
    void tearDown() {
        if (modListMock != null) {
            modListMock.close();
            modListMock = null;
        }
        CreateMultiMachineLifecycle.clearAllOnServerStop();
        CreateWorkstationLocks.clearAll();
    }

    private static PressingRecipe mockPressingRecipe(
            ResourceLocation id, ItemStack input, List<ProcessingOutput> outputs) {
        PressingRecipe recipe = mock(PressingRecipe.class);
        NonNullList<Ingredient> ingredients = NonNullList.create();
        ingredients.add(Ingredient.of(input));
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(ingredients);
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
        when(recipe.getRollableResults()).thenReturn(outputs);
        when(recipe.getFluidResults()).thenReturn(NonNullList.create());
        when(recipe.matches(any(), any())).thenAnswer(inv -> {
            var wrapper = inv.getArgument(0, RecipeWrapper.class);
            return wrapper != null && ItemStack.isSameItem(wrapper.getItem(0), input);
        });
        return recipe;
    }

    @Test
    void stateRuleDistinguishesDepotFromBasinAndRejectsInvalidBelts() {
        BlockPos pressPos = new BlockPos(0, 66, 0);
        BlockPos gapPos = pressPos.below(1);
        BlockPos basePos = pressPos.below(2);

        PressingRecipe ironSheet = mockPressingRecipe(
                new ResourceLocation("create", "pressing/iron_ingot"),
                new ItemStack(Items.IRON_INGOT),
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_NUGGET), 1.0F)));

        Level level = mock(Level.class);
        when(level.isLoaded(any())).thenReturn(true);
        when(level.getBlockState(gapPos)).thenReturn(Blocks.AIR.defaultBlockState());
        when(level.getBlockState(basePos)).thenReturn(Blocks.STONE.defaultBlockState());

        MechanicalPressBlockEntity press = mock(MechanicalPressBlockEntity.class);
        when(press.getLevel()).thenReturn(level);
        when(press.getBlockPos()).thenReturn(pressPos);
        when(press.isRemoved()).thenReturn(false);

        // 1) Basin below -> MUST NOT match pressing! Binding validator still permits binding press+basin.
        BasinBlockEntity basin = mock(BasinBlockEntity.class);
        when(level.getBlockEntity(basePos)).thenReturn(basin);
        assertFalse(CreatePressSupport.acceptsPressingRecipe(press, ironSheet));
        assertNull(CreatePressSupport.validatePressBinding(level, pressPos));
        var basinInspect = CreatePressSupport.inspectPressBase(level, pressPos);
        assertEquals(CreatePressSupport.BaseStatus.BASIN, basinInspect.status());

        // 2) Depot below -> MUST match pressing!
        DepotBlockEntity depot = mock(DepotBlockEntity.class);
        DepotBehaviour depotBehaviour = mock(DepotBehaviour.class);
        when(depot.getBehaviour(DepotBehaviour.TYPE)).thenReturn(depotBehaviour);
        when(level.getBlockEntity(basePos)).thenReturn(depot);
        assertTrue(CreatePressSupport.acceptsPressingRecipe(press, ironSheet));
        assertNull(CreatePressSupport.validatePressBinding(level, pressPos));

        // 3) Conveyor belt below -> all unsafe belt layouts rejected with actionable Depot prompts!
        assertEquals(CreatePressSupport.BaseStatus.BELT_NOT_HORIZONTAL,
                CreatePressSupport.classifyBeltRejection(BeltSlope.UPWARD, 32f, false, false, true, 2));
        assertEquals(CreatePressSupport.BaseStatus.BELT_NOT_HORIZONTAL,
                CreatePressSupport.classifyBeltRejection(BeltSlope.DOWNWARD, 32f, false, false, true, 2));
        assertEquals(CreatePressSupport.BaseStatus.BELT_NOT_HORIZONTAL,
                CreatePressSupport.classifyBeltRejection(BeltSlope.VERTICAL, 32f, false, false, true, 2));
        assertEquals(CreatePressSupport.BaseStatus.BELT_NOT_HORIZONTAL,
                CreatePressSupport.classifyBeltRejection(BeltSlope.SIDEWAYS, 32f, false, false, true, 2));
        assertEquals(CreatePressSupport.BaseStatus.BELT_STOPPED,
                CreatePressSupport.classifyBeltRejection(BeltSlope.HORIZONTAL, 0f, false, false, true, 2));
        assertEquals(CreatePressSupport.BaseStatus.BELT_STOPPED,
                CreatePressSupport.classifyBeltRejection(BeltSlope.HORIZONTAL, 32f, true, false, true, 2));
        assertEquals(CreatePressSupport.BaseStatus.BELT_NOT_EMPTY,
                CreatePressSupport.classifyBeltRejection(BeltSlope.HORIZONTAL, 32f, false, false, false, 2));
        assertEquals(CreatePressSupport.BaseStatus.BELT_OPEN,
                CreatePressSupport.classifyBeltRejection(BeltSlope.HORIZONTAL, 32f, false, false, true, 3));
        assertEquals(CreatePressSupport.BaseStatus.BLOCKED_OR_FUNNEL,
                CreatePressSupport.classifyBeltRejection(BeltSlope.HORIZONTAL, 32f, false, true, true, 2));

        BeltBlockEntity belt = mock(BeltBlockEntity.class);
        BeltInventory beltInv = mock(BeltInventory.class);
        when(beltInv.getTransportedItems()).thenReturn(List.of());
        when(belt.getControllerBE()).thenReturn(belt);
        when(belt.getInventory()).thenReturn(beltInv);
        when(belt.getSpeed()).thenReturn(32.0F);
        when(belt.isOverStressed()).thenReturn(false);
        belt.beltLength = 4;
        BlockState beltState = mock(BlockState.class);
        when(beltState.hasProperty(BeltBlock.SLOPE)).thenReturn(true);
        when(beltState.getValue(BeltBlock.SLOPE)).thenReturn(BeltSlope.HORIZONTAL);
        when(level.getBlockState(basePos)).thenReturn(beltState);
        when(level.getBlockEntity(basePos)).thenReturn(belt);

        assertFalse(CreatePressSupport.acceptsPressingRecipe(press, ironSheet));
        Component beltError = CreatePressSupport.validatePressBinding(level, pressPos);
        assertNotNull(beltError);
        assertTrue(beltError.toString().contains("rsi.create.error.press_belt_open"));
    }

    @Test
    void sequencedAssemblyPreemptionAndConflictAreDetected() {
        ResourceLocation target = new ResourceLocation("create", "pressing/gold_ingot");
        ResourceLocation other = new ResourceLocation("create", "pressing/other");

        assertEquals(CreatePressSupport.PressRecipeCheck.PREEMPTED_BY_SEQUENCED_ASSEMBLY,
                CreatePressSupport.evaluateSelectionResult(true, target, target));
        assertEquals(CreatePressSupport.PressRecipeCheck.CONFLICT_OTHER_PRESSING,
                CreatePressSupport.evaluateSelectionResult(false, other, target));
        assertEquals(CreatePressSupport.PressRecipeCheck.MATCHED,
                CreatePressSupport.evaluateSelectionResult(false, target, target));
        assertEquals(CreatePressSupport.PressRecipeCheck.NO_MATCH,
                CreatePressSupport.evaluateSelectionResult(false, null, target));
    }

    @Test
    void delegateLocksDepotPlacesCenteredWaitsForRetractionDoubleClearsAndHandlesRollback() {
        BlockPos pressPos = new BlockPos(4, 66, 4);
        BlockPos gapPos = pressPos.below(1);
        BlockPos depotPos = pressPos.below(2);
        ResourceLocation recipeId = new ResourceLocation("create", "pressing/iron_ingot");
        PressingRecipe ironPress = mockPressingRecipe(
                recipeId,
                new ItemStack(Items.IRON_INGOT),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.IRON_NUGGET, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.5F)));

        // Simulated 9-slot Depot (slot 0 = heldItem, slots 1..8 = processingOutputBuffer)
        ItemStackHandler depotSlots = new ItemStackHandler(9);
        AtomicReference<TransportedItemStack> placedCentered = new AtomicReference<>();

        DepotBehaviour depotBehaviour = mock(DepotBehaviour.class);
        when(depotBehaviour.isEmpty()).thenAnswer(inv -> {
            for (int i = 0; i < depotSlots.getSlots(); i++) {
                if (!depotSlots.getStackInSlot(i).isEmpty()) return false;
            }
            return true;
        });
        when(depotBehaviour.getHeldItemStack()).thenAnswer(inv -> depotSlots.getStackInSlot(0));
        doAnswer(inv -> {
            TransportedItemStack tis = inv.getArgument(0);
            placedCentered.set(tis);
            depotSlots.setStackInSlot(0, tis.stack.copy());
            return null;
        }).when(depotBehaviour).setCenteredHeldItem(any(TransportedItemStack.class));
        doAnswer(inv -> {
            depotSlots.setStackInSlot(0, ItemStack.EMPTY);
            return null;
        }).when(depotBehaviour).removeHeldItem();

        DepotBlockEntity depot = mock(DepotBlockEntity.class);
        when(depot.getBlockPos()).thenReturn(depotPos);
        when(depot.isRemoved()).thenReturn(false);
        when(depot.getBehaviour(DepotBehaviour.TYPE)).thenReturn(depotBehaviour);
        when(depot.getCapability(ForgeCapabilities.ITEM_HANDLER, null))
                .thenAnswer(inv -> LazyOptional.of(() -> depotSlots));

        PressingBehaviour pb = mock(PressingBehaviour.class);
        pb.running = false;
        pb.finished = false;
        pb.runningTicks = 0;

        MechanicalPressBlockEntity press = mock(MechanicalPressBlockEntity.class);
        when(press.getBlockPos()).thenReturn(pressPos);
        when(press.isRemoved()).thenReturn(false);
        when(press.getSpeed()).thenReturn(64.0F);
        when(press.isOverStressed()).thenReturn(false);
        when(press.getPressingBehaviour()).thenReturn(pb);

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        RecipeManager manager = mock(RecipeManager.class);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        ResourceKey<Level> overworld = Level.OVERWORLD;

        when(level.dimension()).thenReturn(overworld);
        when(level.isLoaded(any())).thenReturn(true);
        when(level.hasChunkAt(any())).thenReturn(true);
        when(level.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());
        when(level.getBlockState(depotPos)).thenReturn(Blocks.STONE.defaultBlockState());
        when(level.getBlockEntity(pressPos)).thenReturn(press);
        when(level.getBlockEntity(depotPos)).thenReturn(depot);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.getGameTime()).thenReturn(300L);
        doReturn(Optional.of(ironPress)).when(manager).byKey(recipeId);
        doReturn(List.of(ironPress)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 1) Cross-family workstation lock contention on depotPos returns RETRY without touching Depot!
        Object externalSpoutLock = new Object();
        assertTrue(CreateWorkstationLocks.tryAcquire(overworld.location(), depotPos, externalSpoutLock));
        CreatePressBatchDelegate contendingDelegate = new CreatePressBatchDelegate();
        contendingDelegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.RETRY,
                contendingDelegate.prepare(player, recipeId, overworld.location(), pressPos).state());
        CreateWorkstationLocks.release(overworld.location(), depotPos, externalSpoutLock);

        // 2) Full happy cycle: centered placement -> hold through tick 120 -> finish -> double clear slot 0 + 1..8.
        CreatePressBatchDelegate delegate = new CreatePressBatchDelegate();
        delegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(player, recipeId, overworld.location(), pressPos).state());
        assertTrue(CreateWorkstationLocks.isLocked(overworld.location(), depotPos));

        assertTrue(delegate.startPreparedOperation(player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
        assertNotNull(placedCentered.get());
        verify(depot).notifyUpdate();

        // Downward stroke (tick 60): WORKING, must NOT extract slot 0!
        pb.running = true;
        pb.runningTicks = 60;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(level).phase());
        assertEquals(MachineCycleProgress.of(60, PressingBehaviour.CYCLE), delegate.monitorCycleProgress());
        assertEquals(Items.IRON_INGOT, depotSlots.getStackInSlot(0).getItem());

        // Settle point (tick 120): primary enters slot 0, secondary enters slot 1 (processingOutputBuffer),
        // head still running -> MUST STILL WAIT until !pb.running!
        pb.runningTicks = 120;
        depotSlots.setStackInSlot(0, new ItemStack(Items.IRON_NUGGET, 1));
        depotSlots.setStackInSlot(1, new ItemStack(Items.FLINT, 1));
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(level).phase());

        // Retract complete: pb.running = false, pb.finished = true -> DONE, double clear slots 0..8!
        pb.running = false;
        pb.finished = true;
        pb.runningTicks = 240;
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(level).phase());

        List<ItemStack> collected = delegate.outputSource().collectFinal(player).stacks();
        assertEquals(2, collected.size());
        assertEquals(Items.IRON_NUGGET, collected.get(0).getItem());
        assertEquals(Items.FLINT, collected.get(1).getItem());
        assertTrue(depotBehaviour.isEmpty(), "Both slot 0 and processingOutputBuffer slots 1..8 must be cleared!");
        delegate.cleanup(player);
        assertFalse(CreateWorkstationLocks.isLocked(overworld.location(), depotPos));

        // 3) Cancel BEFORE tick 120: unconsumed input recovered cleanly and lock released!
        pb.running = false;
        pb.finished = false;
        pb.runningTicks = 0;
        CreatePressBatchDelegate cancelBeforeSettle = new CreatePressBatchDelegate();
        cancelBeforeSettle.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelBeforeSettle.prepare(player, recipeId, overworld.location(), pressPos).state());
        assertTrue(cancelBeforeSettle.startPreparedOperation(
                player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
        pb.running = true;
        pb.runningTicks = 40;

        cancelBeforeSettle.recover(player, "cancelled before touch down");
        assertTrue(depotBehaviour.isEmpty());
        assertFalse(CreateWorkstationLocks.isLocked(overworld.location(), depotPos));
        List<ItemStack> recovered = cancelBeforeSettle.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertEquals(Items.IRON_INGOT, recovered.get(0).getItem());

        // 4) Press over Basin rejects in prepare() BEFORE deducting any materials!
        BasinBlockEntity basin = mock(BasinBlockEntity.class);
        when(level.getBlockEntity(depotPos)).thenReturn(basin);
        pb.running = false;
        CreatePressBatchDelegate basinDelegate = new CreatePressBatchDelegate();
        basinDelegate.setStorageEndpoint(endpoint);
        IBatchDelegate.PreparationResult basinResult = basinDelegate.prepare(
                player, recipeId, overworld.location(), pressPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, basinResult.state());
        assertNotNull(basinResult.userMessage());
        assertTrue(basinResult.userMessage().toString().contains("rsi.create.error.press_basin_not_pressing"));
        assertFalse(CreateWorkstationLocks.isLocked(overworld.location(), depotPos));
    }

    @Test
    void pressRecipeHandlerClaimsPressingOnly() {
        ModType pressType = ModType.register(CreateModIds.ID_PRESS, new String[0],
                new String[]{CreateModIds.ID_PRESS}, new String[]{CreateModIds.ID_PRESS});
        CreatePressRecipeHandler handler = new CreatePressRecipeHandler(pressType);
        PressingRecipe valid = mockPressingRecipe(
                new ResourceLocation("create", "pressing/copper_ingot"),
                new ItemStack(Items.COPPER_INGOT),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 1.0F)));
        PressingRecipe manualOnly = mockPressingRecipe(
                new ResourceLocation("create", "pressing/custom_manual_only"),
                new ItemStack(Items.COPPER_INGOT),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 1.0F)));

        assertTrue(handler.canHandle(valid));
        assertFalse(handler.canHandle(manualOnly));
    }

    @Test
    void pressTick120RaceProtectsUnconsumedInputOfflineCancelRecoversOutputsAndProtectionEnforced() {
        // 1) 纯边界断言：严格 runningTicks > 120 才视为已结算，修复第 120 tick 执行前取消竞态！
        assertFalse(CreatePressSupport.hasSettled(119, false));
        assertFalse(CreatePressSupport.hasSettled(120, false),
                "runningTicks == 120 在 PressingBehaviour.tick() 执行压制前不得视为已结算");
        assertTrue(CreatePressSupport.hasSettled(121, false));
        assertTrue(CreatePressSupport.hasSettled(120, true, false));
        assertTrue(CreatePressSupport.hasSettled(120, false, true));

        BlockPos pressPos = new BlockPos(6, 66, 6);
        BlockPos depotPos = pressPos.below(2);
        ResourceLocation recipeId = new ResourceLocation("create", "pressing/iron_ingot");
        PressingRecipe ironPress = mockPressingRecipe(
                recipeId,
                new ItemStack(Items.IRON_INGOT),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.IRON_NUGGET, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.5F)));

        ItemStackHandler depotSlots = new ItemStackHandler(9);
        DepotBehaviour depotBehaviour = mock(DepotBehaviour.class);
        when(depotBehaviour.isEmpty()).thenAnswer(inv -> {
            for (int i = 0; i < depotSlots.getSlots(); i++) {
                if (!depotSlots.getStackInSlot(i).isEmpty()) return false;
            }
            return true;
        });
        when(depotBehaviour.getHeldItemStack()).thenAnswer(inv -> depotSlots.getStackInSlot(0));
        doAnswer(inv -> {
            TransportedItemStack tis = inv.getArgument(0);
            depotSlots.setStackInSlot(0, tis.stack.copy());
            return null;
        }).when(depotBehaviour).setCenteredHeldItem(any(TransportedItemStack.class));
        doAnswer(inv -> {
            depotSlots.setStackInSlot(0, ItemStack.EMPTY);
            return null;
        }).when(depotBehaviour).removeHeldItem();

        DepotBlockEntity depot = mock(DepotBlockEntity.class);
        when(depot.getBlockPos()).thenReturn(depotPos);
        when(depot.isRemoved()).thenReturn(false);
        when(depot.getBehaviour(DepotBehaviour.TYPE)).thenReturn(depotBehaviour);
        when(depot.getCapability(ForgeCapabilities.ITEM_HANDLER, null))
                .thenAnswer(inv -> LazyOptional.of(() -> depotSlots));

        PressingBehaviour pb = mock(PressingBehaviour.class);
        pb.running = false;
        pb.finished = false;
        pb.runningTicks = 0;

        MechanicalPressBlockEntity press = mock(MechanicalPressBlockEntity.class);
        when(press.getBlockPos()).thenReturn(pressPos);
        when(press.isRemoved()).thenReturn(false);
        when(press.getSpeed()).thenReturn(64.0F);
        when(press.isOverStressed()).thenReturn(false);
        when(press.getPressingBehaviour()).thenReturn(pb);

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        RecipeManager manager = mock(RecipeManager.class);
        CraftStorageEndpoint fullEndpoint = mock(CraftStorageEndpoint.class);
        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        ResourceKey<Level> overworld = Level.OVERWORLD;

        when(level.dimension()).thenReturn(overworld);
        when(level.isLoaded(any())).thenReturn(true);
        when(level.hasChunkAt(any())).thenReturn(true);
        when(level.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());
        when(level.getBlockState(depotPos)).thenReturn(Blocks.STONE.defaultBlockState());
        when(level.getBlockEntity(pressPos)).thenReturn(press);
        when(level.getBlockEntity(depotPos)).thenReturn(depot);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.getGameTime()).thenReturn(600L);
        doReturn(Optional.of(ironPress)).when(manager).byKey(recipeId);
        doReturn(List.of(ironPress)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(fullEndpoint);
        when(fullEndpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack stack = inv.getArgument(0);
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, stack.copy());
        });

        // 2) 第 120 tick 压制尚未执行前取消：仍必须按未消耗原料取回原始 IRON_INGOT！
        CreatePressBatchDelegate cancelAt120 = new CreatePressBatchDelegate();
        cancelAt120.setStorageEndpoint(fullEndpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelAt120.prepare(player, recipeId, overworld.location(), pressPos).state());
        assertTrue(CreateWorkstationLocks.isLocked(overworld.location(), pressPos));
        assertTrue(CreateWorkstationLocks.isLocked(overworld.location(), depotPos));
        assertTrue(cancelAt120.startPreparedOperation(
                player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
        pb.running = true;
        pb.runningTicks = 120;
        pb.finished = false;
        assertEquals(MachineOperation.CraftPhase.WORKING, cancelAt120.observe(level).phase());

        cancelAt120.recover(player, "cancelled right at tick 120 before pressing applies");
        assertTrue(depotBehaviour.isEmpty());
        List<ItemStack> recoveredAt120 = cancelAt120.failureRecoveredInputs();
        assertNotNull(recoveredAt120);
        assertEquals(1, recoveredAt120.size());
        assertEquals(Items.IRON_INGOT, recoveredAt120.get(0).getItem());
        assertEquals(0, CreateWorkstationLocks.activeLockCount());

        // 3) 第 121 tick（已结算）且 player == null 离线 + 存储满时取消：通过 CreatePhysicalRecovery 安全掉落双槽成品，不吞物！
        pb.running = false;
        pb.runningTicks = 0;
        pb.finished = false;
        CreatePressBatchDelegate cancelAt121Offline = new CreatePressBatchDelegate();
        cancelAt121Offline.setStorageEndpoint(fullEndpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelAt121Offline.prepare(player, recipeId, overworld.location(), pressPos).state());
        assertTrue(cancelAt121Offline.startPreparedOperation(
                player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
        pb.running = true;
        pb.runningTicks = 121;
        depotSlots.setStackInSlot(0, new ItemStack(Items.IRON_NUGGET, 1));
        depotSlots.setStackInSlot(1, new ItemStack(Items.FLINT, 1));

        try (MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            cancelAt121Offline.recover(null, "offline cancel after tick 120 settlement");
            assertTrue(depotBehaviour.isEmpty());
            assertTrue(cancelAt121Offline.failureRecoveredInputs() != null
                    && cancelAt121Offline.failureRecoveredInputs().isEmpty(),
                    "已越过 tick 120 的成品不得误报为未消耗原料退款");
            containers.verify(() -> Containers.dropItemStack(
                    eq(level), eq(6.5D), eq(64.5D), eq(6.5D),
                    argThat(s -> s.getItem() == Items.IRON_NUGGET && s.getCount() == 1)));
            containers.verify(() -> Containers.dropItemStack(
                    eq(level), eq(6.5D), eq(64.5D), eq(6.5D),
                    argThat(s -> s.getItem() == Items.FLINT && s.getCount() == 1)));
            assertEquals(0, CreateWorkstationLocks.activeLockCount());
        }

        // 4) 主坐标 pressPos 被序列装配锁定时返回 RETRY，不得锁住 depotPos
        pb.running = false;
        pb.runningTicks = 0;
        Object seqAssemblyLock = new Object();
        assertTrue(CreateWorkstationLocks.tryAcquire(overworld.location(), pressPos, seqAssemblyLock));
        CreatePressBatchDelegate contendedPress = new CreatePressBatchDelegate();
        contendedPress.setStorageEndpoint(fullEndpoint);
        assertEquals(IBatchDelegate.PreparationState.RETRY,
                contendedPress.prepare(player, recipeId, overworld.location(), pressPos).state());
        assertFalse(CreateWorkstationLocks.isLocked(overworld.location(), depotPos));
        CreateWorkstationLocks.release(overworld.location(), pressPos, seqAssemblyLock);

        // 5) 置物台无领地权限 -> prepare 拒绝且不占锁；prepare 后权限被撤销 -> validateExecutionContext 拒绝
        AtomicBoolean allowDepot = new AtomicBoolean(false);
        try (MockedStatic<ProtectionChecker> protection = mockStatic(ProtectionChecker.class)) {
            protection.when(() -> ProtectionChecker.canInteract(eq(player), eq(level), any(BlockPos.class)))
                    .thenAnswer(inv -> !depotPos.equals(inv.getArgument(2)) || allowDepot.get());

            CreatePressBatchDelegate protectedPress = new CreatePressBatchDelegate();
            protectedPress.setStorageEndpoint(fullEndpoint);
            assertEquals(IBatchDelegate.PreparationState.FATAL,
                    protectedPress.prepare(player, recipeId, overworld.location(), pressPos).state());
            assertEquals(0, CreateWorkstationLocks.activeLockCount());

            allowDepot.set(true);
            assertEquals(IBatchDelegate.PreparationState.READY,
                    protectedPress.prepare(player, recipeId, overworld.location(), pressPos).state());
            allowDepot.set(false);
            assertFalse(protectedPress.validateExecutionContext(player));
            assertFalse(protectedPress.startPreparedOperation(
                    player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
            assertTrue(depotBehaviour.isEmpty());
            protectedPress.cleanup(player);
            assertEquals(0, CreateWorkstationLocks.activeLockCount());
        }
    }
}
