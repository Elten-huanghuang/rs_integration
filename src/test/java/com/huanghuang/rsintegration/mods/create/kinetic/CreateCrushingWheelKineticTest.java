package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.loadbalancer.ParallelCraftGroup;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.simibubi.create.content.kinetics.crusher.AbstractCrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelBlockEntity;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingInventory;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.wrapper.RecipeWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests Create 6.0.8 Crushing Wheels ({@code create:crushing} + {@code create:milling} fallback):
 * CRUSHING -> MILLING priority, shadowing block, root pos normalization & paired wheel validation,
 * zero {@code insertItem(..., true)} calls, pre-eject slot 1..31 interception, bypass-tagged
 * fallback entity filter, and safe unconsumed rollback.
 */
class CreateCrushingWheelKineticTest extends BootstrapTest {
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

    /**
     * Direct lightweight subclass avoiding Mockito's annotation scan on
     * {@code CrushingWheelBlockEntity}'s {@code @Mod.EventBusSubscriber}.
     */
    private static final class StubCrushingWheelBE extends CrushingWheelBlockEntity {
        float testSpeed;
        boolean testOverStressed;

        @SuppressWarnings("unchecked")
        StubCrushingWheelBE(BlockPos pos, BlockState state, float speed, boolean overStressed) {
            super((BlockEntityType<?>) mock(BlockEntityType.class), pos, state);
            this.testSpeed = speed;
            this.testOverStressed = overStressed;
        }

        @Override
        public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
            // No-op in headless unit tests.
        }

        @Override
        public float getSpeed() {
            return testSpeed;
        }

        @Override
        public boolean isOverStressed() {
            return testOverStressed;
        }
    }

    private static CrushingRecipe mockCrushingRecipe(
            ResourceLocation id, ItemStack input, List<ProcessingOutput> outputs, int duration) {
        CrushingRecipe recipe = mock(CrushingRecipe.class);
        NonNullList<Ingredient> ingredients = NonNullList.create();
        ingredients.add(Ingredient.of(input));
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(ingredients);
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
        when(recipe.getRollableResults()).thenReturn(outputs);
        when(recipe.getFluidResults()).thenReturn(NonNullList.create());
        when(recipe.getProcessingDuration()).thenReturn(duration);
        when(recipe.matches(any(), any())).thenAnswer(inv -> {
            var wrapper = inv.getArgument(0, RecipeWrapper.class);
            return wrapper != null && ItemStack.isSameItem(wrapper.getItem(0), input);
        });
        return recipe;
    }

    private static MillingRecipe mockMillingRecipe(
            ResourceLocation id, ItemStack input, List<ProcessingOutput> outputs, int duration) {
        MillingRecipe recipe = mock(MillingRecipe.class);
        NonNullList<Ingredient> ingredients = NonNullList.create();
        ingredients.add(Ingredient.of(input));
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(ingredients);
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
        when(recipe.getRollableResults()).thenReturn(outputs);
        when(recipe.getFluidResults()).thenReturn(NonNullList.create());
        when(recipe.getProcessingDuration()).thenReturn(duration);
        when(recipe.matches(any(), any())).thenAnswer(inv -> {
            var wrapper = inv.getArgument(0, RecipeWrapper.class);
            return wrapper != null && ItemStack.isSameItem(wrapper.getItem(0), input);
        });
        return recipe;
    }

    @Test
    void crushingTakesPriorityOverMillingAndFallsBackWhenNoCrushingMatches() {
        CrushingRecipe cobbleCrushing = mockCrushingRecipe(
                new ResourceLocation("create", "crushing/cobblestone"),
                new ItemStack(Items.COBBLESTONE),
                List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL), 1.0F)),
                250);
        MillingRecipe cobbleMilling = mockMillingRecipe(
                new ResourceLocation("create", "milling/cobblestone"),
                new ItemStack(Items.COBBLESTONE),
                List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL), 1.0F)),
                250);
        MillingRecipe wheatMilling = mockMillingRecipe(
                new ResourceLocation("create", "milling/wheat"),
                new ItemStack(Items.WHEAT),
                List.of(new ProcessingOutput(new ItemStack(Items.BREAD), 1.0F)),
                150);

        // Same input: CRUSHING wins over MILLING.
        Optional<AbstractCrushingRecipe> cobbleResolved = CreateCrushingWheelSupport.resolvePriority(
                List.of(cobbleCrushing), List.of(cobbleMilling, wheatMilling),
                new ItemStack(Items.COBBLESTONE), null);
        assertTrue(cobbleResolved.isPresent());
        assertEquals(cobbleCrushing.getId(), cobbleResolved.get().getId());

        // Attempting to execute the shadowed MillingRecipe must report SHADOWED_BY_OTHER_RECIPE.
        var shadowCheck = CreateCrushingWheelSupport.verifyTargetSelection(cobbleResolved, cobbleMilling.getId());
        assertEquals(CreateCrushingWheelSupport.SelectionStatus.SHADOWED_BY_OTHER_RECIPE, shadowCheck.status());

        // Input with no CRUSHING recipe falls back cleanly to MILLING.
        Optional<AbstractCrushingRecipe> wheatResolved = CreateCrushingWheelSupport.resolvePriority(
                List.of(cobbleCrushing), List.of(cobbleMilling, wheatMilling),
                new ItemStack(Items.WHEAT), null);
        assertTrue(wheatResolved.isPresent());
        assertEquals(wheatMilling.getId(), wheatResolved.get().getId());
        assertTrue(CreateCrushingWheelSupport.verifyTargetSelection(wheatResolved, wheatMilling.getId()).matched());

        // Unmatched input reports NO_MATCH (prevents item destruction!).
        Optional<AbstractCrushingRecipe> none = CreateCrushingWheelSupport.resolvePriority(
                List.of(cobbleCrushing), List.of(cobbleMilling),
                new ItemStack(Items.DIAMOND), null);
        assertEquals(CreateCrushingWheelSupport.SelectionStatus.NO_MATCH,
                CreateCrushingWheelSupport.verifyTargetSelection(none, cobbleCrushing.getId()).status());
    }

    @Test
    void rootPosResolutionAndPairedWheelValidation() {
        BlockPos wheelLeft = new BlockPos(0, 64, 0);
        BlockPos ctrlPos = new BlockPos(1, 64, 0);
        BlockPos wheelRight = new BlockPos(2, 64, 0);

        CrushingWheelBlock wheelBlock = mock(CrushingWheelBlock.class);
        CrushingWheelControllerBlock ctrlBlock = mock(CrushingWheelControllerBlock.class);
        BlockState wheelState = mock(BlockState.class);
        when(wheelState.getBlock()).thenReturn(wheelBlock);
        when(wheelState.getValue(CrushingWheelBlock.AXIS)).thenReturn(Direction.Axis.Z);

        BlockState validCtrlState = mock(BlockState.class);
        when(validCtrlState.getBlock()).thenReturn(ctrlBlock);
        when(validCtrlState.getValue(CrushingWheelControllerBlock.VALID)).thenReturn(true);

        StubCrushingWheelBE leftBe = new StubCrushingWheelBE(wheelLeft, wheelState, 64.0F, false);
        StubCrushingWheelBE rightBe = new StubCrushingWheelBE(wheelRight, wheelState, -64.0F, false);
        CrushingWheelControllerBlockEntity ctrlBe = mock(CrushingWheelControllerBlockEntity.class);
        ctrlBe.crushingspeed = 1.28F;

        Level level = mock(Level.class);
        when(level.isLoaded(any())).thenReturn(true);
        when(level.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());
        when(level.getBlockState(wheelLeft)).thenReturn(wheelState);
        when(level.getBlockState(wheelRight)).thenReturn(wheelState);
        when(level.getBlockState(ctrlPos)).thenReturn(validCtrlState);
        when(level.getBlockEntity(wheelLeft)).thenReturn(leftBe);
        when(level.getBlockEntity(wheelRight)).thenReturn(rightBe);
        when(level.getBlockEntity(ctrlPos)).thenReturn(ctrlBe);

        // Clicking either wheel or center controller normalizes to ctrlPos.
        assertEquals(ctrlPos, CreateCrushingWheelSupport.resolveCanonicalControllerPos(
                level, wheelLeft, wheelBlock, wheelBlock.getClass().getName()));
        assertEquals(ctrlPos, CreateCrushingWheelSupport.resolveCanonicalControllerPos(
                level, wheelRight, wheelBlock, wheelBlock.getClass().getName()));
        assertEquals(ctrlPos, CreateCrushingWheelSupport.resolveCanonicalControllerPos(
                level, ctrlPos, ctrlBlock, ctrlBlock.getClass().getName()));
        assertNull(CreateCrushingWheelSupport.validateBindingTarget(level, ctrlPos));

        // Same-direction spin fails validation!
        rightBe.testSpeed = 64.0F;
        Component sameDirError = CreateCrushingWheelSupport.validateBindingTarget(level, ctrlPos);
        assertNotNull(sameDirError);
        assertTrue(sameDirError.toString().contains("rsi.create.error.crushing_invalid_pair"));

        // VALID == false fails validation even with opposite spin!
        rightBe.testSpeed = -64.0F;
        when(validCtrlState.getValue(CrushingWheelControllerBlock.VALID)).thenReturn(false);
        assertNotNull(CreateCrushingWheelSupport.validateBindingTarget(level, ctrlPos));

        // Ambiguous middle wheel shared by 2 valid controllers is rejected with actionable error.
        when(validCtrlState.getValue(CrushingWheelControllerBlock.VALID)).thenReturn(true);
        BlockPos secondCtrlPos = new BlockPos(3, 64, 0);
        BlockPos thirdWheel = new BlockPos(4, 64, 0);
        StubCrushingWheelBE thirdBe = new StubCrushingWheelBE(thirdWheel, wheelState, 64.0F, false);
        CrushingWheelControllerBlockEntity secondCtrlBe = mock(CrushingWheelControllerBlockEntity.class);
        secondCtrlBe.crushingspeed = 1.28F;
        when(level.getBlockState(secondCtrlPos)).thenReturn(validCtrlState);
        when(level.getBlockState(thirdWheel)).thenReturn(wheelState);
        when(level.getBlockEntity(secondCtrlPos)).thenReturn(secondCtrlBe);
        when(level.getBlockEntity(thirdWheel)).thenReturn(thirdBe);

        assertEquals(wheelRight, CreateCrushingWheelSupport.resolveCanonicalControllerPos(
                level, wheelRight, wheelBlock, wheelBlock.getClass().getName()));
        Component ambiguousErr = CreateCrushingWheelSupport.validateBindingTarget(level, wheelRight);
        assertNotNull(ambiguousErr);
        assertTrue(ambiguousErr.toString().contains("rsi.create.error.crushing_ambiguous_wheel"));
    }

    @Test
    void boundsWholeStacksByEveryCandidateAndWorstCaseDrops() {
        ProcessingInventory inventory = new ProcessingInventory(stack -> {});
        ResourceLocation id = new ResourceLocation("create", "crushing/test");
        var gravel = new ItemStack(Items.GRAVEL);
        var spec = new IngredientSpec(Ingredient.of(gravel), 1);
        var sand = new ProcessingOutput(new ItemStack(Items.SAND), 1.0F);
        var tool = new ProcessingOutput(new ItemStack(Items.IRON_AXE), 0.001F);
        var crushing = mockCrushingRecipe(id, gravel, List.of(sand, tool), 100);
        assertEquals(30, CreateCrushingWheelSupport.batchCapacity(inventory, crushing, List.of(spec)),
                "即使斧头全部掉落，也要为沙子保留一格");
        var fullStack = new ProcessingOutput(new ItemStack(Items.SAND, 64), 1.0F);
        when(crushing.getRollableResults()).thenReturn(List.of(fullStack, tool));
        assertEquals(15, CreateCrushingWheelSupport.batchCapacity(inventory, crushing, List.of(spec)));
        when(crushing.getRollableResults()).thenReturn(List.of());
        assertEquals(1, CreateCrushingWheelSupport.batchCapacity(inventory, crushing, List.of(spec)));
        var milling = mockMillingRecipe(id, gravel, List.of(sand), 100);
        assertEquals(64, CreateCrushingWheelSupport.batchCapacity(inventory, milling, List.of(spec)));
        var limited = new IngredientSpec(Ingredient.of(Items.GRAVEL, Items.SNOWBALL), 1);
        assertEquals(16, CreateCrushingWheelSupport.batchCapacity(inventory, milling, List.of(limited)));
        var returning = new IngredientSpec(Ingredient.of(Items.GRAVEL, Items.HONEY_BOTTLE), 1);
        assertEquals(1, CreateCrushingWheelSupport.batchCapacity(inventory, milling, List.of(returning)));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 64})
    void delegateNeverCallsSimulateInsertInterceptsBeforeEjectAndRollsBackSafely(int count) {
        BlockPos wheelLeft = new BlockPos(0, 64, 0);
        BlockPos ctrlPos = new BlockPos(1, 64, 0);
        BlockPos wheelRight = new BlockPos(2, 64, 0);

        ResourceLocation crushingId = new ResourceLocation("create", "crushing/gravel");
        CrushingRecipe gravelCrushing = mockCrushingRecipe(
                crushingId,
                new ItemStack(Items.GRAVEL),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.SAND, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.10F)),
                250);
        ResourceLocation shadowedMillingId = new ResourceLocation("create", "milling/gravel");
        MillingRecipe shadowedMilling = mockMillingRecipe(
                shadowedMillingId,
                new ItemStack(Items.GRAVEL),
                List.of(new ProcessingOutput(new ItemStack(Items.SAND, 1), 1.0F)),
                250);

        CrushingWheelBlock wheelBlock = mock(CrushingWheelBlock.class);
        CrushingWheelControllerBlock ctrlBlock = mock(CrushingWheelControllerBlock.class);
        BlockState wheelState = mock(BlockState.class);
        when(wheelState.getBlock()).thenReturn(wheelBlock);
        when(wheelState.getValue(CrushingWheelBlock.AXIS)).thenReturn(Direction.Axis.Z);
        BlockState ctrlState = mock(BlockState.class);
        when(ctrlState.getBlock()).thenReturn(ctrlBlock);
        when(ctrlState.getValue(CrushingWheelControllerBlock.VALID)).thenReturn(true);
        when(ctrlState.hasProperty(CrushingWheelControllerBlock.FACING)).thenReturn(true);
        when(ctrlState.getValue(CrushingWheelControllerBlock.FACING)).thenReturn(Direction.DOWN);

        StubCrushingWheelBE leftBe = new StubCrushingWheelBE(wheelLeft, wheelState, 128.0F, false);
        StubCrushingWheelBE rightBe = new StubCrushingWheelBE(wheelRight, wheelState, -128.0F, false);

        AtomicInteger simulateCalls = new AtomicInteger(0);
        ProcessingInventory spyInventory = new ProcessingInventory(stack -> {
            // Mirror Create's itemInserted callback!
        }) {
            @Override
            public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (simulate) simulateCalls.incrementAndGet();
                return super.insertItem(slot, stack, simulate);
            }
        };

        CrushingWheelControllerBlockEntity ctrlBe = mock(CrushingWheelControllerBlockEntity.class);
        ctrlBe.inventory = spyInventory;
        ctrlBe.crushingspeed = 2.56F;
        when(ctrlBe.getBlockPos()).thenReturn(ctrlPos);
        when(ctrlBe.isRemoved()).thenReturn(false);
        when(ctrlBe.isOccupied()).thenAnswer(inv -> !spyInventory.isEmpty());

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
        when(level.getBlockState(wheelLeft)).thenReturn(wheelState);
        when(level.getBlockState(wheelRight)).thenReturn(wheelState);
        when(level.getBlockState(ctrlPos)).thenReturn(ctrlState);
        when(level.getBlockEntity(wheelLeft)).thenReturn(leftBe);
        when(level.getBlockEntity(wheelRight)).thenReturn(rightBe);
        when(level.getBlockEntity(ctrlPos)).thenReturn(ctrlBe);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.getGameTime()).thenReturn(200L);
        doReturn(Optional.of(gravelCrushing)).when(manager).byKey(crushingId);
        doReturn(Optional.of(shadowedMilling)).when(manager).byKey(shadowedMillingId);
        doReturn(List.of(gravelCrushing, shadowedMilling)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 1) Shadowed MillingRecipe must be blocked BEFORE consuming materials!
        CreateCrushingWheelBatchDelegate shadowedDelegate = new CreateCrushingWheelBatchDelegate();
        shadowedDelegate.setStorageEndpoint(endpoint);
        IBatchDelegate.PreparationResult shadowedPrep = shadowedDelegate.prepare(
                player, shadowedMillingId, overworld.location(), ctrlPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, shadowedPrep.state());
        assertNotNull(shadowedPrep.userMessage());
        assertTrue(shadowedPrep.userMessage().toString().contains("rsi.create.error.crushing_recipe_conflict"));
        assertEquals(0, simulateCalls.get());

        // 2) Happy path CrushingRecipe: 0 simulate calls, real progress, pre-eject slot 1..31 interception!
        CreateCrushingWheelBatchDelegate delegate = new CreateCrushingWheelBatchDelegate();
        delegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(player, crushingId, overworld.location(), ctrlPos).state());
        assertEquals(64, delegate.preferredParallelBatchSize(128, 1));
        assertEquals(33, delegate.preferredParallelBatchSize(65, 2));
        assertThrows(IllegalArgumentException.class, () -> delegate.prepareGraphBatch(65));
        assertTrue(spyInventory.isEmpty());
        if (count > 1) delegate.prepareGraphBatch(count);
        assertTrue(delegate.startPreparedOperation(player, List.of(new ItemStack(Items.GRAVEL, count)), sharedLedger));
        assertEquals(0, simulateCalls.get(), "MUST NEVER call ProcessingInventory.insertItem(..., true)!");
        assertEquals(Items.GRAVEL, spyInventory.getStackInSlot(0).getItem());
        assertEquals(count, spyInventory.getStackInSlot(0).getCount());
        assertEquals(250.0F, spyInventory.recipeDuration);

        // Mid-processing observation.
        spyInventory.remainingTime = 125.0F;
        spyInventory.appliedRecipe = false;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(level).phase());
        assertEquals(MachineCycleProgress.of(125, 250), delegate.monitorCycleProgress());

        // Apply triggered: outputs in slots 1..31, remainingTime = 15f > step (10.24f) -> still WORKING!
        spyInventory.clear();
        spyInventory.setStackInSlot(1, new ItemStack(Items.SAND, count));
        spyInventory.setStackInSlot(2, new ItemStack(Items.FLINT, 1));
        spyInventory.appliedRecipe = true;
        spyInventory.recipeDuration = 250.0F;
        spyInventory.remainingTime = 15.0F;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(level).phase());
        assertFalse(spyInventory.isEmpty());

        // Next tick: remainingTime = 4.76f <= step (10.24f) -> MUST intercept slots 1..31 BEFORE ejection!
        spyInventory.remainingTime = 4.76F;
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(level).phase());
        assertTrue(spyInventory.isEmpty(), "Inventory must be cleared upon interception to guarantee 0-drop!");

        var collection = new OperationLifecycle(delegate).collect(player, count, List::of);
        assertNotNull(collection.settlement());
        assertTrue(collection.settlement().complete());
        List<ItemStack> outputs = collection.stacks();
        assertEquals(count, outputs.get(0).getCount());
        assertEquals(1, outputs.get(1).getCount(), "只移交实际掉落的一块燧石");
        assertEquals(2, outputs.size());
        assertEquals(Items.SAND, outputs.get(0).getItem());
        assertEquals(Items.FLINT, outputs.get(1).getItem());
        delegate.cleanup(player);
        assertEquals(0, CreateWorkstationLocks.activeLockCount());

        // 3) Cancel BEFORE appliedRecipe: unconsumed slot 0 safely recovered!
        CreateCrushingWheelBatchDelegate cancelDelegate = new CreateCrushingWheelBatchDelegate();
        cancelDelegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelDelegate.prepare(player, crushingId, overworld.location(), ctrlPos).state());
        var type = ModType.CUSTOM_GUI;
        var machine = new BoundMachine(overworld.location(), ctrlPos, type, null);
        var group = new ParallelCraftGroup(List.of(machine), type, crushingId, player,
                count, false, cancelDelegate.concurrencyCapabilities(), endpoint,
                1, ignored -> cancelDelegate, cancelDelegate);
        var pool = new CountedOperationMaterials.Pool().add(
                CountedOperationMaterials.Origin.INITIAL, new ItemStack(Items.GRAVEL), count);
        group.setCountedOperationMaterials(group.materialBuilder()
                .add(group.materialPlan().entries().get(0), pool).build());
        assertTrue(group.start(OperationStartContext.chainReserved(player, sharedLedger,
                MaterialPlan.none(), List.of(), InputBufferPlan.none())));
        assertEquals(count, group.getRunningOperations());
        assertEquals(count, spyInventory.getStackInSlot(0).getCount());
        spyInventory.remainingTime = 180.0F;
        spyInventory.appliedRecipe = false;

        group.recover(player, "cancelled");
        assertTrue(spyInventory.isEmpty());
        List<ItemStack> recovered = group.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertEquals(Items.GRAVEL, recovered.get(0).getItem());
        assertEquals(count, recovered.get(0).getCount());

        // 任务准备后外部输入先占用槽 0，启动失败不得动外来的材料。
        var blocked = new CreateCrushingWheelBatchDelegate();
        blocked.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                blocked.prepare(player, crushingId, overworld.location(), ctrlPos).state());
        blocked.prepareGraphBatch(count);
        spyInventory.setStackInSlot(0, new ItemStack(Items.STONE, 5));
        assertFalse(blocked.startPreparedOperation(player, List.of(new ItemStack(Items.GRAVEL, count)), sharedLedger));
        blocked.recover(player, "occupied");
        assertEquals(5, spyInventory.getStackInSlot(0).getCount());
        assertEquals(Items.STONE, spyInventory.getStackInSlot(0).getItem());
        assertEquals(1, blocked.failureRecoveredInputs().size());
        assertEquals(count, blocked.failureRecoveredInputs().get(0).getCount());
        assertEquals(0, CreateWorkstationLocks.activeLockCount());
        assertEquals(0, simulateCalls.get());
    }

    @Test
    void bypassTagFilterRejectsUntaggedAndForeignControllerEntities() {
        BlockPos ctrlPos = new BlockPos(5, 70, 5);
        BlockPos otherPos = new BlockPos(9, 70, 9);

        ItemEntity matching = mock(ItemEntity.class);
        CompoundTag matchTag = new CompoundTag();
        matchTag.put(CreateCrushingWheelSupport.BYPASS_NBT_KEY, NbtUtils.writeBlockPos(ctrlPos));
        when(matching.getPersistentData()).thenReturn(matchTag);

        ItemEntity foreign = mock(ItemEntity.class);
        CompoundTag foreignTag = new CompoundTag();
        foreignTag.put(CreateCrushingWheelSupport.BYPASS_NBT_KEY, NbtUtils.writeBlockPos(otherPos));
        when(foreign.getPersistentData()).thenReturn(foreignTag);

        ItemEntity untagged = mock(ItemEntity.class);
        when(untagged.getPersistentData()).thenReturn(new CompoundTag());

        assertTrue(CreateCrushingWheelSupport.isTaggedForController(matching, ctrlPos));
        assertFalse(CreateCrushingWheelSupport.isTaggedForController(foreign, ctrlPos));
        assertFalse(CreateCrushingWheelSupport.isTaggedForController(untagged, ctrlPos));
    }

    @Test
    void crushingRecipeHandlerAndAllProbabilisticContract() {
        ModType crushingType = ModType.register(CreateModIds.ID_CRUSHING_WHEEL, new String[0],
                new String[]{"crushing_wheel"}, new String[]{CreateModIds.ID_CRUSHING_WHEEL});
        CreateCrushingRecipeHandler handler = new CreateCrushingRecipeHandler(crushingType);

        CrushingRecipe tuff = mockCrushingRecipe(
                new ResourceLocation("create", "crushing/tuff"),
                new ItemStack(Items.TUFF),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.FLINT), 0.25F),
                        new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 0.10F)),
                350);

        assertTrue(handler.canHandle(tuff));
        assertFalse(handler.supportsDeterministicProjection(tuff));
        assertEquals(ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT,
                handler.terminalMode(tuff));
        assertTrue(handler.usesFrozenTerminalPrefix(tuff));
    }

    @Test
    void crushingOfflineCancelSalvagesInterceptedOutputsRetainsCrossChunkAndEnforcesProtection() {
        // 故意跨区块边界布置：左轮在 chunk (0,0)，控制器与右轮在 chunk (1,0)
        BlockPos wheelLeft = new BlockPos(15, 64, 0);
        BlockPos ctrlPos = new BlockPos(16, 64, 0);
        BlockPos wheelRight = new BlockPos(17, 64, 0);

        ResourceLocation crushingId = new ResourceLocation("create", "crushing/gravel");
        CrushingRecipe gravelCrushing = mockCrushingRecipe(
                crushingId,
                new ItemStack(Items.GRAVEL),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.SAND, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.10F)),
                250);

        CrushingWheelBlock wheelBlock = mock(CrushingWheelBlock.class);
        CrushingWheelControllerBlock ctrlBlock = mock(CrushingWheelControllerBlock.class);
        BlockState wheelState = mock(BlockState.class);
        when(wheelState.getBlock()).thenReturn(wheelBlock);
        when(wheelState.getValue(CrushingWheelBlock.AXIS)).thenReturn(Direction.Axis.Z);
        BlockState ctrlState = mock(BlockState.class);
        when(ctrlState.getBlock()).thenReturn(ctrlBlock);
        when(ctrlState.getValue(CrushingWheelControllerBlock.VALID)).thenReturn(true);
        when(ctrlState.hasProperty(CrushingWheelControllerBlock.FACING)).thenReturn(true);
        when(ctrlState.getValue(CrushingWheelControllerBlock.FACING)).thenReturn(Direction.DOWN);

        StubCrushingWheelBE leftBe = new StubCrushingWheelBE(wheelLeft, wheelState, 128.0F, false);
        StubCrushingWheelBE rightBe = new StubCrushingWheelBE(wheelRight, wheelState, -128.0F, false);
        ProcessingInventory inventory = new ProcessingInventory(stack -> {});

        CrushingWheelControllerBlockEntity ctrlBe = mock(CrushingWheelControllerBlockEntity.class);
        ctrlBe.inventory = inventory;
        ctrlBe.crushingspeed = 2.56F;
        when(ctrlBe.getBlockPos()).thenReturn(ctrlPos);
        when(ctrlBe.isRemoved()).thenReturn(false);
        when(ctrlBe.isOccupied()).thenAnswer(inv -> !inventory.isEmpty());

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
        when(level.getBlockState(wheelLeft)).thenReturn(wheelState);
        when(level.getBlockState(wheelRight)).thenReturn(wheelState);
        when(level.getBlockState(ctrlPos)).thenReturn(ctrlState);
        when(level.getBlockEntity(wheelLeft)).thenReturn(leftBe);
        when(level.getBlockEntity(wheelRight)).thenReturn(rightBe);
        when(level.getBlockEntity(ctrlPos)).thenReturn(ctrlBe);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.getGameTime()).thenReturn(500L);
        doReturn(Optional.of(gravelCrushing)).when(manager).byKey(crushingId);
        doReturn(List.of(gravelCrushing)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 1) 配对粉碎轮无领地权限 -> prepare 返回 FATAL 且不占任何锁
        AtomicBoolean allowRightWheel = new AtomicBoolean(false);
        try (MockedStatic<ProtectionChecker> protection = mockStatic(ProtectionChecker.class)) {
            protection.when(() -> ProtectionChecker.canInteract(eq(player), eq(level), any(BlockPos.class)))
                    .thenAnswer(inv -> !wheelRight.equals(inv.getArgument(2)) || allowRightWheel.get());

            CreateCrushingWheelBatchDelegate denied = new CreateCrushingWheelBatchDelegate();
            denied.setStorageEndpoint(endpoint);
            assertEquals(IBatchDelegate.PreparationState.FATAL,
                    denied.prepare(player, crushingId, overworld.location(), ctrlPos).state());
            assertEquals(0, CreateWorkstationLocks.activeLockCount());

            // 放行后 prepare 成功并锁住全部 3 个方块；若 start 前权限被撤销，validateExecutionContext 必须拒绝！
            allowRightWheel.set(true);
            assertEquals(IBatchDelegate.PreparationState.READY,
                    denied.prepare(player, crushingId, overworld.location(), ctrlPos).state());
            assertTrue(CreateWorkstationLocks.isLocked(overworld.location(), ctrlPos));
            assertTrue(CreateWorkstationLocks.isLocked(overworld.location(), wheelLeft));
            assertTrue(CreateWorkstationLocks.isLocked(overworld.location(), wheelRight));

            allowRightWheel.set(false);
            assertFalse(denied.validateExecutionContext(player));
            assertFalse(denied.startPreparedOperation(
                    player, List.of(new ItemStack(Items.GRAVEL, 1)), sharedLedger));
            assertTrue(inventory.isEmpty());
            denied.cleanup(player);
            assertEquals(0, CreateWorkstationLocks.activeLockCount());
        }

        // 2) 跨区块粉碎轮同时保活 chunk (0,0) 与 chunk (1,0)，且在截获产物后即使方块消失 + 离线取消仍安全归还产物！
        List<ItemStack> recoveredToStorage = new ArrayList<>();
        when(endpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack stack = inv.getArgument(0);
            recoveredToStorage.add(stack.copy());
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
        });

        Set<String> forcedChunks = new LinkedHashSet<>();
        try (MockedStatic<ForgeChunkManager> chunkMgr = mockStatic(ForgeChunkManager.class)) {
            chunkMgr.when(() -> ForgeChunkManager.forceChunk(
                    eq(level), anyString(), any(BlockPos.class), anyInt(), anyInt(), anyBoolean(), anyBoolean()))
                    .thenAnswer(inv -> {
                        int cx = inv.getArgument(3);
                        int cz = inv.getArgument(4);
                        boolean add = inv.getArgument(5);
                        String chunkKey = cx + "," + cz;
                        if (add) forcedChunks.add(chunkKey);
                        else forcedChunks.remove(chunkKey);
                        return true;
                    });

            CreateCrushingWheelBatchDelegate delegate = new CreateCrushingWheelBatchDelegate();
            delegate.setStorageEndpoint(endpoint);
            assertEquals(IBatchDelegate.PreparationState.READY,
                    delegate.prepare(player, crushingId, overworld.location(), ctrlPos).state());
            delegate.prepareGraphBatch(32);
            assertTrue(delegate.startPreparedOperation(
                    player, List.of(new ItemStack(Items.GRAVEL, 32)), sharedLedger));
            assertEquals(Set.of("0,0", "1,0"), forcedChunks,
                    "跨区块边界的控制器与左轮必须独立保活两个区块而不互相覆盖");

            // 进入应用后截获窗口，将产物截获到内存缓冲
            inventory.clear();
            inventory.setStackInSlot(1, new ItemStack(Items.SAND, 32));
            inventory.setStackInSlot(2, new ItemStack(Items.FLINT, 1));
            inventory.appliedRecipe = true;
            inventory.remainingTime = 2.0F;
            assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(level).phase());
            assertTrue(inventory.isEmpty());

            // 模拟在交付前控制器方块被破坏，且玩家已离线（player == null）触发 recover
            when(level.getBlockEntity(ctrlPos)).thenReturn(null);
            delegate.recover(null, "offline cancel after interception and block break");

            assertEquals(2, recoveredToStorage.size(), "已截获到内存的产物在方块消失+离线取消时绝不可丢失");
            assertEquals(32, recoveredToStorage.get(0).getCount());
            assertEquals(Items.SAND, recoveredToStorage.get(0).getItem());
            assertEquals(Items.FLINT, recoveredToStorage.get(1).getItem());
            assertTrue(forcedChunks.isEmpty(), "取消清理后跨区块保活票据必须全部释放");
            assertEquals(0, CreateWorkstationLocks.activeLockCount());
        }

        // 3) 玩家离线且存储满时在 appliedRecipe == true 期间取消：截获并安全掉落于控制器坐标
        when(level.getBlockEntity(ctrlPos)).thenReturn(ctrlBe);
        CraftStorageEndpoint fullEndpoint = mock(CraftStorageEndpoint.class);
        when(fullEndpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack stack = inv.getArgument(0);
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, stack.copy());
        });
        when(sharedLedger.storageEndpoint()).thenReturn(fullEndpoint);

        CreateCrushingWheelBatchDelegate offlineDrop = new CreateCrushingWheelBatchDelegate();
        offlineDrop.setStorageEndpoint(fullEndpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                offlineDrop.prepare(player, crushingId, overworld.location(), ctrlPos).state());
        assertTrue(offlineDrop.startPreparedOperation(
                player, List.of(new ItemStack(Items.GRAVEL, 1)), sharedLedger));
        inventory.clear();
        inventory.setStackInSlot(1, new ItemStack(Items.SAND, 1));
        inventory.appliedRecipe = true;
        inventory.remainingTime = 18.0F;

        try (MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            offlineDrop.recover(null, "offline cancel during applied phase");
            assertTrue(inventory.isEmpty());
            containers.verify(() -> Containers.dropItemStack(
                    eq(level), eq(16.5D), eq(64.5D), eq(0.5D),
                    argThat(s -> s.getItem() == Items.SAND && s.getCount() == 1)));
            assertEquals(0, CreateWorkstationLocks.activeLockCount());
        }
    }

    @Test
    void highSpeed256RpmBypassEjectWithoutSeeingSawAppliedCompletesAndIgnoresPreExistingEntities() {
        BlockPos wheelLeft = new BlockPos(0, 68, 0);
        BlockPos ctrlPos = new BlockPos(1, 68, 0);
        BlockPos wheelRight = new BlockPos(2, 68, 0);

        ResourceLocation blazeId = new ResourceLocation("create", "crushing/blaze_rod");
        CrushingRecipe blazeCrushing = mockCrushingRecipe(
                blazeId,
                new ItemStack(Items.BLAZE_ROD),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.BLAZE_POWDER, 3), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.BLAZE_POWDER, 3), 0.25F)),
                100);

        CrushingWheelBlock wheelBlock = mock(CrushingWheelBlock.class);
        CrushingWheelControllerBlock ctrlBlock = mock(CrushingWheelControllerBlock.class);
        BlockState wheelState = mock(BlockState.class);
        when(wheelState.getBlock()).thenReturn(wheelBlock);
        when(wheelState.getValue(CrushingWheelBlock.AXIS)).thenReturn(Direction.Axis.Z);
        BlockState ctrlState = mock(BlockState.class);
        when(ctrlState.getBlock()).thenReturn(ctrlBlock);
        when(ctrlState.getValue(CrushingWheelControllerBlock.VALID)).thenReturn(true);
        when(ctrlState.hasProperty(CrushingWheelControllerBlock.FACING)).thenReturn(true);
        when(ctrlState.getValue(CrushingWheelControllerBlock.FACING)).thenReturn(Direction.DOWN);

        // 256 RPM -> crushingspeed = 256 / 50 = 5.12f -> step = clamp(5.12 * 4, 0.25, 20) = 20.0f/tick
        StubCrushingWheelBE leftBe = new StubCrushingWheelBE(wheelLeft, wheelState, 256.0F, false);
        StubCrushingWheelBE rightBe = new StubCrushingWheelBE(wheelRight, wheelState, -256.0F, false);
        ProcessingInventory inventory = new ProcessingInventory(stack -> {});

        CrushingWheelControllerBlockEntity ctrlBe = mock(CrushingWheelControllerBlockEntity.class);
        ctrlBe.inventory = inventory;
        ctrlBe.crushingspeed = 5.12F;
        when(ctrlBe.getBlockPos()).thenReturn(ctrlPos);
        when(ctrlBe.isRemoved()).thenReturn(false);
        when(ctrlBe.isOccupied()).thenAnswer(inv -> !inventory.isEmpty());

        // 构造一个投料前已存在地上的旧手动粉碎实体（同控制器标签），验证绝不被误收！
        ItemEntity staleManualEntity = mock(ItemEntity.class);
        CompoundTag ctrlTag = new CompoundTag();
        ctrlTag.put(CreateCrushingWheelSupport.BYPASS_NBT_KEY, NbtUtils.writeBlockPos(ctrlPos));
        when(staleManualEntity.isAlive()).thenReturn(true);
        when(staleManualEntity.getUUID()).thenReturn(UUID.randomUUID());
        when(staleManualEntity.getPersistentData()).thenReturn(ctrlTag);
        when(staleManualEntity.getItem()).thenReturn(new ItemStack(Items.GRAVEL, 1));

        // 构造本轮 256 RPM 极速完成并吐出的新产物实体（带 BypassCrushingWheel == ctrlPos）
        ItemEntity freshOutputEntity = mock(ItemEntity.class);
        when(freshOutputEntity.isAlive()).thenReturn(true);
        when(freshOutputEntity.getUUID()).thenReturn(UUID.randomUUID());
        when(freshOutputEntity.getPersistentData()).thenReturn(ctrlTag);
        when(freshOutputEntity.getItem()).thenReturn(new ItemStack(Items.BLAZE_POWDER, 3));

        List<ItemEntity> worldEntities = new ArrayList<>();
        worldEntities.add(staleManualEntity);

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
        when(level.getBlockState(wheelLeft)).thenReturn(wheelState);
        when(level.getBlockState(wheelRight)).thenReturn(wheelState);
        when(level.getBlockState(ctrlPos)).thenReturn(ctrlState);
        when(level.getBlockEntity(wheelLeft)).thenReturn(leftBe);
        when(level.getBlockEntity(wheelRight)).thenReturn(rightBe);
        when(level.getBlockEntity(ctrlPos)).thenReturn(ctrlBe);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.getGameTime()).thenReturn(1000L);
        doReturn(Optional.of(blazeCrushing)).when(manager).byKey(blazeId);
        doReturn(List.of(blazeCrushing)).when(manager).getRecipes();
        when(level.getEntitiesOfClass(eq(ItemEntity.class), any(AABB.class), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Predicate<ItemEntity> pred = inv.getArgument(2);
            List<ItemEntity> matched = new ArrayList<>();
            for (ItemEntity e : worldEntities) {
                if (pred.test(e)) matched.add(e);
            }
            return matched;
        });
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 1) 256 RPM 极速加工：跳过 appliedRecipe == true 观测窗口，控制器已吐出新实体并清空 inventory！
        CreateCrushingWheelBatchDelegate fastDelegate = new CreateCrushingWheelBatchDelegate();
        fastDelegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                fastDelegate.prepare(player, blazeId, overworld.location(), ctrlPos).state());
        assertTrue(fastDelegate.startPreparedOperation(
                player, List.of(new ItemStack(Items.BLAZE_ROD, 1)), sharedLedger));

        // 模拟 Create 在两次 observe 之间完成 applyRecipe() -> 吐出 freshOutputEntity -> inventory.clear()
        inventory.clear();
        inventory.appliedRecipe = false;
        inventory.remainingTime = 0.0F;
        worldEntities.add(freshOutputEntity);

        assertEquals(MachineOperation.CraftPhase.DONE, fastDelegate.observe(level).phase(),
                "256 RPM 跨 tick 完成吐出带本控制器标签实体时，必须判 DONE 而非误报外部抽走！");
        List<ItemStack> collected = fastDelegate.outputSource().collectFinal(player).stacks();
        assertEquals(1, collected.size());
        assertEquals(Items.BLAZE_POWDER, collected.get(0).getItem());
        assertEquals(3, collected.get(0).getCount());
        verify(freshOutputEntity).discard();
        verify(staleManualEntity, never()).discard();
        fastDelegate.cleanup(player);

        // 2) 真实外部偷料（inventory 被清空且没有任何新吐出标签实体，只有投料前旧实体）：仍必须诚实报 FAILED！
        worldEntities.clear();
        worldEntities.add(staleManualEntity);
        CreateCrushingWheelBatchDelegate stolenDelegate = new CreateCrushingWheelBatchDelegate();
        stolenDelegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                stolenDelegate.prepare(player, blazeId, overworld.location(), ctrlPos).state());
        assertTrue(stolenDelegate.startPreparedOperation(
                player, List.of(new ItemStack(Items.BLAZE_ROD, 1)), sharedLedger));
        inventory.clear();
        inventory.appliedRecipe = false;
        assertEquals(MachineOperation.CraftPhase.FAILED, stolenDelegate.observe(level).phase());
        verify(staleManualEntity, never()).discard();
        stolenDelegate.cleanup(player);

        // 3) 状态规则核验：粉碎轮在 AUTO 模式下接受未被遮蔽的磨粉回退（如圆石），拒绝被更高优先级 CRUSHING 遮蔽的磨粉（如沙砾）
        CrushingRecipe gravelCrushing = mockCrushingRecipe(
                new ResourceLocation("create", "crushing/gravel"),
                new ItemStack(Items.GRAVEL),
                List.of(new ProcessingOutput(new ItemStack(Items.SAND, 1), 1.0F)),
                250);
        MillingRecipe cobbleMilling = mockMillingRecipe(
                new ResourceLocation("create", "milling/cobblestone"),
                new ItemStack(Items.COBBLESTONE),
                List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL, 1), 1.0F)),
                250);
        MillingRecipe shadowedGravelMilling = mockMillingRecipe(
                new ResourceLocation("create", "milling/gravel"),
                new ItemStack(Items.GRAVEL),
                List.of(new ProcessingOutput(new ItemStack(Items.FLINT, 1), 1.0F)),
                250);
        doReturn(List.of(gravelCrushing, cobbleMilling, shadowedGravelMilling)).when(manager).getRecipes();
        when(ctrlBe.getLevel()).thenReturn(level);

        assertTrue(CreateKineticRegistration.acceptsCrushingOrMillingMachine(ctrlBe, cobbleMilling),
                "未被 CRUSHING 遮蔽的磨粉配方（milling/cobblestone）必须允许由粉碎轮自动回退承接");
        assertFalse(CreateKineticRegistration.acceptsCrushingOrMillingMachine(ctrlBe, shadowedGravelMilling),
                "被 CRUSHING 遮蔽的磨粉配方（milling/gravel）不得在 AUTO 模式下被粉碎轮误接管");
    }
}
