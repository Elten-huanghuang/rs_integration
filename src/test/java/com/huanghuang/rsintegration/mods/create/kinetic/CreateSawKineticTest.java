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
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlock;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingInventory;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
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
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests Create 6.0.8 Mechanical Saw ({@code create:sawing} & {@code create:block_cutting}):
 * {@code SawBlock.FACING == UP} enforcement, preserving vanilla stonecutter bindings,
 * {@code CuttingRecipe} + {@code StonecutterRecipe} filter matching, hard-blocking multi-output
 * inputs without a filter, {@code allowStonecuttingOnSaw} toggle, zero-eject slot 1..31
 * interception, and safe unconsumed rollback.
 */
class CreateSawKineticTest extends BootstrapTest {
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

    private static CuttingRecipe mockCuttingRecipe(
            ResourceLocation id, ItemStack input, ItemStack output, int duration) {
        CuttingRecipe recipe = mock(CuttingRecipe.class);
        NonNullList<Ingredient> ingredients = NonNullList.create();
        ingredients.add(Ingredient.of(input));
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(ingredients);
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
        when(recipe.getRollableResults()).thenReturn(List.of(new ProcessingOutput(output, 1.0F)));
        when(recipe.getFluidResults()).thenReturn(NonNullList.create());
        when(recipe.getResultItem(any())).thenReturn(output.copy());
        when(recipe.getProcessingDuration()).thenReturn(duration);
        return recipe;
    }

    private static StonecutterRecipe mockStonecutterRecipe(
            ResourceLocation id, ItemStack input, ItemStack output) {
        StonecutterRecipe recipe = mock(StonecutterRecipe.class);
        NonNullList<Ingredient> ingredients = NonNullList.create();
        ingredients.add(Ingredient.of(input));
        when(recipe.getId()).thenReturn(id);
        doReturn(RecipeType.STONECUTTING).when(recipe).getType();
        when(recipe.getIngredients()).thenReturn(ingredients);
        when(recipe.getResultItem(any())).thenReturn(output.copy());
        return recipe;
    }

    private static BlockState mockSawState(Direction facing) {
        SawBlock sawBlock = mock(SawBlock.class);
        BlockState state = mock(BlockState.class);
        when(state.getBlock()).thenReturn(sawBlock);
        when(state.hasProperty(SawBlock.FACING)).thenReturn(true);
        when(state.getValue(SawBlock.FACING)).thenReturn(facing);
        return state;
    }

    @Test
    void sawOrientationValidationAndVanillaStonecutterPreservation() {
        BlockPos pos = new BlockPos(0, 64, 0);
        Level level = mock(Level.class);
        when(level.isLoaded(pos)).thenReturn(true);

        BlockState upState = mockSawState(Direction.UP);
        BlockState northState = mockSawState(Direction.NORTH);
        BlockState downState = mockSawState(Direction.DOWN);

        when(level.getBlockState(pos)).thenReturn(upState);
        assertNull(CreateSawSupport.validateSawBinding(level, pos));

        when(level.getBlockState(pos)).thenReturn(northState);
        Component horizontalErr = CreateSawSupport.validateSawBinding(level, pos);
        assertNotNull(horizontalErr);
        assertTrue(horizontalErr.toString().contains("rsi.create.error.saw_must_face_up"));

        when(level.getBlockState(pos)).thenReturn(downState);
        assertNotNull(CreateSawSupport.validateSawBinding(level, pos));

        // CRITICAL: StonecutterRecipe on vanilla Stonecutter (BlockEntity == null) MUST still be accepted!
        StonecutterRecipe stoneBricks = mockStonecutterRecipe(
                new ResourceLocation("minecraft", "stone_bricks_from_stone_stonecutting"),
                new ItemStack(Items.STONE),
                new ItemStack(Items.STONE_BRICKS));
        assertTrue(CreateSawSupport.acceptsSawRecipe(null, stoneBricks));

        // CuttingRecipe requires an upward SawBlockEntity.
        CuttingRecipe oakStrip = mockCuttingRecipe(
                new ResourceLocation("create", "cutting/oak_log"),
                new ItemStack(Items.OAK_LOG),
                new ItemStack(Items.STRIPPED_OAK_LOG),
                50);
        assertFalse(CreateSawSupport.acceptsSawRecipe(null, oakStrip));

        SawBlockEntity horizontalSaw = mock(SawBlockEntity.class);
        when(horizontalSaw.getBlockState()).thenReturn(northState);
        when(horizontalSaw.isRemoved()).thenReturn(false);
        assertFalse(CreateSawSupport.acceptsSawRecipe(horizontalSaw, oakStrip));
        assertFalse(CreateSawSupport.acceptsSawRecipe(horizontalSaw, stoneBricks));

        // Upward saw with mismatched filter rejects in state rule; matching or empty filter accepts.
        SawBlockEntity upwardSaw = mock(SawBlockEntity.class);
        FilteringBehaviour filter = mock(FilteringBehaviour.class);
        when(upwardSaw.getBlockState()).thenReturn(upState);
        when(upwardSaw.isRemoved()).thenReturn(false);
        when(upwardSaw.getLevel()).thenReturn(level);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(upwardSaw.getBehaviour(FilteringBehaviour.TYPE)).thenReturn(filter);

        // Empty filter -> accepted in state rule (multi-output guard runs in preview/prepare).
        when(filter.isActive()).thenReturn(true);
        when(filter.getFilter()).thenReturn(ItemStack.EMPTY);
        assertTrue(CreateSawSupport.acceptsSawRecipe(upwardSaw, stoneBricks));

        // Mismatched filter (set to STONE_SLAB) -> rejected in state rule!
        when(filter.getFilter()).thenReturn(new ItemStack(Items.STONE_SLAB));
        when(filter.test(any(ItemStack.class))).thenAnswer(
                inv -> ItemStack.isSameItem(inv.getArgument(0), new ItemStack(Items.STONE_SLAB)));
        assertFalse(CreateSawSupport.acceptsSawRecipe(upwardSaw, stoneBricks));

        // Matching filter (set to STONE_BRICKS) -> accepted!
        when(filter.getFilter()).thenReturn(new ItemStack(Items.STONE_BRICKS));
        when(filter.test(any(ItemStack.class))).thenAnswer(
                inv -> ItemStack.isSameItem(inv.getArgument(0), new ItemStack(Items.STONE_BRICKS)));
        assertTrue(CreateSawSupport.acceptsSawRecipe(upwardSaw, stoneBricks));
    }

    @Test
    void multiOutputWithoutFilterHardBlocksWhileMatchingFilterUnlocksUniqueMatch() {
        StonecutterRecipe bricks = mockStonecutterRecipe(
                new ResourceLocation("minecraft", "stone_bricks"),
                new ItemStack(Items.STONE),
                new ItemStack(Items.STONE_BRICKS));
        StonecutterRecipe slab = mockStonecutterRecipe(
                new ResourceLocation("minecraft", "stone_slab"),
                new ItemStack(Items.STONE),
                new ItemStack(Items.STONE_SLAB, 2));
        StonecutterRecipe stairs = mockStonecutterRecipe(
                new ResourceLocation("minecraft", "stone_stairs"),
                new ItemStack(Items.STONE),
                new ItemStack(Items.STONE_STAIRS));
        CuttingRecipe singleOutput = mockCuttingRecipe(
                new ResourceLocation("create", "cutting/oak_log"),
                new ItemStack(Items.OAK_LOG),
                new ItemStack(Items.STRIPPED_OAK_LOG),
                50);
        CuttingRecipe manualOnly = mockCuttingRecipe(
                new ResourceLocation("create", "cutting/oak_log_manual_only"),
                new ItemStack(Items.OAK_LOG),
                new ItemStack(Items.OAK_PLANKS, 6),
                50);

        List<Recipe<?>> allRecipes = List.of(bricks, slab, stairs, singleOutput, manualOnly);

        // 1) Multiple stonecutting outputs + no filter -> AMBIGUOUS_MULTI_OUTPUT hard block!
        var ambiguous = CreateSawSupport.evaluateCandidateList(
                allRecipes, bricks, new ItemStack(Items.STONE),
                stack -> true, false, true, false, RegistryAccess.EMPTY);
        assertEquals(CreateSawSupport.SelectionOutcome.AMBIGUOUS_MULTI_OUTPUT, ambiguous.outcome());
        assertEquals(3, ambiguous.matchingCandidateCount());
        assertEquals("rsi.create.error.saw_filter_required", ambiguous.errorLangKey());

        // 2) Filter set to STONE_BRICKS -> narrows to 1 unique candidate -> MATCHED!
        var filteredMatch = CreateSawSupport.evaluateCandidateList(
                allRecipes, bricks, new ItemStack(Items.STONE),
                stack -> ItemStack.isSameItem(stack, new ItemStack(Items.STONE_BRICKS)),
                true, true, false, RegistryAccess.EMPTY);
        assertEquals(CreateSawSupport.SelectionOutcome.MATCHED, filteredMatch.outcome());
        assertEquals(1, filteredMatch.matchingCandidateCount());

        // 3) Filter set to STONE_SLAB when requesting STONE_BRICKS -> FILTER_MISMATCH!
        var mismatched = CreateSawSupport.evaluateCandidateList(
                allRecipes, bricks, new ItemStack(Items.STONE),
                stack -> ItemStack.isSameItem(stack, new ItemStack(Items.STONE_SLAB)),
                true, true, false, RegistryAccess.EMPTY);
        assertEquals(CreateSawSupport.SelectionOutcome.FILTER_MISMATCH, mismatched.outcome());
        assertEquals("rsi.create.error.saw_filter_mismatch", mismatched.errorLangKey());

        // 4) Single cutting recipe without filter (manual_only ignored!) -> MATCHED!
        var single = CreateSawSupport.evaluateCandidateList(
                allRecipes, singleOutput, new ItemStack(Items.OAK_LOG),
                stack -> true, false, true, false, RegistryAccess.EMPTY);
        assertEquals(CreateSawSupport.SelectionOutcome.MATCHED, single.outcome());

        // 5) allowStonecuttingOnSaw == false -> STONECUTTING_DISABLED!
        var disabled = CreateSawSupport.evaluateCandidateList(
                allRecipes, bricks, new ItemStack(Items.STONE),
                stack -> true, false, false, false, RegistryAccess.EMPTY);
        assertEquals(CreateSawSupport.SelectionOutcome.STONECUTTING_DISABLED, disabled.outcome());

        // 6) SequencedAssembly preemption -> SEQUENCED_CONFLICT!
        var seqConflict = CreateSawSupport.evaluateCandidateList(
                allRecipes, singleOutput, new ItemStack(Items.OAK_LOG),
                stack -> true, false, true, true, RegistryAccess.EMPTY);
        assertEquals(CreateSawSupport.SelectionOutcome.SEQUENCED_CONFLICT, seqConflict.outcome());
    }

    @Test
    void sawDelegateBlocksAmbiguousBeforeDeductionInterceptsBeforeEjectAndRollsBackSafely() {
        BlockPos sawPos = new BlockPos(8, 64, 8);
        ResourceLocation bricksId = new ResourceLocation("minecraft", "stone_bricks");
        ResourceLocation slabId = new ResourceLocation("minecraft", "stone_slab");
        StonecutterRecipe bricks = mockStonecutterRecipe(
                bricksId, new ItemStack(Items.STONE), new ItemStack(Items.STONE_BRICKS, 1));
        StonecutterRecipe slab = mockStonecutterRecipe(
                slabId, new ItemStack(Items.STONE), new ItemStack(Items.STONE_SLAB, 2));

        AtomicInteger simulateCalls = new AtomicInteger(0);
        ProcessingInventory spyInventory = new ProcessingInventory(stack -> {}) {
            @Override
            public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (simulate) simulateCalls.incrementAndGet();
                return super.insertItem(slot, stack, simulate);
            }
        };
        CreateSawSupport.resetInventoryToIdle(spyInventory);

        FilteringBehaviour filter = mock(FilteringBehaviour.class);
        when(filter.isActive()).thenReturn(true);
        when(filter.getFilter()).thenReturn(ItemStack.EMPTY);
        when(filter.test(any(ItemStack.class))).thenReturn(true);

        BlockState upState = mockSawState(Direction.UP);
        SawBlockEntity saw = mock(SawBlockEntity.class);
        saw.inventory = spyInventory;
        when(saw.getBlockPos()).thenReturn(sawPos);
        when(saw.getBlockState()).thenReturn(upState);
        when(saw.isRemoved()).thenReturn(false);
        when(saw.getSpeed()).thenReturn(96.0F); // step = 96/24 = 4.0f
        when(saw.isOverStressed()).thenReturn(false);
        when(saw.getBehaviour(FilteringBehaviour.TYPE)).thenReturn(filter);

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        RecipeManager manager = mock(RecipeManager.class);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        ResourceKey<Level> overworld = Level.OVERWORLD;

        when(level.dimension()).thenReturn(overworld);
        when(level.isLoaded(sawPos)).thenReturn(true);
        when(level.hasChunkAt(sawPos)).thenReturn(true);
        when(level.getBlockState(sawPos)).thenReturn(upState);
        when(level.getBlockEntity(sawPos)).thenReturn(saw);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getGameTime()).thenReturn(400L);
        doReturn(Optional.of(bricks)).when(manager).byKey(bricksId);
        doReturn(List.of(bricks, slab)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 1) Multi-output without filter -> HARD BLOCK in prepare() before deducting any materials!
        CreateSawBatchDelegate blockedDelegate = new CreateSawBatchDelegate();
        blockedDelegate.setStorageEndpoint(endpoint);
        IBatchDelegate.PreparationResult ambiguousPrep = blockedDelegate.prepare(
                player, bricksId, overworld.location(), sawPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, ambiguousPrep.state());
        assertNotNull(ambiguousPrep.userMessage());
        assertTrue(ambiguousPrep.userMessage().toString().contains("rsi.create.error.saw_filter_required"));
        assertEquals(0, simulateCalls.get());

        // 2) Set filter to STONE_BRICKS -> prepare succeeds -> real progress -> intercept slots 1..31 before eject!
        when(filter.getFilter()).thenReturn(new ItemStack(Items.STONE_BRICKS));
        when(filter.test(any(ItemStack.class))).thenAnswer(
                inv -> ItemStack.isSameItem(inv.getArgument(0), new ItemStack(Items.STONE_BRICKS)));

        CreateSawBatchDelegate delegate = new CreateSawBatchDelegate();
        delegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(player, bricksId, overworld.location(), sawPos).state());
        assertTrue(delegate.startPreparedOperation(player, List.of(new ItemStack(Items.STONE, 1)), sharedLedger));
        assertEquals(0, simulateCalls.get(), "MUST NEVER call ProcessingInventory.insertItem(..., true)!");
        assertEquals(Items.STONE, spyInventory.getStackInSlot(0).getItem());

        // Cutting phase: remainingTime = 25 (out of 50 cutting + 20 slide = 70 total).
        spyInventory.remainingTime = 25.0F;
        spyInventory.appliedRecipe = false;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(level).phase());
        assertEquals(MachineCycleProgress.of(25, 70), delegate.monitorCycleProgress());

        // Apply triggered: outputs in slot 1, remainingTime = 20f (> step 4f) -> still WORKING!
        spyInventory.clear();
        spyInventory.setStackInSlot(1, new ItemStack(Items.STONE_BRICKS, 1));
        spyInventory.appliedRecipe = true;
        spyInventory.recipeDuration = 20.0F;
        spyInventory.remainingTime = 12.0F;
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(level).phase());
        assertEquals(MachineCycleProgress.of(58, 70), delegate.monitorCycleProgress());

        // Right before eject: remainingTime = 4.0f <= step 4.0f -> intercept slots 1..31 & reset to -1f!
        spyInventory.remainingTime = 4.0F;
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(level).phase());
        assertTrue(spyInventory.isEmpty());
        assertEquals(-1.0F, spyInventory.remainingTime);
        assertFalse(spyInventory.appliedRecipe);

        List<ItemStack> outputs = delegate.outputSource().collectFinal(player).stacks();
        assertEquals(1, outputs.size());
        assertEquals(Items.STONE_BRICKS, outputs.get(0).getItem());
        delegate.cleanup(player);

        // 3) Cancel BEFORE appliedRecipe: unconsumed slot 0 safely recovered and inventory reset to -1f!
        CreateSawBatchDelegate cancelDelegate = new CreateSawBatchDelegate();
        cancelDelegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelDelegate.prepare(player, bricksId, overworld.location(), sawPos).state());
        assertTrue(cancelDelegate.startPreparedOperation(player, List.of(new ItemStack(Items.STONE, 1)), sharedLedger));
        spyInventory.remainingTime = 30.0F;
        spyInventory.appliedRecipe = false;

        cancelDelegate.recover(player, "cancelled");
        assertTrue(spyInventory.isEmpty());
        assertEquals(-1.0F, spyInventory.remainingTime);
        List<ItemStack> recovered = cancelDelegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertEquals(Items.STONE, recovered.get(0).getItem());
    }

    @Test
    void sawRecipeHandlerClaimsCuttingOnlyAndDoesNotStealVanillaStonecutter() {
        ModType sawType = ModType.register(CreateModIds.ID_SAW, new String[0],
                new String[]{"mechanical_saw"}, new String[]{CreateModIds.ID_SAW});
        CreateSawRecipeHandler handler = new CreateSawRecipeHandler(sawType);

        CuttingRecipe cutting = mockCuttingRecipe(
                new ResourceLocation("create", "cutting/oak_log"),
                new ItemStack(Items.OAK_LOG),
                new ItemStack(Items.STRIPPED_OAK_LOG),
                50);
        StonecutterRecipe stonecutting = mockStonecutterRecipe(
                new ResourceLocation("minecraft", "stone_bricks"),
                new ItemStack(Items.STONE),
                new ItemStack(Items.STONE_BRICKS));

        assertTrue(handler.canHandle(cutting));
        assertFalse(handler.canHandle(stonecutting),
                "StonecutterRecipe stays owned by VanillaMachineRecipeHandler; Saw uses RecipeAliasHooks");
    }

    @Test
    void sawLocksMainPosAgainstSequencedAssemblyUsesTypedLookupEnforcesProtectionAndRecoversOffline() {
        // 1) 验证 collectWorldSawRecipes 走按类型索引 getAllRecipesFor，绝不扫描 manager.getRecipes()！
        @SuppressWarnings("unchecked")
        RecipeType<CuttingRecipe> cuttingType = mock(RecipeType.class);
        CuttingRecipe oakCut = mockCuttingRecipe(
                new ResourceLocation("create", "cutting/oak_log"),
                new ItemStack(Items.OAK_LOG),
                new ItemStack(Items.STRIPPED_OAK_LOG),
                50);
        StonecutterRecipe stoneBricks = mockStonecutterRecipe(
                new ResourceLocation("minecraft", "stone_bricks"),
                new ItemStack(Items.STONE),
                new ItemStack(Items.STONE_BRICKS));
        RecipeManager typedManager = mock(RecipeManager.class);
        doReturn(List.of(oakCut)).when(typedManager).getAllRecipesFor(cuttingType);
        doReturn(List.of(stoneBricks)).when(typedManager).getAllRecipesFor(RecipeType.STONECUTTING);

        List<Recipe<?>> typedResult = CreateSawSupport.collectWorldSawRecipes(
                typedManager, true, cuttingType, null);
        assertEquals(2, typedResult.size());
        verify(typedManager, never()).getRecipes();

        // 2) 验证动力锯主坐标与 SequencedAssembly 双向跨 ModType 互斥锁、领地权限拦截及离线安全回收！
        BlockPos sawPos = new BlockPos(14, 64, 14);
        ResourceLocation bricksId = stoneBricks.getId();

        ProcessingInventory inventory = new ProcessingInventory(stack -> {});
        CreateSawSupport.resetInventoryToIdle(inventory);

        FilteringBehaviour filter = mock(FilteringBehaviour.class);
        when(filter.isActive()).thenReturn(true);
        when(filter.getFilter()).thenReturn(new ItemStack(Items.STONE_BRICKS));
        when(filter.test(any(ItemStack.class))).thenAnswer(
                inv -> ItemStack.isSameItem(inv.getArgument(0), new ItemStack(Items.STONE_BRICKS)));

        BlockState upState = mockSawState(Direction.UP);
        SawBlockEntity saw = mock(SawBlockEntity.class);
        saw.inventory = inventory;
        when(saw.getBlockPos()).thenReturn(sawPos);
        when(saw.getBlockState()).thenReturn(upState);
        when(saw.isRemoved()).thenReturn(false);
        when(saw.getSpeed()).thenReturn(96.0F);
        when(saw.isOverStressed()).thenReturn(false);
        when(saw.getBehaviour(FilteringBehaviour.TYPE)).thenReturn(filter);

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        RecipeManager manager = mock(RecipeManager.class);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        ResourceKey<Level> overworld = Level.OVERWORLD;

        when(level.dimension()).thenReturn(overworld);
        when(level.isLoaded(sawPos)).thenReturn(true);
        when(level.hasChunkAt(sawPos)).thenReturn(true);
        when(level.getBlockState(sawPos)).thenReturn(upState);
        when(level.getBlockEntity(sawPos)).thenReturn(saw);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getGameTime()).thenReturn(700L);
        doReturn(Optional.of(stoneBricks)).when(manager).byKey(bricksId);
        doReturn(List.of(stoneBricks)).when(manager).getAllRecipesFor(RecipeType.STONECUTTING);
        doReturn(List.of(stoneBricks)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 2a) SequencedAssembly 持有 sawPos 锁 -> CreateSawBatchDelegate.prepare() 返回 RETRY，绝不碰动力锯！
        Object seqAssemblyOwner = new Object();
        assertTrue(CreateWorkstationLocks.tryAcquire(overworld.location(), sawPos, seqAssemblyOwner));
        CreateSawBatchDelegate contended = new CreateSawBatchDelegate();
        contended.setStorageEndpoint(endpoint);
        IBatchDelegate.PreparationResult busy = contended.prepare(
                player, bricksId, overworld.location(), sawPos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, busy.state());
        assertNotNull(busy.userMessage());
        assertTrue(busy.userMessage().toString().contains("rsi.create.error.workstation_busy"));
        assertTrue(inventory.isEmpty());
        CreateWorkstationLocks.release(overworld.location(), sawPos, seqAssemblyOwner);

        // 2b) 领地权限拒绝 -> prepare 返回 FATAL 且不占锁
        try (MockedStatic<ProtectionChecker> protection = mockStatic(ProtectionChecker.class)) {
            protection.when(() -> ProtectionChecker.canInteract(eq(player), eq(level), eq(sawPos))).thenReturn(false);
            CreateSawBatchDelegate denied = new CreateSawBatchDelegate();
            denied.setStorageEndpoint(endpoint);
            assertEquals(IBatchDelegate.PreparationState.FATAL,
                    denied.prepare(player, bricksId, overworld.location(), sawPos).state());
            assertFalse(CreateWorkstationLocks.isLocked(overworld.location(), sawPos));
        }

        // 2c) CreateSawBatchDelegate 准备就绪后必须锁住 sawPos，阻断 SequencedAssembly 并发抢占！
        List<ItemStack> recoveredToStorage = new ArrayList<>();
        when(endpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack stack = inv.getArgument(0);
            recoveredToStorage.add(stack.copy());
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
        });

        CreateSawBatchDelegate delegate = new CreateSawBatchDelegate();
        delegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(player, bricksId, overworld.location(), sawPos).state());
        assertTrue(CreateWorkstationLocks.isLocked(overworld.location(), sawPos));
        assertFalse(CreateWorkstationLocks.tryAcquire(overworld.location(), sawPos, seqAssemblyOwner),
                "动力锯主坐标锁定期间，SequencedAssembly 必须无法抢占同一台动力锯");

        // 截获产物后模拟区块卸载 + 玩家离线（player == null）取消：内存已截获产物绝不可丢失！
        assertTrue(delegate.startPreparedOperation(player, List.of(new ItemStack(Items.STONE, 1)), sharedLedger));
        inventory.clear();
        inventory.setStackInSlot(1, new ItemStack(Items.STONE_BRICKS, 1));
        inventory.appliedRecipe = true;
        inventory.remainingTime = 2.0F;
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(level).phase());
        assertTrue(inventory.isEmpty());

        when(level.hasChunkAt(sawPos)).thenReturn(false);
        delegate.recover(null, "offline cancel after interception and chunk unload");
        assertEquals(1, recoveredToStorage.size());
        assertEquals(Items.STONE_BRICKS, recoveredToStorage.get(0).getItem());
        assertFalse(CreateWorkstationLocks.isLocked(overworld.location(), sawPos));
        assertTrue(CreateWorkstationLocks.tryAcquire(overworld.location(), sawPos, seqAssemblyOwner));
        CreateWorkstationLocks.release(overworld.location(), sawPos, seqAssemblyOwner);

        // 2d) appliedRecipe == true（尚在槽位 1..31）且离线+存储满时取消：安全掉落于动力锯坐标！
        when(level.hasChunkAt(sawPos)).thenReturn(true);
        CraftStorageEndpoint fullEndpoint = mock(CraftStorageEndpoint.class);
        when(fullEndpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack stack = inv.getArgument(0);
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, stack.copy());
        });
        when(sharedLedger.storageEndpoint()).thenReturn(fullEndpoint);

        CreateSawBatchDelegate offlineDrop = new CreateSawBatchDelegate();
        offlineDrop.setStorageEndpoint(fullEndpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                offlineDrop.prepare(player, bricksId, overworld.location(), sawPos).state());
        assertTrue(offlineDrop.startPreparedOperation(player, List.of(new ItemStack(Items.STONE, 1)), sharedLedger));
        inventory.clear();
        inventory.setStackInSlot(1, new ItemStack(Items.STONE_BRICKS, 1));
        inventory.appliedRecipe = true;
        inventory.remainingTime = 16.0F;

        try (MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            offlineDrop.recover(null, "offline cancel during applied phase");
            assertTrue(inventory.isEmpty());
            assertEquals(-1.0F, inventory.remainingTime);
            containers.verify(() -> Containers.dropItemStack(
                    eq(level), eq(14.5D), eq(64.5D), eq(14.5D),
                    argThat(s -> s.getItem() == Items.STONE_BRICKS && s.getCount() == 1)));
            assertFalse(CreateWorkstationLocks.isLocked(overworld.location(), sawPos));
        }
    }

    @Test
    void saw256RpmInterceptsOnApplyTickAndNeverFakesDoneWhenEjectedEmptyWithStaleAppliedFlag() {
        // 1) 256 RPM 下 step = 10.667f，2 * step = 21.333f >= 20.0f：applyRecipe 当 tick 立刻截获，0 漏窗！
        assertTrue(CreateSawSupport.shouldInterceptBeforeEject(true, 20.0F, 256.0F),
                "256 RPM applyRecipe 当 tick (remainingTime=20f) 必须立刻截获避免顺延 1 tick 喷飞");
        // 96 RPM 下 step = 4.0f，2 * step = 8.0f：remainingTime=12f 保持等待，8f 内截获
        assertFalse(CreateSawSupport.shouldInterceptBeforeEject(true, 12.0F, 96.0F));
        assertTrue(CreateSawSupport.shouldInterceptBeforeEject(true, 8.0F, 96.0F));
        // 喷出后 remainingTime == -1f 不得命中截获窗口
        assertFalse(CreateSawSupport.shouldInterceptBeforeEject(true, -1.0F, 256.0F));

        BlockPos sawPos = new BlockPos(18, 64, 18);
        ResourceLocation shaftCutId = new ResourceLocation("create", "cutting/andesite_alloy");
        CuttingRecipe shaftCut = mockCuttingRecipe(
                shaftCutId, new ItemStack(Items.IRON_INGOT), new ItemStack(Items.STICK, 6), 50);

        ProcessingInventory inventory = new ProcessingInventory(stack -> {});
        // 模拟此前手动切割结束后 Create 留下的状态：inventory 空、remainingTime=-1f、appliedRecipe 仍为 true！
        inventory.clear();
        inventory.remainingTime = -1.0F;
        inventory.appliedRecipe = true;

        FilteringBehaviour filter = mock(FilteringBehaviour.class);
        when(filter.isActive()).thenReturn(true);
        when(filter.getFilter()).thenReturn(ItemStack.EMPTY);
        when(filter.test(any(ItemStack.class))).thenReturn(true);

        BlockState upState = mockSawState(Direction.UP);
        SawBlockEntity saw = mock(SawBlockEntity.class);
        saw.inventory = inventory;
        when(saw.getBlockPos()).thenReturn(sawPos);
        when(saw.getBlockState()).thenReturn(upState);
        when(saw.isRemoved()).thenReturn(false);
        when(saw.getSpeed()).thenReturn(256.0F);
        when(saw.isOverStressed()).thenReturn(false);
        when(saw.getBehaviour(FilteringBehaviour.TYPE)).thenReturn(filter);

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        RecipeManager manager = mock(RecipeManager.class);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        ResourceKey<Level> overworld = Level.OVERWORLD;

        when(level.dimension()).thenReturn(overworld);
        when(level.isLoaded(sawPos)).thenReturn(true);
        when(level.hasChunkAt(sawPos)).thenReturn(true);
        when(level.getBlockState(sawPos)).thenReturn(upState);
        when(level.getBlockEntity(sawPos)).thenReturn(saw);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getGameTime()).thenReturn(900L);
        doReturn(Optional.of(shaftCut)).when(manager).byKey(shaftCutId);
        doReturn(List.of(shaftCut)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 2) 空闲但残留 appliedRecipe == true 的动力锯必须允许 prepare/start，并在 256 RPM applyRecipe 当 tick 截获全部 6 件！
        CreateSawBatchDelegate fast256 = new CreateSawBatchDelegate();
        fast256.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                fast256.prepare(player, shaftCutId, overworld.location(), sawPos).state());
        assertTrue(fast256.startPreparedOperation(
                player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));

        inventory.clear();
        inventory.setStackInSlot(1, new ItemStack(Items.STICK, 6));
        inventory.appliedRecipe = true;
        inventory.remainingTime = 20.0F;
        assertEquals(MachineOperation.CraftPhase.DONE, fast256.observe(level).phase(),
                "256 RPM 下 applyRecipe 当 tick (remainingTime=20f) 必须直接截获 6 件成品");
        assertTrue(inventory.isEmpty());
        assertFalse(inventory.appliedRecipe);
        assertEquals(-1.0F, inventory.remainingTime);
        List<ItemStack> collected = fast256.outputSource().collectFinal(player).stacks();
        assertEquals(1, collected.size());
        assertEquals(Items.STICK, collected.get(0).getItem());
        assertEquals(6, collected.get(0).getCount());
        fast256.cleanup(player);

        // 3) 极端场景：产物已被喷出清空（inventory 空、remainingTime=-1f、Create 保留 appliedRecipe=true）-> 绝不假成功返回 DONE！
        CreateSawBatchDelegate lostAfterEject = new CreateSawBatchDelegate();
        lostAfterEject.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                lostAfterEject.prepare(player, shaftCutId, overworld.location(), sawPos).state());
        assertTrue(lostAfterEject.startPreparedOperation(
                player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));

        inventory.clear();
        inventory.remainingTime = -1.0F;
        inventory.appliedRecipe = true;
        assertEquals(MachineOperation.CraftPhase.FAILED, lostAfterEject.observe(level).phase(),
                "appliedRecipe==true 但 inventory 已空且 remainingTime==-1f 时绝不可空截获假成功，必须诚实报 FAILED");
        lostAfterEject.cleanup(player);
    }
}
