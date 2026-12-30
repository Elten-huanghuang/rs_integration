package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.registry.ModType;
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
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests Create 6.0.8 Crushing Wheels ({@code create:crushing} + {@code create:milling} fallback):
 * CRUSHING -> MILLING priority, shadowing block, root pos normalization & paired wheel validation,
 * zero {@code insertItem(..., true)} calls, pre-eject slot 1..31 interception, bypass-tagged
 * fallback entity filter, and safe unconsumed rollback.
 */
class CreateCrushingWheelKineticTest extends BootstrapTest {

    @AfterEach
    void tearDown() {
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
        public void addBehaviours(List<com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour> behaviours) {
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
            var wrapper = inv.getArgument(0, net.minecraftforge.items.wrapper.RecipeWrapper.class);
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
            var wrapper = inv.getArgument(0, net.minecraftforge.items.wrapper.RecipeWrapper.class);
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
    void delegateNeverCallsSimulateInsertInterceptsBeforeEjectAndRollsBackSafely() {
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
        assertTrue(delegate.startPreparedOperation(player, List.of(new ItemStack(Items.GRAVEL, 1)), sharedLedger));
        assertEquals(0, simulateCalls.get(), "MUST NEVER call ProcessingInventory.insertItem(..., true)!");
        assertEquals(Items.GRAVEL, spyInventory.getStackInSlot(0).getItem());
        assertEquals(250.0F, spyInventory.recipeDuration);

        // Mid-processing observation.
        spyInventory.remainingTime = 125.0F;
        spyInventory.appliedRecipe = false;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(level).phase());
        assertEquals(MachineCycleProgress.of(125, 250), delegate.monitorCycleProgress());

        // Apply triggered: outputs in slots 1..31, remainingTime = 15f > step (10.24f) -> still WORKING!
        spyInventory.clear();
        spyInventory.setStackInSlot(1, new ItemStack(Items.SAND, 1));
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

        List<ItemStack> outputs = delegate.outputSource().collectFinal(player).stacks();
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
        assertTrue(cancelDelegate.startPreparedOperation(player, List.of(new ItemStack(Items.GRAVEL, 1)), sharedLedger));
        spyInventory.remainingTime = 180.0F;
        spyInventory.appliedRecipe = false;

        cancelDelegate.recover(player, "cancelled");
        assertTrue(spyInventory.isEmpty());
        List<ItemStack> recovered = cancelDelegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertEquals(Items.GRAVEL, recovered.get(0).getItem());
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
        assertEquals(com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT,
                handler.terminalMode(tuff));
        assertTrue(handler.usesFrozenTerminalPrefix(tuff));
    }
}
