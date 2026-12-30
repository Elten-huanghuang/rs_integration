package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageFluidOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.simibubi.create.content.fluids.drain.ItemDrainBlockEntity;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * End-to-end unit tests for {@link ItemDrainBatchDelegate} and {@link CreateFluidRegistration}:
 * <ul>
 *     <li>Strict horizontal {@code ITEM_HANDLER} &amp; non-{@code UP} {@code FLUID_HANDLER} IO</li>
 *     <li>Fluid storage full / unsupported blocking BEFORE committing materials</li>
 *     <li>RS vs Beyond Dimensions independent storage endpoint enforcement</li>
 *     <li>Real 20-tick drain cycle + immediate harvest at {@code processingTicks == 0} inside
 *     the 4-tick anti-ejection window with bidirectional fluid + container conservation</li>
 *     <li>Cancel before tick 5 (unconsumed container rollback + anti-double-refund) vs after tick 5
 *     (post-settlement fluid recovery via {@link CraftFluidRecovery} when storage is full)</li>
 * </ul>
 */
class ItemDrainBatchDelegateTest extends BootstrapTest {
    private static final ResourceLocation OVERWORLD = Level.OVERWORLD.location();
    private static final BlockPos DRAIN_POS = new BlockPos(20, 65, -4);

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
        CreateMachineHints.clearForTesting();
    }

    private static final class TestDrainDelegate extends ItemDrainBatchDelegate {
        @Override
        protected Item overrideFluidTokenItem() {
            return InkFluidTestFixtures.tokenItem();
        }
    }

    private static final class DrainFixture {
        final ServerLevel level = mock(ServerLevel.class);
        final MinecraftServer server = mock(MinecraftServer.class);
        final ServerPlayer player = mock(ServerPlayer.class);
        final RecipeManager recipeManager = mock(RecipeManager.class);
        final ItemDrainBlockEntity drain = mock(ItemDrainBlockEntity.class);
        final SmartFluidTankBehaviour tankBehaviour = mock(SmartFluidTankBehaviour.class);
        final SmartFluidTank tank = new SmartFluidTank(1500, f -> {});
        final ItemStackHandler heldSlot = new ItemStackHandler(1);
        final TestDrainDelegate delegate = new TestDrainDelegate();
        final StorageSession session = mock(StorageSession.class);
        final CraftStorageEndpoint endpoint = () -> session;
        final ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        final List<ItemStack> insertedToEndpoint = new ArrayList<>();
        final UUID ownerId = UUID.randomUUID();
        int processingTicks = 0;
        float beltPos = 0.0F;
        long gameTime = 200L;
        boolean storageFull = false;
        boolean supportsFluids = true;

        DrainFixture(String backendId) {
            when(player.getUUID()).thenReturn(ownerId);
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
            when(level.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());

            when(drain.isRemoved()).thenReturn(false);
            when(drain.getBlockPos()).thenReturn(DRAIN_POS);
            when(drain.getLevel()).thenReturn(level);
            when(drain.getBehaviour(SmartFluidTankBehaviour.TYPE)).thenReturn(tankBehaviour);
            when(tankBehaviour.getPrimaryHandler()).thenReturn(tank);
            when(drain.getHeldItemStack()).thenAnswer(inv -> heldSlot.getStackInSlot(0));

            doAnswer(inv -> {
                CompoundTag tag = inv.getArgument(0);
                tag.putInt("ProcessingTicks", processingTicks);
                if (!heldSlot.getStackInSlot(0).isEmpty()) {
                    CompoundTag held = new CompoundTag();
                    held.putFloat("Pos", beltPos);
                    tag.put("HeldItem", held);
                }
                return null;
            }).when(drain).write(any(CompoundTag.class), anyBoolean());

            // Strictly mirror Create 6.0.8 ItemDrainBlockEntity capability faces:
            // ITEM_HANDLER ONLY on horizontal faces; UP/DOWN/null return empty!
            when(drain.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any())).thenAnswer(inv -> {
                Direction side = inv.getArgument(1);
                if (side != null && side.getAxis().isHorizontal()) {
                    return LazyOptional.of(() -> (IItemHandler) heldSlot);
                }
                return LazyOptional.empty();
            });
            // FLUID_HANDLER excludes Direction.UP!
            when(drain.getCapability(eq(ForgeCapabilities.FLUID_HANDLER), any())).thenAnswer(inv -> {
                Direction side = inv.getArgument(1);
                if (side == Direction.UP) return LazyOptional.empty();
                return LazyOptional.of(() -> (IFluidHandler) tank);
            });

            when(level.getBlockEntity(DRAIN_POS)).thenReturn(drain);

            when(session.reference()).thenReturn(new StorageReference(new StorageBackendId(backendId), "net-" + backendId));
            when(session.supports(StorageCapability.FLUID_STORAGE)).thenAnswer(inv -> supportsFluids);
            when(session.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean())).thenAnswer(inv -> {
                ItemStack stack = inv.getArgument(1);
                boolean sim = inv.getArgument(2);
                StorageOperationMode mode = sim ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM;
                if (storageFull) {
                    return StorageOperationResult.inserted(mode, stack, stack.copy());
                }
                if (!sim) insertedToEndpoint.add(stack.copy());
                return StorageOperationResult.inserted(mode, stack, ItemStack.EMPTY);
            });
            when(session.insertInternal(any(ItemStack.class), anyBoolean())).thenAnswer(inv -> {
                ItemStack stack = inv.getArgument(0);
                boolean sim = inv.getArgument(1);
                StorageOperationMode mode = sim ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM;
                if (storageFull) {
                    return StorageOperationResult.inserted(mode, stack, stack.copy());
                }
                if (!sim) insertedToEndpoint.add(stack.copy());
                return StorageOperationResult.inserted(mode, stack, ItemStack.EMPTY);
            });
            when(session.insertFluid(any(ServerPlayer.class), any(FluidStack.class), anyBoolean())).thenAnswer(inv -> {
                FluidStack fluid = inv.getArgument(1);
                boolean sim = inv.getArgument(2);
                StorageOperationMode mode = sim ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM;
                if (storageFull) {
                    return StorageFluidOperationResult.inserted(mode, fluid, fluid.copy());
                }
                return StorageFluidOperationResult.inserted(mode, fluid, FluidStack.EMPTY);
            });
            when(sharedLedger.storageEndpoint()).thenReturn(endpoint);
            delegate.setStorageEndpoint(endpoint);
        }

        static EmptyingRecipe mockEmptying(
                ResourceLocation id, Ingredient input, FluidStack fluidOut, ItemStack returnOut) {
            EmptyingRecipe recipe = mock(EmptyingRecipe.class);
            when(recipe.getId()).thenReturn(id);
            when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, input));
            when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
            when(recipe.getFluidResults()).thenReturn(NonNullList.of(FluidStack.EMPTY, fluidOut));
            when(recipe.getResultingFluid()).thenReturn(fluidOut);
            when(recipe.getRollableResults()).thenReturn(returnOut.isEmpty()
                    ? List.of() : List.of(new ProcessingOutput(returnOut, 1.0F)));
            return recipe;
        }

        EmptyingRecipe registerStaticRecipe(ResourceLocation id, Item input, FluidStack fluidOut, ItemStack returnOut) {
            EmptyingRecipe recipe = mockEmptying(id, Ingredient.of(input), fluidOut, returnOut);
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
    void blocksBeforeStartWhenFluidStorageIsFullOrUnsupported() {
        DrainFixture f = new DrainFixture("beyonddimensions");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        // 1. Storage full -> blocked at prepare() BEFORE consuming input
        f.storageFull = true;
        PreparationResult fullRes = f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS);
        assertEquals(PreparationState.FATAL, fullRes.state());
        assertEquals("rsi.create.error.fluid_storage", translationKey(fullRes));

        // 2. Non-RS backend without FLUID_STORAGE capability -> blocked
        f.storageFull = false;
        f.supportsFluids = false;
        PreparationResult unsupportedRes = f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS);
        assertEquals(PreparationState.FATAL, unsupportedRes.state());
        assertEquals("rsi.create.error.fluid_storage", translationKey(unsupportedRes));

        // 3. Fluid storage available -> READY; if storage fills before start, validateOutputStorage catches it
        f.supportsFluids = true;
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertNull(f.delegate.validateOutputStorage(f.player));
        f.storageFull = true;
        assertNotNull(f.delegate.validateOutputStorage(f.player));
    }

    @Test
    void rejectsTankConflictAndInsufficientTankSpaceBeforeCommittingInput() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        // Conflicting fluid (lava in Drain tank) -> FATAL
        f.tank.setFluid(new FluidStack(Fluids.LAVA, 500));
        PreparationResult conflict = f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS);
        assertEquals(PreparationState.FATAL, conflict.state());
        assertEquals("rsi.create.fluid.error.drain_tank_conflict", translationKey(conflict));

        // Same fluid but only 400 mB free out of 1500 mB -> RETRY
        f.tank.setFluid(new FluidStack(Fluids.WATER, 1100));
        PreparationResult full = f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS);
        assertEquals(PreparationState.RETRY, full.state());
        assertEquals("rsi.create.fluid.error.drain_tank_full", translationKey(full));
    }

    @Test
    void drainsViaHorizontalItemAndNonUpFluidCapsAndHarvestsInside4TickWindowWithBidirectionalConservation() {
        DrainFixture f = new DrainFixture("beyonddimensions");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        // Preexisting 500 mB water in Drain tank (1500 - 500 = 1000 mB free -> exact fit!)
        f.tank.setFluid(new FluidStack(Fluids.WATER, 500));
        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());

        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.WATER_BUCKET)), f.sharedLedger));
        assertEquals(Items.WATER_BUCKET, f.heldSlot.getStackInSlot(0).getItem());
        // Never touched UP/DOWN/null for ITEM_HANDLER!
        verify(f.drain, never()).getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.UP);
        verify(f.drain, never()).getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.DOWN);
        verify(f.drain, never()).getCapability(ForgeCapabilities.ITEM_HANDLER, null);

        // Sliding 0.0 -> 0.5
        f.beltPos = 0.25F;
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());

        // Processing 20 -> 10
        f.beltPos = 0.5F;
        f.processingTicks = 10;
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
        assertEquals(MachineCycleProgress.of(10, 20), f.delegate.monitorCycleProgress());

        // Tick 5 settlement: fluid added to tank (500 + 1000 = 1500), held item becomes empty BUCKET
        f.processingTicks = 5;
        f.tank.setFluid(new FluidStack(Fluids.WATER, 1500));
        f.heldSlot.setStackInSlot(0, new ItemStack(Items.BUCKET));
        f.gameTime++;
        // Still finishing ticks 5 -> 0: MUST NOT finish early
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());

        // Tick 0: IMMEDIATELY harvests fluid (1000 mB, preserving preexisting 500 mB!) + BUCKET inside 4-tick window!
        f.processingTicks = 0;
        f.gameTime++;
        assertEquals(CraftPhase.DONE, f.delegate.observe(f.level).phase());
        // Container was ALREADY extracted from drain before beltPosition could advance past 0.5f!
        assertTrue(f.heldSlot.getStackInSlot(0).isEmpty());
        assertEquals(500, f.tank.getFluidAmount());
        // Never queried FLUID_HANDLER on Direction.UP!
        verify(f.drain, never()).getCapability(ForgeCapabilities.FLUID_HANDLER, Direction.UP);

        var handoff = f.delegate.outputSource().collectFinal(f.player);
        List<ItemStack> outputs = handoff.stacks();
        assertEquals(2, outputs.size());
        assertEquals(2, handoff.ports().size(), "双端口排液（流体凭据 + 返还空桶）必须完整归属到 Handoff.ports()");
        int fluidMb = outputs.stream()
                .filter(FluidTokenItem::isToken)
                .mapToInt(stack -> FluidTokenItem.fluid(stack).getAmount())
                .sum();
        int emptyBuckets = outputs.stream()
                .filter(stack -> stack.is(Items.BUCKET))
                .mapToInt(ItemStack::getCount)
                .sum();
        assertEquals(1000, fluidMb);
        assertEquals(1, emptyBuckets);

        // Repeat collectFinal is strictly idempotent
        assertTrue(f.delegate.outputSource().collectFinal(f.player).stacks().isEmpty());
    }

    @Test
    void cancelBeforeTick5RecoversFullContainerOnceAndNeverDoubleRefunds() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.WATER_BUCKET)), f.sharedLedger));

        f.beltPos = 0.5F;
        f.processingTicks = 14;
        f.delegate.recover(f.player, "cancelled before tick 5");

        assertTrue(f.heldSlot.getStackInSlot(0).isEmpty());
        assertEquals(0, f.tank.getFluidAmount());
        List<ItemStack> recovered = f.delegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertEquals(Items.WATER_BUCKET, recovered.get(0).getItem());

        // Duplicate recover is ignored (no double refund)
        f.delegate.recover(f.player, "duplicate cancel");
        assertEquals(1, f.delegate.failureRecoveredInputs().size());
    }

    @Test
    void cancelAfterTick5RoutesOverflowFluidThroughCraftFluidRecoveryInsteadOfLeakingBareToken() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.WATER_BUCKET)), f.sharedLedger));

        // Settlement occurred at tick 5 -> tank holds 1000 mB water, held holds empty BUCKET
        f.processingTicks = 3;
        f.tank.setFluid(new FluidStack(Fluids.WATER, 1000));
        f.heldSlot.setStackInSlot(0, new ItemStack(Items.BUCKET));
        f.gameTime++;
        var obs = f.delegate.observe(f.level);
        assertTrue(f.delegate.failureConsumesInputs(obs));

        // Storage fills up before cancel!
        f.storageFull = true;
        try (MockedStatic<CraftFluidRecovery> recoveryMock = mockStatic(CraftFluidRecovery.class);
             MockedStatic<ItemHandlerHelper> giverMock = mockStatic(ItemHandlerHelper.class)) {
            f.delegate.recover(f.player, "cancelled after tick 5 with full storage");

            // Inputs were consumed -> no input refund dupe
            assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
            // Drain left completely clean
            assertEquals(0, f.tank.getFluidAmount());
            assertTrue(f.heldSlot.getStackInSlot(0).isEmpty());
            // Overflow fluid token MUST be handed to CraftFluidRecovery.retainToEndpoint on the exact endpoint!
            recoveryMock.verify(() -> CraftFluidRecovery.retainToEndpoint(
                    eq(f.player), any(ItemStack.class), eq(f.endpoint)));
            giverMock.verify(() -> ItemHandlerHelper.giveItemToPlayer(eq(f.player), any(ItemStack.class)));
        }
    }

    @Test
    void registrationPreviewChecksStateRulesAndHintsWorkCorrectly() {
        CreateFluidRegistration.registerHints();
        assertEquals(3, CreateMachineHints.tooltipKeys(CreateModIds.ID_SPOUT).size());
        assertEquals(3, CreateMachineHints.tooltipKeys(CreateModIds.ID_DRAIN).size());

        // Drain preview blocks when recipe exceeds 1500 mB
        EmptyingRecipe oversized = DrainFixture.mockEmptying(
                CreateModIds.id("emptying/huge"),
                Ingredient.of(Items.WATER_BUCKET),
                new FluidStack(Fluids.WATER, 2000),
                ItemStack.EMPTY);
        CraftPrerequisiteChecks.Preview preview = CreateFluidRegistration.inspectDrainPreview(
                new CraftPrerequisiteChecks.Binding(mock(ServerPlayer.class), oversized, OVERWORLD, DRAIN_POS, null));
        assertTrue(preview.blocked());
        assertFalse(preview.warnings().isEmpty());

        // Drain live state rule checks tank compatibility
        DrainFixture f = new DrainFixture("refinedstorage");
        EmptyingRecipe waterDrain = f.registerStaticRecipe(
                CreateModIds.id("emptying/water_bucket"),
                Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));
        assertTrue(CreateFluidRegistration.acceptsDrain(f.drain, waterDrain));
        f.tank.setFluid(new FluidStack(Fluids.LAVA, 100));
        assertFalse(CreateFluidRegistration.acceptsDrain(f.drain, waterDrain));
        f.tank.setFluid(new FluidStack(Fluids.WATER, 600));
        assertFalse(CreateFluidRegistration.acceptsDrain(f.drain, waterDrain));
        f.tank.setFluid(new FluidStack(Fluids.WATER, 500));
        assertTrue(CreateFluidRegistration.acceptsDrain(f.drain, waterDrain));
    }

    @Test
    void partialDrainPreservesRemainingFluidNbtContainerAndReturnsBothOutputs() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ItemStack fullTank = new ItemStack(Items.IRON_INGOT);
        fullTank.getOrCreateTag().putString("TankLabel", "mega_cell");
        fullTank.getOrCreateTag().putInt("FluidAmt", 2500);

        ItemStack partialReturn = new ItemStack(Items.IRON_INGOT);
        partialReturn.getOrCreateTag().putString("TankLabel", "mega_cell");
        partialReturn.getOrCreateTag().putInt("FluidAmt", 1500);

        ResourceLocation id = CreateModIds.id("emptying/partial_tank");
        EmptyingRecipe recipe = DrainFixture.mockEmptying(
                id,
                StrictNBTIngredient.of(fullTank),
                new FluidStack(Fluids.LAVA, 1000),
                partialReturn);
        doReturn(Optional.of(recipe)).when(f.recipeManager).byKey(id);

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertTrue(f.delegate.startPreparedOperation(f.player, List.of(fullTank.copy()), f.sharedLedger));

        // Simulate 20 -> 5 (1000 mB drained into Drain tank, 1500 mB container remains on grate) -> 0
        f.beltPos = 0.5F;
        f.processingTicks = 5;
        f.tank.setFluid(new FluidStack(Fluids.LAVA, 1000));
        f.heldSlot.setStackInSlot(0, partialReturn.copy());
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());

        f.processingTicks = 0;
        f.gameTime++;
        assertEquals(CraftPhase.DONE, f.delegate.observe(f.level).phase());

        List<ItemStack> outputs = f.delegate.outputSource().collectFinal(f.player).stacks();
        assertEquals(2, outputs.size());
        ItemStack fluidToken = outputs.stream().filter(FluidTokenItem::isToken).findFirst().orElse(ItemStack.EMPTY);
        ItemStack returnedTank = outputs.stream().filter(s -> !FluidTokenItem.isToken(s)).findFirst().orElse(ItemStack.EMPTY);
        assertEquals(Fluids.LAVA, FluidTokenItem.fluid(fluidToken).getFluid());
        assertEquals(1000, FluidTokenItem.fluid(fluidToken).getAmount());
        assertEquals("mega_cell", returnedTank.getTag().getString("TankLabel"));
        assertEquals(1500, returnedTank.getTag().getInt("FluidAmt"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void neverStealsPreExistingOrPlayerThrownBucketsNearDrainExit() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        ItemEntity preExistingBucket = mock(ItemEntity.class);
        when(preExistingBucket.isAlive()).thenReturn(true);
        when(preExistingBucket.getUUID()).thenReturn(UUID.randomUUID());
        when(preExistingBucket.getOwner()).thenReturn(null);
        when(preExistingBucket.getAge()).thenReturn(2);
        when(preExistingBucket.getItem()).thenReturn(new ItemStack(Items.BUCKET));

        ItemEntity playerThrownBucket = mock(ItemEntity.class);
        when(playerThrownBucket.isAlive()).thenReturn(true);
        when(playerThrownBucket.getUUID()).thenReturn(UUID.randomUUID());
        when(playerThrownBucket.getOwner()).thenReturn(f.player);
        when(playerThrownBucket.getAge()).thenReturn(1);
        when(playerThrownBucket.getItem()).thenReturn(new ItemStack(Items.BUCKET));

        List<ItemEntity> worldEntities = new ArrayList<>();
        worldEntities.add(preExistingBucket);
        when(f.level.getEntitiesOfClass(eq(ItemEntity.class), any(AABB.class), any(Predicate.class)))
                .thenAnswer(inv -> {
                    Predicate<ItemEntity> filter = inv.getArgument(2);
                    return worldEntities.stream().filter(filter).toList();
                });

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.WATER_BUCKET)), f.sharedLedger));

        // 排液完成但内部空桶已被外部漏斗抽走，此时旁边新增一个玩家丢出的空桶
        worldEntities.add(playerThrownBucket);
        f.processingTicks = 5;
        f.tank.setFluid(new FluidStack(Fluids.WATER, 1000));
        f.heldSlot.setStackInSlot(0, ItemStack.EMPTY);
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());

        f.processingTicks = 0;
        f.gameTime++;
        assertEquals(CraftPhase.DONE, f.delegate.observe(f.level).phase());

        // 严禁误收原有空桶或玩家丢出的空桶，仅回收真实产出的 1000 mB 水
        List<ItemStack> outputs = f.delegate.outputSource().collectFinal(f.player).stacks();
        assertEquals(1, outputs.size());
        assertTrue(FluidTokenItem.isToken(outputs.get(0)));
        verify(preExistingBucket, never()).discard();
        verify(playerThrownBucket, never()).discard();
    }

    @Test
    @SuppressWarnings("unchecked")
    void externalContainerRemovalBeforeTick5FailsHonestlyWithoutStealingNearbyBucket() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        ItemEntity nearbyBucket = mock(ItemEntity.class);
        when(nearbyBucket.isAlive()).thenReturn(true);
        when(nearbyBucket.getUUID()).thenReturn(UUID.randomUUID());
        when(nearbyBucket.getOwner()).thenReturn(null);
        when(nearbyBucket.getAge()).thenReturn(1);
        when(nearbyBucket.getItem()).thenReturn(new ItemStack(Items.BUCKET));
        when(f.level.getEntitiesOfClass(eq(ItemEntity.class), any(AABB.class), any(Predicate.class)))
                .thenReturn(List.of(nearbyBucket));

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.WATER_BUCKET)), f.sharedLedger));

        // Tick-5 前容器被外部抽走 -> 诚实失败，绝不触碰附近掉落物
        f.processingTicks = 0;
        f.heldSlot.setStackInSlot(0, ItemStack.EMPTY);
        f.gameTime++;
        var obs = f.delegate.observe(f.level);
        assertEquals(CraftPhase.FAILED, obs.phase());
        assertEquals("rsi.create.error.output_removed",
                ((TranslatableContents) f.delegate.craftFailureMessage(obs).getContents()).getKey());
        verify(nearbyBucket, never()).discard();
    }

    @Test
    void offlineCancelAfterTick5RetainsFluidViaRecoveryAndDropsContainerWithoutSwallowing() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.WATER_BUCKET)), f.sharedLedger));

        f.processingTicks = 3;
        f.tank.setFluid(new FluidStack(Fluids.WATER, 1000));
        f.heldSlot.setStackInSlot(0, new ItemStack(Items.BUCKET));
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());

        // 玩家离线且存储已满：流体必须走 CraftFluidRecovery 离线持久化，空桶必须安全掉落不吞物
        f.storageFull = true;
        try (MockedStatic<CraftFluidRecovery> recoveryMock = mockStatic(CraftFluidRecovery.class);
             MockedStatic<Containers> containersMock = mockStatic(Containers.class)) {
            f.delegate.recover(null, "offline cleanup after tick 5");

            assertEquals(0, f.tank.getFluidAmount());
            assertTrue(f.heldSlot.getStackInSlot(0).isEmpty());
            recoveryMock.verify(() -> CraftFluidRecovery.retainToEndpoint(
                    eq(f.server), eq(f.ownerId), isNull(), any(ItemStack.class), eq(f.endpoint)));
            containersMock.verify(() -> Containers.dropItemStack(
                    eq(f.level), anyDouble(), anyDouble(), anyDouble(), any(ItemStack.class)));
        }
    }

    @Test
    void deniesPrepareWhenProtectionCheckerRejectsDrainAccess() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        protection.when(() -> ProtectionChecker.canInteract(eq(f.player), eq(f.level), eq(DRAIN_POS)))
                .thenReturn(false);
        PreparationResult denied = f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS);
        assertEquals(PreparationState.FATAL, denied.state());
        assertEquals("rsi.create.error.structure", translationKey(denied));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, DRAIN_POS));
    }

    @Test
    void reusesSingleDrainStateSnapshotPerTick() {
        DrainFixture f = new DrainFixture("refinedstorage");
        ResourceLocation id = CreateModIds.id("emptying/water_bucket");
        f.registerStaticRecipe(id, Items.WATER_BUCKET, new FluidStack(Fluids.WATER, 1000), new ItemStack(Items.BUCKET));

        assertEquals(PreparationState.READY, f.delegate.prepare(f.player, id, OVERWORLD, DRAIN_POS).state());
        assertTrue(f.delegate.startPreparedOperation(
                f.player, List.of(new ItemStack(Items.WATER_BUCKET)), f.sharedLedger));
        clearInvocations(f.drain);

        f.beltPos = 0.5F;
        f.processingTicks = 12;
        f.gameTime++;
        assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
        // 单 tick 内合并 isProcessingFinished / detectExternalInputLoss / sampleCycleProgress / hasProcessingProgress
        verify(f.drain, times(1)).write(any(CompoundTag.class), eq(false));
    }
}
