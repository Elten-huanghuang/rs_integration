package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * End-to-end unit tests for {@link SpoutBatchDelegate}:
 * structure enforcement (Depot vs Belt/World), cross-ModType Depot locking,
 * tank capacity/conflict guards, real 20-tick progress, RS/BD endpoint isolation,
 * fluid conservation with preexisting tank fluid, and pre-/post-tick-5 cancel rollback
 * with strict anti-double-refund protection.
 */
class SpoutBatchDelegateTest extends BootstrapTest {
    private static final ResourceLocation OVERWORLD = Level.OVERWORLD.location();
    private static final BlockPos SPOUT_POS = new BlockPos(10, 70, 10);
    private static final BlockPos MID_POS = SPOUT_POS.below();
    private static final BlockPos DEPOT_POS = SPOUT_POS.below(2);

    private MockedStatic<ForcedChunkTicketManager> tickets;
    private MockedStatic<ProtectionChecker> protection;

    @BeforeEach
    void setUp() {
        CreateMultiMachineLifecycle.clearAllOnServerStop();
        CreateWorkstationLocks.clearAll();
        tickets = mockStatic(ForcedChunkTicketManager.class);
        tickets.when(() -> ForcedChunkTicketManager.retain(any(), any())).thenReturn(true);
        tickets.when(() -> ForcedChunkTicketManager.release(any(), any())).thenReturn(true);
        protection = mockStatic(ProtectionChecker.class);
        protection.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        CreateMultiMachineLifecycle.clearAllOnServerStop();
        CreateWorkstationLocks.clearAll();
        if (protection != null) protection.close();
        if (tickets != null) tickets.close();
    }

    private static final class TestSpoutDelegate extends SpoutBatchDelegate {
        @Override
        protected Item overrideFluidTokenItem() {
            return InkFluidTestFixtures.tokenItem();
        }
    }

    /** External Spout capability wrapper that allows insertion ONLY (forbidding external extraction). */
    private static final class InsertOnlyFluidCap implements IFluidHandler {
        private final SmartFluidTank delegate;

        InsertOnlyFluidCap(SmartFluidTank delegate) {
            this.delegate = delegate;
        }

        @Override public int getTanks() { return 1; }
        @Override public FluidStack getFluidInTank(int tank) { return delegate.getFluid(); }
        @Override public int getTankCapacity(int tank) { return delegate.getCapacity(); }
        @Override public boolean isFluidValid(int tank, FluidStack stack) { return true; }
        @Override public int fill(FluidStack resource, FluidAction action) { return delegate.fill(resource, action); }
        @Override public FluidStack drain(FluidStack resource, FluidAction action) { return FluidStack.EMPTY; }
        @Override public FluidStack drain(int maxDrain, FluidAction action) { return FluidStack.EMPTY; }
    }

    private static final class SpoutFixture {
        final ServerLevel level = mock(ServerLevel.class);
        final MinecraftServer server = mock(MinecraftServer.class);
        final ServerPlayer player = mock(ServerPlayer.class);
        final RecipeManager recipeManager = mock(RecipeManager.class);
        final SpoutBlockEntity spout = mock(SpoutBlockEntity.class);
        final DepotBlockEntity depot = mock(DepotBlockEntity.class);
        final DepotBehaviour depotBehaviour = mock(DepotBehaviour.class);
        final SmartFluidTankBehaviour tankBehaviour = mock(SmartFluidTankBehaviour.class);
        final SmartFluidTank tank = new SmartFluidTank(1000, f -> {});
        final ItemStackHandler depotSlots = new ItemStackHandler(9);
        final TestSpoutDelegate delegate = new TestSpoutDelegate();
        final List<ItemStack> endpointInserted = new ArrayList<>();
        final StorageSession session = mock(StorageSession.class);
        final CraftStorageEndpoint endpoint = () -> session;
        final ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        long gameTime = 100L;
        boolean storageFull = false;

        SpoutFixture(String backendId) {
            when(player.getUUID()).thenReturn(UUID.randomUUID());
            RsiTestKit.setField(player, "server", server);
            when(player.getServer()).thenReturn(server);
            when(player.hasDisconnected()).thenReturn(false);
            when(player.serverLevel()).thenReturn(level);
            when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
            when(level.dimension()).thenReturn(Level.OVERWORLD);
            when(level.getRecipeManager()).thenReturn(recipeManager);
            when(level.getGameTime()).thenAnswer(inv -> gameTime);
            when(level.isLoaded(any())).thenReturn(true);
            when(level.hasChunkAt(any())).thenReturn(true);
            when(level.getBlockState(MID_POS)).thenReturn(Blocks.AIR.defaultBlockState());
            when(level.getBlockState(DEPOT_POS)).thenReturn(Blocks.STONE.defaultBlockState());

            spout.processingTicks = -1;
            when(spout.isRemoved()).thenReturn(false);
            when(spout.getBlockPos()).thenReturn(SPOUT_POS);
            when(spout.getLevel()).thenReturn(level);
            when(spout.getBehaviour(SmartFluidTankBehaviour.TYPE)).thenReturn(tankBehaviour);
            when(tankBehaviour.getPrimaryHandler()).thenReturn(tank);
            IFluidHandler insertOnly = new InsertOnlyFluidCap(tank);
            when(spout.getCapability(ForgeCapabilities.FLUID_HANDLER, Direction.UP))
                    .thenReturn(LazyOptional.of(() -> insertOnly));

            when(depot.isRemoved()).thenReturn(false);
            when(depot.getBlockPos()).thenReturn(DEPOT_POS);
            when(depot.getBehaviour(DepotBehaviour.TYPE)).thenReturn(depotBehaviour);
            when(depot.getCapability(ForgeCapabilities.ITEM_HANDLER, null))
                    .thenReturn(LazyOptional.of(() -> (IItemHandler) depotSlots));

            when(depotBehaviour.isEmpty()).thenAnswer(inv -> {
                for (int i = 0; i < depotSlots.getSlots(); i++) {
                    if (!depotSlots.getStackInSlot(i).isEmpty()) return false;
                }
                return true;
            });
            when(depotBehaviour.isOutputEmpty()).thenAnswer(inv -> {
                for (int i = 1; i < depotSlots.getSlots(); i++) {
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

            when(level.getBlockEntity(SPOUT_POS)).thenReturn(spout);
            when(level.getBlockEntity(DEPOT_POS)).thenReturn(depot);

            when(session.reference()).thenReturn(new StorageReference(new StorageBackendId(backendId), "net-" + backendId));
            when(session.supports(StorageCapability.FLUID_STORAGE)).thenReturn(true);
            when(session.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean())).thenAnswer(inv -> {
                ItemStack s = inv.getArgument(1);
                boolean sim = inv.getArgument(2);
                StorageOperationMode mode = sim ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM;
                if (storageFull) {
                    return StorageOperationResult.inserted(mode, s, s.copy());
                }
                if (!sim) endpointInserted.add(s.copy());
                return StorageOperationResult.inserted(mode, s, ItemStack.EMPTY);
            });
            when(session.insertInternal(any(ItemStack.class), anyBoolean())).thenAnswer(inv -> {
                ItemStack s = inv.getArgument(0);
                boolean sim = inv.getArgument(1);
                StorageOperationMode mode = sim ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM;
                if (storageFull) {
                    return StorageOperationResult.inserted(mode, s, s.copy());
                }
                if (!sim) endpointInserted.add(s.copy());
                return StorageOperationResult.inserted(mode, s, ItemStack.EMPTY);
            });
            when(sharedLedger.storageEndpoint()).thenReturn(endpoint);
            delegate.setStorageEndpoint(endpoint);
        }

        FillingRecipe registerStaticRecipe(ResourceLocation id, Item input, Fluid fluid, int amount, ItemStack output) {
            FillingRecipe recipe = mock(FillingRecipe.class);
            FluidIngredient fluidIng = FluidIngredient.fromFluid(fluid, amount);
            when(recipe.getId()).thenReturn(id);
            when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(input)));
            when(recipe.getFluidIngredients()).thenReturn(NonNullList.of(FluidIngredient.EMPTY, fluidIng));
            when(recipe.getRequiredFluid()).thenReturn(fluidIng);
            when(recipe.getRollableResults()).thenReturn(List.of(new ProcessingOutput(output, 1.0F)));
            when(recipe.getFluidResults()).thenReturn(NonNullList.create());
            doReturn(Optional.of(recipe)).when(recipeManager).byKey(id);
            return recipe;
        }
    }

    private static String translationKey(PreparationResult result) {
        assertNotNull(result.userMessage());
        assertTrue(result.userMessage().getContents() instanceof TranslatableContents);
        return ((TranslatableContents) result.userMessage().getContents()).getKey();
    }

    @Test
    void rejectsBeltAndMissingDepotBeforeConsumingMaterials() {
        SpoutFixture f = new SpoutFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        // 1. Open Belt at pos.below(2) -> actionable "use Depot" message
        BeltBlockEntity belt = mock(BeltBlockEntity.class);
        when(f.level.getBlockEntity(DEPOT_POS)).thenReturn(belt);
        PreparationResult beltResult = f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.FATAL, beltResult.state());
        assertEquals("rsi.create.fluid.error.spout_use_depot", translationKey(beltResult));

        // 2. Non-Depot block (air / dirt / cauldron) -> actionable "needs Depot" message
        when(f.level.getBlockEntity(DEPOT_POS)).thenReturn(null);
        PreparationResult missingResult = f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.FATAL, missingResult.state());
        assertEquals("rsi.create.fluid.error.spout_needs_depot", translationKey(missingResult));
    }

    @Test
    void rejectsOver1000MbConflictingFluidAndInsufficientResidualSpace() {
        SpoutFixture f = new SpoutFixture("refinedstorage");

        // > 1000 mB recipe blocked at prepare
        ResourceLocation hugeId = CreateModIds.id("filling/over_capacity");
        f.registerStaticRecipe(hugeId, Items.BUCKET, Fluids.WATER, 1200, new ItemStack(Items.WATER_BUCKET));
        PreparationResult hugeRes = f.delegate.prepare(f.player, hugeId, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.FATAL, hugeRes.state());
        assertEquals("rsi.create.fluid.error.spout_capacity_exceeded", translationKey(hugeRes));

        // Conflicting fluid (lava in tank, water needed) -> FATAL
        ResourceLocation waterId = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(waterId, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);
        f.tank.setFluid(new FluidStack(Fluids.LAVA, 250));
        PreparationResult conflictRes = f.delegate.prepare(f.player, waterId, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.FATAL, conflictRes.state());
        assertEquals("rsi.create.fluid.error.spout_tank_conflict", translationKey(conflictRes));

        // Same fluid (water 800 mB in 1000 mB tank, needs 250 mB -> only 200 mB free) -> RETRY
        f.tank.setFluid(new FluidStack(Fluids.WATER, 800));
        PreparationResult fullRes = f.delegate.prepare(f.player, waterId, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.RETRY, fullRes.state());
        assertEquals("rsi.create.fluid.error.spout_tank_full", translationKey(fullRes));
    }

    @Test
    void enforcesCrossModTypeDepotLockAndReleasesOnCleanup() {
        SpoutFixture f = new SpoutFixture("beyonddimensions");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        Object pressOwner = new Object();
        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD, DEPOT_POS, pressOwner));
        PreparationResult busy = f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.RETRY, busy.state());
        assertEquals("rsi.create.error.workstation_busy", translationKey(busy));

        CreateWorkstationLocks.release(OVERWORLD, DEPOT_POS, pressOwner);
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, DEPOT_POS));

        f.delegate.cleanup(f.player);
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, DEPOT_POS));
    }

    @Test
    void runsFull20TickCyclePreservesPreexistingPlayerFluidAndCollectsOutputOnce() {
        SpoutFixture f = new SpoutFixture("beyonddimensions");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        // Player already had 250 mB water in Spout tank (750 mB free >= 250 mB needed).
        f.tank.setFluid(new FluidStack(Fluids.WATER, 250));
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());

        ItemStack waterToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.GLASS_BOTTLE), waterToken), f.sharedLedger));

        // Exact 250 mB injected -> tank now holds 500 mB; item centered on Depot
        assertEquals(500, f.tank.getFluidAmount());
        assertEquals(Items.GLASS_BOTTLE, f.depotSlots.getStackInSlot(0).getItem());

        // Real 20-tick processing simulation: 20 -> 12 -> 5 (settlement) -> 1 -> -1 (done)
        f.spout.processingTicks = 20;
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
        assertEquals(MachineCycleProgress.of(0, 20), f.delegate.monitorCycleProgress());

        f.spout.processingTicks = 12;
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
        assertEquals(MachineCycleProgress.of(8, 20), f.delegate.monitorCycleProgress());

        // Tick 5: real Spout settles item + consumes 250 mB (leaving player's 250 mB intact!)
        f.spout.processingTicks = 5;
        f.tank.setFluid(new FluidStack(Fluids.WATER, 250));
        f.depotSlots.setStackInSlot(0, waterBottle.copy());
        f.gameTime++;
        // Still cooling down (5 -> 0 -> -1): MUST NOT finish early!
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
        assertEquals(MachineCycleProgress.of(15, 20), f.delegate.monitorCycleProgress());

        // Processing completes: processingTicks == -1
        f.spout.processingTicks = -1;
        f.gameTime++;
        assertEquals(CraftPhase.DONE, f.delegate.observe(f.level).phase());

        List<ItemStack> outputs = f.delegate.outputSource().collectFinal(f.player).stacks();
        assertEquals(1, outputs.size());
        assertTrue(ItemStack.isSameItemSameTags(waterBottle, outputs.get(0)));
        // Idempotent second collect returns empty; preexisting 250 mB water untouched
        assertTrue(f.delegate.outputSource().collectFinal(f.player).stacks().isEmpty());
        assertEquals(250, f.tank.getFluidAmount());
        assertTrue(f.depotSlots.getStackInSlot(0).isEmpty());
    }

    @Test
    void cancelBeforeTick5RefundsExactUnconsumedFluidAndItemOnceWithoutTouchingPreexistingFluid() {
        SpoutFixture f = new SpoutFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        // Preexisting 300 mB player water in Spout tank
        f.tank.setFluid(new FluidStack(Fluids.WATER, 300));
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());

        ItemStack waterToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.GLASS_BOTTLE), waterToken), f.sharedLedger));
        assertEquals(550, f.tank.getFluidAmount());

        // Cancel mid-animation at processingTicks == 12 (before tick 5 consumption!)
        f.spout.processingTicks = 12;
        f.delegate.recover(f.player, "player cancelled");

        // Spout reset, preexisting 300 mB preserved, Depot empty, lock released
        assertEquals(-1, f.spout.processingTicks);
        assertEquals(300, f.tank.getFluidAmount());
        assertTrue(f.depotSlots.getStackInSlot(0).isEmpty());
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, DEPOT_POS));

        // Recovered inputs contain EXACTLY 250 mB water token + 1 glass bottle
        List<ItemStack> recovered = f.delegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(2, recovered.size());
        int recoveredWaterMb = recovered.stream()
                .filter(FluidTokenItem::isToken)
                .mapToInt(stack -> FluidTokenItem.fluid(stack).getAmount())
                .sum();
        int recoveredBottles = recovered.stream()
                .filter(stack -> stack.is(Items.GLASS_BOTTLE))
                .mapToInt(ItemStack::getCount)
                .sum();
        assertEquals(250, recoveredWaterMb);
        assertEquals(1, recoveredBottles);

        // Repeat recover call MUST be ignored (no double-drain of preexisting 300 mB, no double-refund!)
        f.delegate.recover(f.player, "duplicate cancel");
        assertEquals(300, f.tank.getFluidAmount());
        assertEquals(2, f.delegate.failureRecoveredInputs().size());
    }

    @Test
    void cancelAfterTick5ConsumesInputsAndDeliversProducedOutputToUniqueStorageEndpoint() {
        SpoutFixture f = new SpoutFixture("beyonddimensions");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());
        ItemStack waterToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.GLASS_BOTTLE), waterToken), f.sharedLedger));

        // Reach tick 4 (past tick 5 settlement): fluid consumed, product now on Depot
        f.spout.processingTicks = 4;
        f.tank.setFluid(FluidStack.EMPTY);
        f.depotSlots.setStackInSlot(0, waterBottle.copy());
        f.gameTime++;
        var obs = f.delegate.observe(f.level);
        assertEquals(CraftPhase.WORKING, obs.phase());
        assertTrue(f.delegate.failureConsumesInputs(obs));

        // Cancel now: MUST NOT refund inputs (no dupe), MUST safely deliver finished water bottle to BD endpoint!
        f.delegate.recover(f.player, "cancelled after tick 5");
        assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
        assertTrue(f.depotSlots.getStackInSlot(0).isEmpty());
        assertEquals(1, f.endpointInserted.size());
        assertTrue(ItemStack.isSameItemSameTags(waterBottle, f.endpointInserted.get(0)));
        verify(f.session, never()).insertInternal(any(), anyBoolean());
    }

    @Test
    void staticNonContainerFillingRecipeRunsAndExternalItemLossBeforeTick5StillRefundsInjectedFluid() {
        SpoutFixture f = new SpoutFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("filling/blaze_cake");
        f.registerStaticRecipe(id, Items.CAKE, Fluids.LAVA, 250, new ItemStack(Items.BLAZE_POWDER));

        // 1. Preexisting 100 mB lava + inject 250 mB lava -> 350 mB
        f.tank.setFluid(new FluidStack(Fluids.LAVA, 100));
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());

        ItemStack lavaToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.LAVA, 250));
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.CAKE), lavaToken), f.sharedLedger));
        assertEquals(350, f.tank.getFluidAmount());

        // 2. External hopper/player steals CAKE from Depot before Spout even starts
        f.depotSlots.setStackInSlot(0, ItemStack.EMPTY);
        f.gameTime++;
        var obs = f.delegate.observe(f.level);
        assertEquals(CraftPhase.FAILED, obs.phase());
        // Fluid was NOT consumed!
        assertFalse(f.delegate.failureConsumesInputs(obs));

        // 3. Recover drains exact 250 mB injected lava, leaving player's 100 mB untouched!
        f.delegate.recover(f.player, "external item loss");
        assertEquals(100, f.tank.getFluidAmount());
        List<ItemStack> recovered = f.delegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertTrue(FluidTokenItem.isToken(recovered.get(0)));
        assertEquals(250, FluidTokenItem.fluid(recovered.get(0)).getAmount());
        assertEquals(Fluids.LAVA, FluidTokenItem.fluid(recovered.get(0)).getFluid());
    }

    @Test
    void rsAndBeyondDimensionsEndpointsStayStrictlyIsolated() {
        SpoutFixture rs = new SpoutFixture("refinedstorage");
        SpoutFixture bd = new SpoutFixture("beyonddimensions");
        ResourceLocation id = CreateModIds.id("filling/blaze_cake");
        rs.registerStaticRecipe(id, Items.CAKE, Fluids.LAVA, 250, new ItemStack(Items.BLAZE_POWDER));
        bd.registerStaticRecipe(id, Items.CAKE, Fluids.LAVA, 250, new ItemStack(Items.BLAZE_POWDER));

        assertEquals(PreparationState.READY, rs.delegate.prepare(rs.player, id, OVERWORLD, SPOUT_POS).state());
        assertEquals("refinedstorage", rs.endpoint.session().reference().backendId().value());
        rs.delegate.cleanup(rs.player);

        assertEquals(PreparationState.READY, bd.delegate.prepare(bd.player, id, OVERWORLD, SPOUT_POS).state());
        assertEquals("beyonddimensions", bd.endpoint.session().reference().backendId().value());
        bd.delegate.cleanup(bd.player);

        verify(rs.session, never()).insert(eq(bd.player), any(), anyBoolean());
        verify(bd.session, never()).insert(eq(rs.player), any(), anyBoolean());
    }

    @Test
    void cancelRecoveryNeverDrainsPreexistingPlayerFluidWhenInjectedAmountAlreadyGone() {
        SpoutFixture f = new SpoutFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        // Preexisting 300 mB player water + 250 mB injected = 550 mB.
        f.tank.setFluid(new FluidStack(Fluids.WATER, 300));
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());
        ItemStack waterToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.GLASS_BOTTLE), waterToken), f.sharedLedger));
        assertEquals(550, f.tank.getFluidAmount());

        // Tank drops back to player's preexisting 300 mB while still pre-tick-5 (e.g. external interference).
        f.spout.processingTicks = 12;
        f.tank.setFluid(new FluidStack(Fluids.WATER, 300));
        f.delegate.recover(f.player, "cancelled with only preexisting fluid left");

        // MUST leave player's 300 mB completely untouched and recover only the unconsumed bottle.
        assertEquals(300, f.tank.getFluidAmount());
        List<ItemStack> recovered = f.delegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertEquals(Items.GLASS_BOTTLE, recovered.get(0).getItem());
    }

    @Test
    void tick5BeforeSpoutExecutionDoesNotPrematurelyConsumeOrDeliverRawInput() {
        SpoutFixture f = new SpoutFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        f.tank.setFluid(new FluidStack(Fluids.WATER, 200));
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());
        ItemStack waterToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.GLASS_BOTTLE), waterToken), f.sharedLedger));

        // Cross-BE tick-order race: processingTicks == 5, but Spout.tick() has NOT run FillingBySpout yet
        // (tank still holds 450 mB and Depot still holds raw GLASS_BOTTLE).
        f.spout.processingTicks = 5;
        f.gameTime++;
        var obs = f.delegate.observe(f.level);
        assertEquals(CraftPhase.WORKING, obs.phase());
        assertFalse(f.delegate.failureConsumesInputs(obs));

        // Cancel right now: MUST halt Spout, refund exact 250 mB + GLASS_BOTTLE, and deliver NOTHING as output.
        f.delegate.recover(f.player, "cancelled at pre-execution tick 5");
        assertEquals(-1, f.spout.processingTicks);
        assertEquals(200, f.tank.getFluidAmount());
        assertTrue(f.depotSlots.getStackInSlot(0).isEmpty());
        assertTrue(f.endpointInserted.isEmpty());
        List<ItemStack> recovered = f.delegate.failureRecoveredInputs();
        assertEquals(2, recovered.size());
    }

    @Test
    void locksBothMainSpoutAndDepotAndDeniesWhenProtectionRejectsEitherPosition() {
        SpoutFixture f = new SpoutFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        // 1. 领地权限拒绝 Spout -> FATAL 且无残留锁
        protection.when(() -> ProtectionChecker.canInteract(eq(f.player), eq(f.level), eq(SPOUT_POS)))
                .thenReturn(false);
        PreparationResult deniedSpout = f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.FATAL, deniedSpout.state());
        assertEquals("rsi.create.error.structure", translationKey(deniedSpout));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, SPOUT_POS));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, DEPOT_POS));

        // 2. 领地权限拒绝 Depot -> FATAL 且无残留锁
        protection.when(() -> ProtectionChecker.canInteract(eq(f.player), eq(f.level), eq(SPOUT_POS)))
                .thenReturn(true);
        protection.when(() -> ProtectionChecker.canInteract(eq(f.player), eq(f.level), eq(DEPOT_POS)))
                .thenReturn(false);
        PreparationResult deniedDepot = f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS);
        assertEquals(PreparationState.FATAL, deniedDepot.state());
        assertEquals("rsi.create.error.structure", translationKey(deniedDepot));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, SPOUT_POS));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, DEPOT_POS));

        // 3. 权限通过 -> 同时锁定主机器 SPOUT_POS 与辅助 DEPOT_POS（防序列装配并发抢机）
        protection.when(() -> ProtectionChecker.canInteract(eq(f.player), eq(f.level), eq(DEPOT_POS)))
                .thenReturn(true);
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, SPOUT_POS));
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, DEPOT_POS));
        f.delegate.cleanup(f.player);
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, SPOUT_POS));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, DEPOT_POS));
    }

    @Test
    void offlineCancelAfterTick5WithFullStorageDropsOutputAtDepotInsteadOfSwallowing() {
        SpoutFixture f = new SpoutFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("filling/water_bottle");
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        f.registerStaticRecipe(id, Items.GLASS_BOTTLE, Fluids.WATER, 250, waterBottle);

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, SPOUT_POS).state());
        ItemStack waterToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.GLASS_BOTTLE), waterToken), f.sharedLedger));

        // Tick-4：已结算，水瓶在置物台上
        f.spout.processingTicks = 4;
        f.tank.setFluid(FluidStack.EMPTY);
        f.depotSlots.setStackInSlot(0, waterBottle.copy());
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());

        // 玩家离线且原存储满：必须安全掉落至 Depot 坐标，绝不静默吞物
        f.storageFull = true;
        try (MockedStatic<Containers> containersMock = mockStatic(Containers.class)) {
            f.delegate.recover(null, "offline cancel after tick 5");
            assertTrue(f.depotSlots.getStackInSlot(0).isEmpty());
            containersMock.verify(() -> Containers.dropItemStack(
                    eq(f.level), eq(DEPOT_POS.getX() + 0.5D), eq(DEPOT_POS.getY() + 0.5D),
                    eq(DEPOT_POS.getZ() + 0.5D), any(ItemStack.class)));
        }
    }
}
