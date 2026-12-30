package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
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
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.simibubi.create.content.kinetics.mixer.CompactingRecipe;
import com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlockEntity;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import com.simibubi.create.content.processing.basin.BasinBlock;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import com.simibubi.create.foundation.item.SmartInventory;
import net.createmod.catnip.data.Couple;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.Containers;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

/**
 * End-to-end execution, locking, fluid accounting, and cancellation rollback tests for
 * {@link CreateMixerBatchDelegate} and {@link CreateCompactingBatchDelegate}.
 */
class CreateBasinBatchDelegateTest extends BootstrapTest {
    private static final ResourceLocation OVERWORLD = new ResourceLocation("minecraft", "overworld");
    private static final BlockPos OPERATOR_POS = new BlockPos(0, 66, 0);
    private static final BlockPos BASIN_POS = OPERATOR_POS.below(2);
    private static final BlockPos HEAT_POS = OPERATOR_POS.below(3);

    private MockedStatic<ProtectionChecker> protectionMock;

    @BeforeEach
    void setUp() {
        protectionMock = mockStatic(ProtectionChecker.class);
        protectionMock.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        if (protectionMock != null) {
            protectionMock.close();
            protectionMock = null;
        }
        CreateMultiMachineLifecycle.clearAllOnServerStop();
        CreateWorkstationLocks.clearAll();
        CreatePotionMixingCatalog.setTestRecipes(null);
    }

    private static Item testFluidToken() {
        return InkFluidTestFixtures.tokenItem();
    }

    /** Two-tank basin fluid handler enforcing Create's 2-variety x 1000 mB rule. */
    private static final class DualBasinTankHandler implements IFluidHandler {
        private final FluidTank[] tanks = {new FluidTank(1000), new FluidTank(1000)};

        boolean isEmpty() {
            return tanks[0].isEmpty() && tanks[1].isEmpty();
        }

        @Override
        public int getTanks() {
            return 2;
        }

        @Override
        public FluidStack getFluidInTank(int tank) {
            return tanks[tank].getFluid();
        }

        @Override
        public int getTankCapacity(int tank) {
            return 1000;
        }

        @Override
        public boolean isFluidValid(int tank, FluidStack stack) {
            return true;
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (resource.isEmpty()) return 0;
            // enforceVariety: if any tank already holds this fluid, fill ONLY that tank
            for (FluidTank tank : tanks) {
                if (!tank.isEmpty() && tank.getFluid().isFluidEqual(resource)) {
                    return tank.fill(resource, action);
                }
            }
            for (FluidTank tank : tanks) {
                if (tank.isEmpty()) {
                    return tank.fill(resource, action);
                }
            }
            return 0;
        }

        @Override
        public FluidStack drain(FluidStack resource, FluidAction action) {
            for (FluidTank tank : tanks) {
                if (!tank.isEmpty() && tank.getFluid().isFluidEqual(resource)) {
                    return tank.drain(resource, action);
                }
            }
            return FluidStack.EMPTY;
        }

        @Override
        public FluidStack drain(int maxDrain, FluidAction action) {
            for (FluidTank tank : tanks) {
                if (!tank.isEmpty()) return tank.drain(maxDrain, action);
            }
            return FluidStack.EMPTY;
        }
    }

    /** Test fixture wiring a mock ServerLevel, ServerPlayer, BasinBlockEntity, and storage endpoint. */
    private static final class BasinWorldFixture {
        final ServerLevel level = mock(ServerLevel.class);
        final MinecraftServer server = mock(MinecraftServer.class);
        final PlayerList playerList = mock(PlayerList.class);
        final ServerPlayer player = mock(ServerPlayer.class);
        final UUID playerUuid = UUID.randomUUID();
        final RecipeManager recipeManager = mock(RecipeManager.class);
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final StorageSession storageSession = mock(StorageSession.class);
        final BasinBlockEntity basin = mock(BasinBlockEntity.class);
        final SmartInventory inputInv = new SmartInventory(9, basin);
        final SmartInventory outputInv = new SmartInventory(9, basin);
        final DualBasinTankHandler inputFluids = new DualBasinTankHandler();
        final DualBasinTankHandler outputFluids = new DualBasinTankHandler();
        final SmartFluidTankBehaviour inputTankBehaviour = mock(SmartFluidTankBehaviour.class);
        final SmartFluidTankBehaviour outputTankBehaviour = mock(SmartFluidTankBehaviour.class);
        final FilteringBehaviour filter = mock(FilteringBehaviour.class);
        final List<ItemStack> deliveredInternal = new ArrayList<>();
        final List<ItemStack> deliveredOffline = new ArrayList<>();
        final Map<BlazeBurnerBlock.HeatLevel, BlockState> heatStates =
                new EnumMap<>(BlazeBurnerBlock.HeatLevel.class);
        final Map<Direction, BlockState> basinStates = new EnumMap<>(Direction.class);

        long gameTime = 100L;
        Direction basinFacing = Direction.DOWN;
        boolean canContinueProcessing = true;
        BlazeBurnerBlock.HeatLevel heatLevel = BlazeBurnerBlock.HeatLevel.KINDLED;
        boolean fluidStorageCapable = true;
        boolean playerOnline = true;
        boolean acceptOfflineInsert = true;

        @SuppressWarnings("unchecked")
        BasinWorldFixture(Collection<Recipe<?>> managerRecipes) {
            for (BlazeBurnerBlock.HeatLevel hl : BlazeBurnerBlock.HeatLevel.values()) {
                BlockState s = mock(BlockState.class);
                when(s.hasProperty(BlazeBurnerBlock.HEAT_LEVEL)).thenReturn(true);
                when(s.getValue(BlazeBurnerBlock.HEAT_LEVEL)).thenReturn(hl);
                heatStates.put(hl, s);
            }
            BasinBlock basinBlock = mock(BasinBlock.class);
            for (Direction dir : Direction.values()) {
                BlockState s = mock(BlockState.class);
                when(s.getBlock()).thenReturn(basinBlock);
                when(s.hasProperty(BasinBlock.FACING)).thenReturn(true);
                when(s.getValue(BasinBlock.FACING)).thenReturn(dir);
                basinStates.put(dir, s);
            }

            ResourceKey<Level> overworldKey = Level.OVERWORLD;
            when(level.dimension()).thenReturn(overworldKey);
            when(level.getServer()).thenReturn(server);
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            when(level.getRecipeManager()).thenReturn(recipeManager);
            when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
            when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);
            when(level.getGameTime()).thenAnswer(inv -> gameTime);
            when(level.getBlockEntity(BASIN_POS)).thenReturn(basin);
            when(level.getBlockState(HEAT_POS)).thenAnswer(inv -> heatStates.get(heatLevel));

            when(recipeManager.getRecipes()).thenReturn(managerRecipes);
            when(recipeManager.byKey(any(ResourceLocation.class))).thenAnswer(inv -> {
                ResourceLocation key = inv.getArgument(0);
                return managerRecipes.stream().filter(r -> key.equals(r.getId())).findFirst();
            });

            when(server.getLevel(overworldKey)).thenReturn(level);
            when(server.getPlayerList()).thenReturn(playerList);
            when(playerList.getPlayer(playerUuid)).thenAnswer(inv -> playerOnline ? player : null);
            when(player.getUUID()).thenReturn(playerUuid);
            when(player.hasDisconnected()).thenAnswer(inv -> !playerOnline);
            when(player.serverLevel()).thenReturn(level);
            when(player.level()).thenReturn(level);
            when(player.getServer()).thenReturn(server);

            when(endpoint.session()).thenReturn(storageSession);
            when(storageSession.reference()).thenReturn(
                    new StorageReference(new StorageBackendId("beyonddimensions"), "1"));
            when(storageSession.supports(StorageCapability.FLUID_STORAGE))
                    .thenAnswer(inv -> fluidStorageCapable);
            when(endpoint.insert(eq(player), any(ItemStack.class), eq(true))).thenAnswer(inv -> {
                ItemStack stack = inv.getArgument(1);
                if (!fluidStorageCapable) {
                    return StorageOperationResult.inserted(
                            StorageOperationMode.SIMULATE, stack, stack.copy());
                }
                return StorageOperationResult.inserted(
                        StorageOperationMode.SIMULATE, stack, ItemStack.EMPTY);
            });
            when(endpoint.insert(eq(player), any(ItemStack.class), eq(false))).thenAnswer(inv -> {
                ItemStack stack = inv.getArgument(1);
                deliveredInternal.add(stack.copy());
                return StorageOperationResult.inserted(
                        StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
            });
            when(endpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
                ItemStack stack = inv.getArgument(0);
                if (!acceptOfflineInsert) {
                    return StorageOperationResult.inserted(
                            StorageOperationMode.PERFORM, stack, stack.copy());
                }
                deliveredOffline.add(stack.copy());
                return StorageOperationResult.inserted(
                        StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
            });

            when(basin.getBlockPos()).thenReturn(BASIN_POS);
            when(basin.isRemoved()).thenReturn(false);
            when(basin.getInputInventory()).thenReturn(inputInv);
            when(basin.getOutputInventory()).thenReturn(outputInv);
            when(basin.getBlockState()).thenAnswer(inv -> basinStates.get(basinFacing));
            when(basin.canContinueProcessing()).thenAnswer(inv -> canContinueProcessing);
            when(basin.isEmpty()).thenAnswer(inv ->
                    inputInv.isEmpty() && outputInv.isEmpty()
                            && inputFluids.isEmpty() && outputFluids.isEmpty());

            when(inputTankBehaviour.isEmpty()).thenAnswer(inv -> inputFluids.isEmpty());
            when(outputTankBehaviour.isEmpty()).thenAnswer(inv -> outputFluids.isEmpty());
            when(inputTankBehaviour.getCapability()).thenAnswer(inv -> LazyOptional.of(() -> inputFluids));
            when(outputTankBehaviour.getCapability()).thenAnswer(inv -> LazyOptional.of(() -> outputFluids));
            when(basin.getTanks()).thenReturn(Couple.create(inputTankBehaviour, outputTankBehaviour));

            when(filter.isActive()).thenReturn(false);
            when(filter.getFilter()).thenReturn(ItemStack.EMPTY);
            when(filter.test(any(ItemStack.class))).thenReturn(true);
            when(filter.test(any(FluidStack.class))).thenReturn(true);
            when(basin.getFilter()).thenReturn(filter);
        }

        MechanicalMixerBlockEntity attachMixer(float speed, boolean overStressed) {
            MechanicalMixerBlockEntity mixer = mock(MechanicalMixerBlockEntity.class);
            when(mixer.getBlockPos()).thenReturn(OPERATOR_POS);
            when(mixer.isRemoved()).thenReturn(false);
            when(mixer.getSpeed()).thenReturn(speed);
            when(mixer.isOverStressed()).thenReturn(overStressed);
            when(mixer.isSpeedRequirementFulfilled()).thenReturn(!overStressed && Math.abs(speed) >= 30.0F);
            when(level.getBlockEntity(OPERATOR_POS)).thenReturn(mixer);
            return mixer;
        }

        MechanicalPressBlockEntity attachPress(float speed, boolean overStressed) {
            MechanicalPressBlockEntity press = mock(MechanicalPressBlockEntity.class);
            PressingBehaviour behaviour = mock(PressingBehaviour.class);
            behaviour.mode = PressingBehaviour.Mode.BASIN;
            behaviour.running = false;
            behaviour.runningTicks = 0;
            when(press.getBlockPos()).thenReturn(OPERATOR_POS);
            when(press.isRemoved()).thenReturn(false);
            when(press.getSpeed()).thenReturn(speed);
            when(press.isOverStressed()).thenReturn(overStressed);
            when(press.getPressingBehaviour()).thenReturn(behaviour);
            when(level.getBlockEntity(OPERATOR_POS)).thenReturn(press);
            return press;
        }
    }

    private static String messageKey(IBatchDelegate.PreparationResult result) {
        assertNotNull(result.userMessage());
        return result.userMessage().getContents() instanceof TranslatableContents tc ? tc.getKey() : "";
    }

    @Test
    void heatedBrassIngotMixingExecutesEndToEndWithRealProgressAndCleanLockRelease() {
        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        BasinWorldFixture world = new BasinWorldFixture(List.of(brass));
        MechanicalMixerBlockEntity mixer = world.attachMixer(64.0F, false);

        CreateMixerBatchDelegate delegate = new CreateMixerBatchDelegate();
        delegate.setStorageEndpoint(world.endpoint);

        IBatchDelegate.PreparationResult prep = delegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.READY, prep.state());
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);

        assertTrue(delegate.startPreparedOperation(
                world.player,
                List.of(new ItemStack(Items.COPPER_INGOT, 1), new ItemStack(Items.IRON_INGOT, 1)),
                sharedLedger));

        // Verify stacked physical placement into Basin inputInventory
        assertEquals(Items.COPPER_INGOT, world.inputInv.getStackInSlot(0).getItem());
        assertEquals(Items.IRON_INGOT, world.inputInv.getStackInSlot(1).getItem());

        // Simulate Create MechanicalMixerBlockEntity real running cycle
        mixer.running = true;
        mixer.runningTicks = 10;
        mixer.processingTicks = -1;
        world.gameTime++;
        MachineOperation.CraftObservation obs1 = delegate.observe(world.level);
        assertEquals(MachineOperation.CraftPhase.WORKING, obs1.phase());
        assertTrue(delegate.monitorCycleProgress().known());
        assertEquals(10, delegate.monitorCycleProgress().completedTicks());

        // Simulate atomic BasinRecipe.apply at processingTicks == 0
        world.inputInv.setStackInSlot(0, ItemStack.EMPTY);
        world.inputInv.setStackInSlot(1, ItemStack.EMPTY);
        world.outputInv.setStackInSlot(0, new ItemStack(Items.GOLD_INGOT, 2));
        mixer.running = false;
        mixer.runningTicks = 0;
        world.gameTime += 40;

        MachineOperation.CraftObservation obsDone = delegate.observe(world.level);
        assertEquals(MachineOperation.CraftPhase.DONE, obsDone.phase());

        // Collect physical 2x brass ingots from outputInventory
        List<ItemStack> outputs = delegate.outputSource().collectFinal(world.player).stacks();
        assertEquals(1, outputs.size());
        assertEquals(Items.GOLD_INGOT, outputs.get(0).getItem());
        assertEquals(2, outputs.get(0).getCount());
        assertTrue(world.outputInv.isEmpty());

        delegate.cleanup(world.player);
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
    }

    @Test
    void mixerRejectsUnderMediumSpeedAndSmoulderingHeatWithWaitingResults() {
        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        BasinWorldFixture world = new BasinWorldFixture(List.of(brass));

        // 1) Mixer < 30 RPM (e.g. 16 RPM) -> RETRY (waiting) with speed_low hint, lock released
        world.attachMixer(16.0F, false);
        CreateMixerBatchDelegate slowDelegate = new CreateMixerBatchDelegate();
        slowDelegate.setStorageEndpoint(world.endpoint);
        IBatchDelegate.PreparationResult slowPrep = slowDelegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.RETRY, slowPrep.state());
        assertEquals("rsi.create.mixer.wait.speed_low", messageKey(slowPrep));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        // 2) Mixer overstressed -> RETRY (waiting) with overstressed hint
        world.attachMixer(64.0F, true);
        IBatchDelegate.PreparationResult stressPrep = slowDelegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.RETRY, stressPrep.state());
        assertEquals("rsi.create.mixer.wait.overstressed", messageKey(stressPrep));

        // 3) Mixer >= 30 RPM, but Blaze Burner is SMOULDERING (passive heat!) -> RETRY (waiting) with heat hint
        world.attachMixer(32.0F, false);
        world.heatLevel = BlazeBurnerBlock.HeatLevel.SMOULDERING;
        IBatchDelegate.PreparationResult smoulderPrep = slowDelegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.RETRY, smoulderPrep.state());
        assertEquals("rsi.create.basin.wait.heat", messageKey(smoulderPrep));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        // 4) Upgrade Blaze Burner to FADING -> READY
        world.heatLevel = BlazeBurnerBlock.HeatLevel.FADING;
        IBatchDelegate.PreparationResult fadingPrep = slowDelegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.READY, fadingPrep.state());
        slowDelegate.releasePreparationResources();
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
    }

    @Test
    void sideSpoutFilterMismatchAndOccupiedBasinAreBlockedBeforeConsumingMaterials() {
        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        BasinWorldFixture world = new BasinWorldFixture(List.of(brass));
        world.attachMixer(64.0F, false);

        CreateMixerBatchDelegate delegate = new CreateMixerBatchDelegate();
        delegate.setStorageEndpoint(world.endpoint);

        // 1) Side spout FACING != DOWN -> FATAL before taking materials
        world.basinFacing = Direction.EAST;
        IBatchDelegate.PreparationResult spoutPrep = delegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.FATAL, spoutPrep.state());
        assertEquals("rsi.create.basin.error.side_spout", messageKey(spoutPrep));
        world.basinFacing = Direction.DOWN;

        // 2) spoutputBuffer non-empty -> RETRY
        world.canContinueProcessing = false;
        IBatchDelegate.PreparationResult blockedPrep = delegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.RETRY, blockedPrep.state());
        assertEquals("rsi.create.basin.error.spoutput_blocked", messageKey(blockedPrep));
        world.canContinueProcessing = true;

        // 3) Leftover item in basin -> RETRY
        world.inputInv.setStackInSlot(0, new ItemStack(Items.COBBLESTONE));
        IBatchDelegate.PreparationResult dirtyPrep = delegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.RETRY, dirtyPrep.state());
        assertEquals("rsi.create.basin.error.basin_not_empty", messageKey(dirtyPrep));
        world.inputInv.setStackInSlot(0, ItemStack.EMPTY);

        // 4) Basin filter rejects target output -> FATAL
        when(world.filter.isActive()).thenReturn(true);
        when(world.filter.getFilter()).thenReturn(new ItemStack(Items.DIAMOND));
        when(world.filter.test(any(ItemStack.class))).thenReturn(false);
        IBatchDelegate.PreparationResult filterPrep = delegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.FATAL, filterPrep.state());
        assertEquals("rsi.create.basin.error.filter_mismatch", messageKey(filterPrep));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
    }

    @Test
    void crossFamilyBasinLockPreventsMixerAndCompactingPressContention() {
        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);
        CompactingRecipe ironBlock = CreateBasinRecipesTest.mockCompacting(
                new ResourceLocation("create", "compacting/iron_block"),
                List.of(Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_BLOCK), 1.0F)),
                List.of(),
                HeatCondition.NONE);

        BasinWorldFixture world = new BasinWorldFixture(List.of(brass, ironBlock));
        world.attachMixer(64.0F, false);

        // Mixer acquires lock on BASIN_POS
        CreateMixerBatchDelegate mixerDelegate = new CreateMixerBatchDelegate();
        mixerDelegate.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                mixerDelegate.prepare(world.player, brass.getId(), OVERWORLD, OPERATOR_POS).state());
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        // Compacting Press over the same BASIN_POS is blocked with RETRY workstation_busy
        world.attachPress(16.0F, false);
        CreateCompactingBatchDelegate pressDelegate = new CreateCompactingBatchDelegate();
        pressDelegate.setStorageEndpoint(world.endpoint);
        IBatchDelegate.PreparationResult contended = pressDelegate.prepare(
                world.player, ironBlock.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.RETRY, contended.state());
        assertEquals("rsi.create.error.workstation_busy", messageKey(contended));

        // Once Mixer releases lock, Compacting Press succeeds
        mixerDelegate.releasePreparationResources();
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
        assertEquals(IBatchDelegate.PreparationState.READY,
                pressDelegate.prepare(world.player, ironBlock.getId(), OVERWORLD, OPERATOR_POS).state());
        pressDelegate.releasePreparationResources();
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
    }

    @Test
    void potionBrewingChecksFluidCapacityExecutes1000MbAndRollsBackUnconsumedFluidsAndItemsOnCancel() {
        Item tokenItem = testFluidToken();
        CompoundTag awkwardNbt = new CompoundTag();
        awkwardNbt.putString("Potion", "minecraft:awkward");
        awkwardNbt.putString("Bottle", "REGULAR");
        FluidStack awkward1000 = new FluidStack(Fluids.WATER, 1000, awkwardNbt);

        ResourceLocation brewId = new ResourceLocation("create", "potion_mixing_vanilla_0");
        MixingRecipe brewAwkward = CreateBasinRecipesTest.mockMixing(
                brewId,
                List.of(Ingredient.of(Items.NETHER_WART)),
                List.of(FluidIngredient.fromFluid(Fluids.WATER, 1000)),
                List.of(),
                List.of(awkward1000),
                HeatCondition.HEATED);
        CreatePotionMixingCatalog.setTestRecipes(List.of(brewAwkward));

        // Recipe is NOT in RecipeManager — must resolve from CreatePotionMixingCatalog!
        BasinWorldFixture world = new BasinWorldFixture(List.of());
        world.attachMixer(64.0F, false);

        // 1) Fluid storage unavailable -> FATAL before acquiring lock or taking materials
        world.fluidStorageCapable = false;
        CreateMixerBatchDelegate delegate = new CreateMixerBatchDelegate();
        delegate.setTestFluidTokenItem(tokenItem);
        delegate.setStorageEndpoint(world.endpoint);
        IBatchDelegate.PreparationResult noFluidStorage = delegate.prepare(
                world.player, brewId, OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.FATAL, noFluidStorage.state());
        assertEquals("rsi.create.error.fluid_storage", messageKey(noFluidStorage));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        // 2) Enable fluid storage -> READY, start operation, then cancel BEFORE consumption -> exact item + 1000 mB water rollback
        world.fluidStorageCapable = true;
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(world.player, brewId, OVERWORLD, OPERATOR_POS).state());

        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);
        ItemStack wart = new ItemStack(Items.NETHER_WART, 1);
        ItemStack waterToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1000));
        assertTrue(delegate.startPreparedOperation(world.player, List.of(wart, waterToken), sharedLedger));

        assertEquals(1, world.inputInv.getStackInSlot(0).getCount());
        assertEquals(1000, world.inputFluids.getFluidInTank(0).getAmount());

        // Cancel before mixer consumes inputs
        delegate.recover(world.player, "cancelled");
        assertTrue(world.inputInv.isEmpty());
        assertTrue(world.inputFluids.isEmpty());
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        List<ItemStack> recovered = delegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(2, recovered.size());
        assertTrue(recovered.stream().anyMatch(s -> s.is(Items.NETHER_WART) && s.getCount() == 1));
        assertTrue(recovered.stream().anyMatch(s ->
                FluidTokenItem.isToken(s)
                        && FluidTokenItem.fluid(s).getFluid() == Fluids.WATER
                        && FluidTokenItem.fluid(s).getAmount() == 1000));

        // 3) Run again to completion -> collects 1000 mB awkward potion fluid token with preserved NBT
        CreateMixerBatchDelegate delegate2 = new CreateMixerBatchDelegate();
        delegate2.setTestFluidTokenItem(tokenItem);
        delegate2.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate2.prepare(world.player, brewId, OVERWORLD, OPERATOR_POS).state());
        assertTrue(delegate2.startPreparedOperation(world.player, List.of(wart, waterToken), sharedLedger));

        // Simulate atomic brew completion
        world.inputInv.setStackInSlot(0, ItemStack.EMPTY);
        world.inputFluids.drain(1000, IFluidHandler.FluidAction.EXECUTE);
        world.outputFluids.fill(awkward1000.copy(), IFluidHandler.FluidAction.EXECUTE);

        assertEquals(MachineOperation.CraftPhase.DONE, delegate2.observe(world.level).phase());
        List<ItemStack> brewed = delegate2.outputSource().collectFinal(world.player).stacks();
        assertEquals(1, brewed.size());
        assertTrue(FluidTokenItem.isToken(brewed.get(0)));
        FluidStack outFluid = FluidTokenItem.fluid(brewed.get(0));
        assertEquals(1000, outFluid.getAmount());
        assertNotNull(outFluid.getTag());
        assertEquals("minecraft:awkward", outFluid.getTag().getString("Potion"));
        assertEquals("REGULAR", outFluid.getTag().getString("Bottle"));
        assertTrue(world.outputFluids.isEmpty());
        delegate2.cleanup(world.player);
    }

    @Test
    void postConsumptionCancelSalvagesFinishedOutputsWithoutDoubleRefundingInputs() {
        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        BasinWorldFixture world = new BasinWorldFixture(List.of(brass));
        MechanicalMixerBlockEntity mixer = world.attachMixer(64.0F, false);

        CreateMixerBatchDelegate delegate = new CreateMixerBatchDelegate();
        delegate.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(world.player, brass.getId(), OVERWORLD, OPERATOR_POS).state());

        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);
        assertTrue(delegate.startPreparedOperation(
                world.player,
                List.of(new ItemStack(Items.COPPER_INGOT), new ItemStack(Items.IRON_INGOT)),
                sharedLedger));

        // Atomic BasinRecipe.apply just ran while mixer head is ascending (runningTicks = 25)
        world.inputInv.setStackInSlot(0, ItemStack.EMPTY);
        world.inputInv.setStackInSlot(1, ItemStack.EMPTY);
        world.outputInv.setStackInSlot(0, new ItemStack(Items.GOLD_INGOT, 2));
        world.outputInv.setStackInSlot(1, new ItemStack(Items.BUCKET, 1)); // container remainder
        mixer.running = true;
        mixer.runningTicks = 25;
        world.gameTime++;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(world.level).phase());
        assertTrue(delegate.failureConsumesInputs(new MachineOperation.CraftObservation(MachineOperation.CraftPhase.FAILED)));

        delegate.recover(world.player, "cancelled after consumption");

        // Inputs MUST NOT be refunded; finished outputs + container remainder salvaged cleanly via insertInternal
        assertTrue(delegate.failureRecoveredInputs() == null || delegate.failureRecoveredInputs().isEmpty());
        assertTrue(world.outputInv.isEmpty());
        assertEquals(2, world.deliveredInternal.size());
        assertTrue(world.deliveredInternal.stream().anyMatch(s -> s.is(Items.GOLD_INGOT) && s.getCount() == 2));
        assertTrue(world.deliveredInternal.stream().anyMatch(s -> s.is(Items.BUCKET) && s.getCount() == 1));
    }

    @Test
    void compactingAutomaticPackingStacksNineIdenticalItemsAndTracksPressCycleProgress() {
        ShapedRecipe ironBlock3x3 = new ShapedRecipe(
                new ResourceLocation("minecraft", "iron_block"),
                "", CraftingBookCategory.BUILDING, 3, 3,
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT),
                        Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT),
                        Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.IRON_INGOT)),
                new ItemStack(Items.IRON_BLOCK));

        BasinWorldFixture world = new BasinWorldFixture(List.of(ironBlock3x3));
        MechanicalPressBlockEntity press = world.attachPress(16.0F, false); // press works < 30 RPM

        CreateCompactingBatchDelegate delegate = new CreateCompactingBatchDelegate();
        delegate.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(world.player, ironBlock3x3.getId(), OVERWORLD, OPERATOR_POS).state());

        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);
        List<ItemStack> nineIngots = new ArrayList<>();
        for (int i = 0; i < 9; i++) nineIngots.add(new ItemStack(Items.IRON_INGOT, 1));
        assertTrue(delegate.startPreparedOperation(world.player, nineIngots, sharedLedger));

        // All 9 ingots stacked into slot 0 via ItemHandlerHelper.insertItemStacked
        assertEquals(9, world.inputInv.getStackInSlot(0).getCount());
        assertTrue(world.inputInv.getStackInSlot(1).isEmpty());

        // Press cycle progress tracks PressingBehaviour.runningTicks / CYCLE (240)
        PressingBehaviour pb = press.getPressingBehaviour();
        pb.mode = PressingBehaviour.Mode.BASIN;
        pb.running = true;
        pb.runningTicks = 120;
        world.gameTime++;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(world.level).phase());
        MachineCycleProgress progress = delegate.monitorCycleProgress();
        assertTrue(progress.known());
        assertEquals(120, progress.completedTicks());
        assertEquals(PressingBehaviour.CYCLE, progress.totalTicks());

        // Cancel before settling (if inputs still present) cleanly recovers all 9 stacked ingots
        pb.running = false;
        delegate.recover(world.player, "cancelled");
        assertTrue(world.inputInv.isEmpty());
        int recoveredCount = delegate.failureRecoveredInputs().stream().mapToInt(ItemStack::getCount).sum();
        assertEquals(9, recoveredCount);
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
    }

    @Test
    void mixerCycleFormulaAndOutputHelpersAreAccurate() {
        // Speed 64 RPM, default duration 0 -> log2(512/64)=log2(8)=3 -> 3*15+1 = 46 ticks
        assertEquals(46, CreateMixerBatchDelegate.computeProcessingTicks(64.0F, 0));
        // Speed 256 RPM, default duration 0 -> log2(2)=1 -> 1*15+1 = 16 ticks
        assertEquals(16, CreateMixerBatchDelegate.computeProcessingTicks(256.0F, 0));

        MachineCycleProgress midProgress = CreateMixerBatchDelegate.computeCycleProgress(true, 20, 20, 64.0F, 0);
        assertTrue(midProgress.known());
        assertEquals(46, midProgress.completedTicks()); // 20 descent + (46 - 20) processing
        assertEquals(86, midProgress.totalTicks());     // 20 + 46 + 20

        // Speed sufficiency check: mixer requires >= 30 RPM, press requires > 0
        assertFalse(CreateKineticSupport.isSpeedSufficient(29.0F, false, true));
        assertTrue(CreateKineticSupport.isSpeedSufficient(30.0F, false, true));
        assertTrue(CreateKineticSupport.isSpeedSufficient(-32.0F, false, true));
        assertFalse(CreateKineticSupport.isSpeedSufficient(64.0F, true, true));
        assertTrue(CreateKineticSupport.isSpeedSufficient(1.0F, false, false));

        // Pure output collector never fabricates missing outputs on empty basin
        ItemStackHandler emptyInv = new ItemStackHandler(9);
        DualBasinTankHandler emptyTank = new DualBasinTankHandler();
        assertTrue(AbstractBasinBatchDelegate.collectBasinOutputs(emptyInv, emptyTank, testFluidToken()).isEmpty());
    }

    @Test
    void midCraftSpeedOrHeatDropPausesStallTimeout() {
        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        BasinWorldFixture world = new BasinWorldFixture(List.of(brass));
        MechanicalMixerBlockEntity mixer = world.attachMixer(64.0F, false);

        CreateMixerBatchDelegate delegate = new CreateMixerBatchDelegate();
        delegate.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(world.player, brass.getId(), OVERWORLD, OPERATOR_POS).state());

        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);
        assertTrue(delegate.startPreparedOperation(
                world.player,
                List.of(new ItemStack(Items.COPPER_INGOT), new ItemStack(Items.IRON_INGOT)),
                sharedLedger));

        // Simulate Blaze Burner burning out to SMOULDERING mid-craft: stall timer MUST pause
        world.heatLevel = BlazeBurnerBlock.HeatLevel.SMOULDERING;
        mixer.running = false;
        for (int t = 0; t < 2450; t++) {
            world.gameTime++;
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(world.level).phase());
        }
        assertTrue(delegate.observedUnpoweredTicks() >= 2450L);

        // Now restore heat & speed, keep stuck with no progress beyond 2400 ticks -> stalls cleanly
        world.heatLevel = BlazeBurnerBlock.HeatLevel.KINDLED;
        world.gameTime += 2401;
        MachineOperation.CraftObservation stalled = delegate.observe(world.level);
        assertEquals(MachineOperation.CraftPhase.FAILED, stalled.phase());
        assertNotNull(delegate.craftFailureMessage(stalled));
        assertEquals("rsi.create.error.stalled",
                ((TranslatableContents) delegate.craftFailureMessage(stalled).getContents()).getKey());

        delegate.recover(world.player, "stalled");
        assertTrue(world.inputInv.isEmpty());
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
    }

    @Test
    void offlineNullPlayerCancelConservesFinishedItemsAndFluidsWithoutLeakingBareTokens() {
        Item tokenItem = testFluidToken();
        CompoundTag awkwardNbt = new CompoundTag();
        awkwardNbt.putString("Potion", "minecraft:awkward");
        awkwardNbt.putString("Bottle", "REGULAR");
        FluidStack awkward1000 = new FluidStack(Fluids.WATER, 1000, awkwardNbt);

        MixingRecipe hybridRecipe = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/hybrid_offline_test"),
                List.of(Ingredient.of(Items.COPPER_INGOT)),
                List.of(FluidIngredient.fromFluid(Fluids.WATER, 1000)),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(awkward1000),
                HeatCondition.HEATED);

        BasinWorldFixture world = new BasinWorldFixture(List.of(hybridRecipe));
        MechanicalMixerBlockEntity mixer = world.attachMixer(64.0F, false);

        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);
        ItemStack copper = new ItemStack(Items.COPPER_INGOT, 1);
        ItemStack waterToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1000));

        // 场景 A：玩家离线（player == null），原存储可接收无玩家内部写回 -> 成品物品与流体凭据均无损回仓且不二次退料
        CreateMixerBatchDelegate delegateA = new CreateMixerBatchDelegate();
        delegateA.setTestFluidTokenItem(tokenItem);
        delegateA.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegateA.prepare(world.player, hybridRecipe.getId(), OVERWORLD, OPERATOR_POS).state());
        assertTrue(delegateA.startPreparedOperation(world.player, List.of(copper, waterToken), sharedLedger));

        world.inputInv.setStackInSlot(0, ItemStack.EMPTY);
        world.inputFluids.drain(1000, IFluidHandler.FluidAction.EXECUTE);
        world.outputInv.setStackInSlot(0, new ItemStack(Items.GOLD_INGOT, 2));
        world.outputFluids.fill(awkward1000.copy(), IFluidHandler.FluidAction.EXECUTE);
        mixer.running = true;
        world.playerOnline = false;
        world.acceptOfflineInsert = true;

        try (MockedStatic<Containers> containers = mockStatic(Containers.class);
             MockedStatic<ItemHandlerHelper> giver = mockStatic(ItemHandlerHelper.class)) {
            delegateA.recover(null, "offline cancel");

            assertTrue(delegateA.failureRecoveredInputs() == null || delegateA.failureRecoveredInputs().isEmpty());
            assertTrue(world.outputInv.isEmpty());
            assertTrue(world.outputFluids.isEmpty());
            assertEquals(2, world.deliveredOffline.size());
            assertTrue(world.deliveredOffline.stream().anyMatch(s -> s.is(Items.GOLD_INGOT) && s.getCount() == 2));
            assertTrue(world.deliveredOffline.stream().anyMatch(s ->
                    FluidTokenItem.isToken(s)
                            && FluidTokenItem.fluid(s).getAmount() == 1000
                            && FluidTokenItem.fluid(s).getTag() != null
                            && "minecraft:awkward".equals(FluidTokenItem.fluid(s).getTag().getString("Potion"))));
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
            containers.verify(() -> Containers.dropItemStack(any(), anyDouble(), anyDouble(), anyDouble(), any()), never());
            giver.verify(() -> ItemHandlerHelper.giveItemToPlayer(any(), any()), never());
        }

        // 场景 B：玩家离线且存储拒收/满 -> 普通物品安全掉落至 BASIN_POS，流体凭据走 CraftFluidRecovery 绝不裸掉
        world.playerOnline = true;
        mixer.running = false;
        CreateMixerBatchDelegate delegateB = new CreateMixerBatchDelegate();
        delegateB.setTestFluidTokenItem(tokenItem);
        delegateB.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegateB.prepare(world.player, hybridRecipe.getId(), OVERWORLD, OPERATOR_POS).state());
        assertTrue(delegateB.startPreparedOperation(world.player, List.of(copper, waterToken), sharedLedger));

        world.inputInv.setStackInSlot(0, ItemStack.EMPTY);
        world.inputFluids.drain(1000, IFluidHandler.FluidAction.EXECUTE);
        world.outputInv.setStackInSlot(0, new ItemStack(Items.GOLD_INGOT, 2));
        world.outputFluids.fill(awkward1000.copy(), IFluidHandler.FluidAction.EXECUTE);
        world.playerOnline = false;
        world.acceptOfflineInsert = false;

        try (MockedStatic<CraftFluidRecovery> recovery = mockStatic(CraftFluidRecovery.class);
             MockedStatic<Containers> containers = mockStatic(Containers.class);
             MockedStatic<ItemHandlerHelper> giver = mockStatic(ItemHandlerHelper.class)) {
            delegateB.recover(null, "offline full storage cancel");

            containers.verify(() -> Containers.dropItemStack(
                    eq(world.level),
                    eq(BASIN_POS.getX() + 0.5D),
                    eq(BASIN_POS.getY() + 0.5D),
                    eq(BASIN_POS.getZ() + 0.5D),
                    argThat(s -> s.is(Items.GOLD_INGOT) && s.getCount() == 2)));
            containers.verify(() -> Containers.dropItemStack(
                    any(), anyDouble(), anyDouble(), anyDouble(), argThat(FluidTokenItem::isToken)), never());
            recovery.verify(() -> CraftFluidRecovery.retainToEndpoint(
                    eq(world.server),
                    eq(world.playerUuid),
                    eq(null),
                    argThat(s -> FluidTokenItem.isToken(s)
                            && FluidTokenItem.fluid(s).getAmount() == 1000
                            && FluidTokenItem.fluid(s).getTag() != null
                            && "minecraft:awkward".equals(FluidTokenItem.fluid(s).getTag().getString("Potion"))),
                    eq(world.endpoint)));
            giver.verify(() -> ItemHandlerHelper.giveItemToPlayer(any(), any()), never());
            assertTrue(world.outputInv.isEmpty());
            assertTrue(world.outputFluids.isEmpty());
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
        }

        // 场景 C：玩家离线且 BASIN_POS 区块在取消时已卸载 -> 严禁强加载或向未加载坐标掉落，锁仍安全释放
        world.playerOnline = true;
        CreateMixerBatchDelegate delegateC = new CreateMixerBatchDelegate();
        delegateC.setTestFluidTokenItem(tokenItem);
        delegateC.setStorageEndpoint(world.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegateC.prepare(world.player, hybridRecipe.getId(), OVERWORLD, OPERATOR_POS).state());
        assertTrue(delegateC.startPreparedOperation(world.player, List.of(copper, waterToken), sharedLedger));

        world.outputInv.setStackInSlot(0, new ItemStack(Items.GOLD_INGOT, 2));
        world.playerOnline = false;
        when(world.level.isLoaded(BASIN_POS)).thenReturn(false);

        try (MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            delegateC.recover(null, "basin unloaded during offline cancel");
            containers.verify(() -> Containers.dropItemStack(any(), anyDouble(), anyDouble(), anyDouble(), any()), never());
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
        }
    }

    @Test
    void protectionPermissionDeniesOperatorOrBasinInPrepareAndRevalidatesBeforeStart() {
        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        BasinWorldFixture world = new BasinWorldFixture(List.of(brass));
        world.attachMixer(64.0F, false);

        AtomicBoolean allowOperator = new AtomicBoolean(false);
        AtomicBoolean allowBasin = new AtomicBoolean(true);
        protectionMock.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenAnswer(inv -> {
            BlockPos queried = inv.getArgument(2);
            if (OPERATOR_POS.equals(queried)) return allowOperator.get();
            if (BASIN_POS.equals(queried)) return allowBasin.get();
            return true;
        });

        CreateMixerBatchDelegate delegate = new CreateMixerBatchDelegate();
        delegate.setStorageEndpoint(world.endpoint);

        // 1) 操作机无权限 -> FATAL 且不留任何锁
        IBatchDelegate.PreparationResult deniedOp = delegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.FATAL, deniedOp.state());
        assertEquals("rsi.create.error.structure", messageKey(deniedOp));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        // 2) 操作机有权限、工作盆无权限 -> FATAL 且不留任何锁
        allowOperator.set(true);
        allowBasin.set(false);
        IBatchDelegate.PreparationResult deniedBasin = delegate.prepare(
                world.player, brass.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.FATAL, deniedBasin.state());
        assertEquals("rsi.create.error.structure", messageKey(deniedBasin));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        // 3) 均允许 -> READY 并持有双锁；投料前撤销工作盆权限 -> 拒绝投料且盆内零污染
        allowBasin.set(true);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(world.player, brass.getId(), OVERWORLD, OPERATOR_POS).state());
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

        allowBasin.set(false);
        assertFalse(delegate.validateExecutionContext(world.player));
        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);
        assertFalse(delegate.startPreparedOperation(
                world.player,
                List.of(new ItemStack(Items.COPPER_INGOT), new ItemStack(Items.IRON_INGOT)),
                sharedLedger));
        assertTrue(world.inputInv.isEmpty());

        delegate.releasePreparationResources();
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
    }

    @Test
    void locksOperatorAndBasinRetainsLoadedChunksAndClearsAllOnServerStop() {
        CompactingRecipe ironBlock = CreateBasinRecipesTest.mockCompacting(
                new ResourceLocation("create", "compacting/iron_block"),
                List.of(Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_BLOCK), 1.0F)),
                List.of(),
                HeatCondition.NONE);

        BasinWorldFixture world = new BasinWorldFixture(List.of(ironBlock));
        world.attachPress(32.0F, false);

        CreateCompactingBatchDelegate pressDelegate = new CreateCompactingBatchDelegate();
        pressDelegate.setStorageEndpoint(world.endpoint);

        // 1) 若外部任务（如序列装配或单件压制）独占了操作机 OPERATOR_POS，压实委托必须被跨 ModType 互斥拦截
        Object otherOwner = new Object();
        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD, OPERATOR_POS, otherOwner));
        IBatchDelegate.PreparationResult operatorBusy = pressDelegate.prepare(
                world.player, ironBlock.getId(), OVERWORLD, OPERATOR_POS);
        assertEquals(IBatchDelegate.PreparationState.RETRY, operatorBusy.state());
        assertEquals("rsi.create.error.workstation_busy", messageKey(operatorBusy));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
        CreateWorkstationLocks.releaseAllByOwner(otherOwner);

        // 2) 热源位置 HEAT_POS 未加载时，准备阶段安全返回 chunk_unloaded，绝不强加载区块
        when(world.level.isLoaded(HEAT_POS)).thenReturn(false);
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            IBatchDelegate.PreparationResult unloadedHeat = pressDelegate.prepare(
                    world.player, ironBlock.getId(), OVERWORLD, OPERATOR_POS);
            assertEquals(IBatchDelegate.PreparationState.RETRY, unloadedHeat.state());
            assertEquals("rsi.create.error.chunk_unloaded", messageKey(unloadedHeat));
            tickets.verify(() -> ForcedChunkTicketManager.retain(any(), any()), never());
        }
        when(world.level.isLoaded(HEAT_POS)).thenReturn(true);

        // 3) 全部已加载：准备锁住 [OPERATOR_POS, BASIN_POS]，启动保活 [OPERATOR_POS, BASIN_POS, HEAT_POS]，
        //    停服清理 CreateMultiMachineLifecycle.clearAllOnServerStop() 释放全部锁与区块票据
        assertEquals(List.of(BASIN_POS, HEAT_POS), pressDelegate.additionalChunkPositions(world.level, OPERATOR_POS));
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            tickets.when(() -> ForcedChunkTicketManager.retain(any(), any())).thenReturn(true);
            tickets.when(() -> ForcedChunkTicketManager.release(any(), any())).thenReturn(true);

            assertEquals(IBatchDelegate.PreparationState.READY,
                    pressDelegate.prepare(world.player, ironBlock.getId(), OVERWORLD, OPERATOR_POS).state());
            assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
            assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));

            ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
            when(sharedLedger.storageEndpoint()).thenReturn(world.endpoint);
            assertTrue(pressDelegate.startPreparedOperation(
                    world.player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
            tickets.verify(() -> ForcedChunkTicketManager.retain(eq(world.level), eq(OPERATOR_POS)));

            CreateMultiMachineLifecycle.clearAllOnServerStop();
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, OPERATOR_POS));
            assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, BASIN_POS));
            tickets.verify(() -> ForcedChunkTicketManager.release(eq(world.level), eq(OPERATOR_POS)));
        }
    }

    @Test
    void partialPlacementFailureRollsBackItemsAndFluidsAtomically() {
        Item tokenItem = testFluidToken();
        BasinWorldFixture world = new BasinWorldFixture(List.of());

        // 模拟流体罐 SIMULATE 通过但 EXECUTE 仅写入 0 mB 的并发异常场景
        IFluidHandler failingTank = mock(IFluidHandler.class);
        when(failingTank.fill(any(FluidStack.class), eq(IFluidHandler.FluidAction.SIMULATE))).thenReturn(1000);
        when(failingTank.fill(any(FluidStack.class), eq(IFluidHandler.FluidAction.EXECUTE))).thenReturn(0);
        when(world.inputTankBehaviour.getCapability()).thenAnswer(inv -> LazyOptional.of(() -> failingTank));

        ItemStack copper = new ItemStack(Items.COPPER_INGOT, 2);
        ItemStack waterToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1000));
        List<ItemStack> materials = List.of(copper, waterToken);
        CreateBasinInventoryIO.PartitionedInputs partitioned =
                CreateBasinInventoryIO.validateAndPartitionInputs(materials);
        assertNotNull(partitioned);

        List<ItemStack> placedItems = new ArrayList<>();
        List<FluidStack> placedFluids = new ArrayList<>();
        List<ItemStack> remaining = new ArrayList<>(List.of(copper.copy(), waterToken.copy()));

        boolean placed = CreateBasinInventoryIO.placeIntoBasin(
                world.basin,
                partitioned,
                placedItems,
                placedFluids,
                remaining,
                (index, count) -> {
                    ItemStack cur = remaining.get(index);
                    if (count >= cur.getCount()) {
                        remaining.set(index, ItemStack.EMPTY);
                    } else {
                        cur.shrink(count);
                    }
                },
                tokenItem);

        assertFalse(placed);
        assertTrue(world.inputInv.isEmpty(), "已放入的铜锭必须被原子抽回");
        assertTrue(placedItems.isEmpty());
        assertTrue(placedFluids.isEmpty());
        int remainingCopper = remaining.stream()
                .filter(s -> s.is(Items.COPPER_INGOT))
                .mapToInt(ItemStack::getCount)
                .sum();
        assertEquals(2, remainingCopper);
        assertTrue(remaining.stream().anyMatch(s ->
                FluidTokenItem.isToken(s) && FluidTokenItem.fluid(s).getAmount() == 1000));
    }
}
