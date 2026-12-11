package com.huanghuang.rsintegration.mods.summoningrituals;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;

class SummoningRitualAltarBatchDelegateTest extends BootstrapTest {
    @BeforeAll
    static void initializeModContext() {
        RsiTestKit.initModConfigs();
    }

    @Test
    void successfulPreparationLeavesMaterialsOnIdleAltar() {
        Fixture f = new Fixture();
        assertTrue(f.start());
        assertEquals(CraftPhase.DONE, f.phase());
        assertTrue(f.phase() == CraftPhase.DONE);
        assertTrue(f.collectFinal().isEmpty());
        f.cleanup();

        assertEquals(Items.DIAMOND, f.inventory.getStackInSlot(0).getItem());
        assertEquals(Items.STICK, f.inventory.getStackInSlot(2).getItem());
        verify(f.altar, times(1)).getCapability(ForgeCapabilities.ITEM_HANDLER);
        verify(f.altar).setChanged();
        verify(f.level).sendBlockUpdated(BlockPos.ZERO,
                Blocks.STONE.defaultBlockState(), Blocks.STONE.defaultBlockState(), 3);
    }

    @Test
    void graphBatchPlacesAllExecutionsWithOneCatalyst() {
        Fixture f = new Fixture();
        f.delegate.prepareGraphBatch(6);
        assertTrue(f.start(List.of(new ItemStack(Items.STICK), new ItemStack(Items.DIAMOND, 6))));
        f.cleanup();

        assertEquals(6, SummoningRitualInventoryOps.stackInSlot(f.inventory, 0).getCount());
        assertEquals(1, f.inventory.getStackInSlot(2).getCount());
    }

    @Test
    void graphBatchSubtractsExistingMaterialsOnlyOnce() {
        ItemStackHandler inv = prefilledInventory(2);
        Fixture f = new Fixture(inv);
        f.delegate.prepareGraphBatch(6);
        assertTrue(f.start(List.of(new ItemStack(Items.DIAMOND, 4))));
        f.cleanup();

        assertEquals(6, SummoningRitualInventoryOps.stackInSlot(inv, 0).getCount());
        assertEquals(1, inv.getStackInSlot(2).getCount());
        assertTrue(f.recycled.isEmpty());
    }

    @Test
    void failedGraphBatchRecoversOnlyNewMaterials() {
        ItemStackHandler inv = prefilledInventory(2);
        Fixture f = new Fixture(inv);
        f.delegate.prepareGraphBatch(6);
        assertTrue(f.start(List.of(new ItemStack(Items.DIAMOND, 4))));
        f.recover("cancelled before completion");

        assertEquals(2, SummoningRitualInventoryOps.stackInSlot(inv, 0).getCount());
        assertEquals(1, inv.getStackInSlot(2).getCount());
        assertEquals(4, countItem(f.delegate.failureRecoveredInputs(), Items.DIAMOND));
    }

    @Test
    void ritualLockingItemCapabilityAfterPlacementDoesNotFailPreparation() {
        Fixture f = new Fixture();
        assertTrue(f.start());
        f.hideItemCapability();
        assertEquals(CraftPhase.DONE, f.phase());
        assertTrue(f.phase() == CraftPhase.DONE);
        f.cleanup();

        assertEquals(1, f.inventory.getStackInSlot(0).getCount());
        assertEquals(1, f.inventory.getStackInSlot(2).getCount());
        verify(f.altar, times(1)).getCapability(ForgeCapabilities.ITEM_HANDLER);
    }

    @Test
    void ritualMayConsumePreparedMaterialsBeforeCompletionObservation() {
        Fixture f = new Fixture();
        assertTrue(f.start());
        f.hideItemCapability();
        f.inventory.setStackInSlot(0, ItemStack.EMPTY);
        f.inventory.setStackInSlot(2, ItemStack.EMPTY);

        assertEquals(CraftPhase.DONE, f.phase());
        assertTrue(f.collectFinal().isEmpty());
        assertFalse(f.delegate.publishesDeclaredGraphOutputs());
        verify(f.altar, times(1)).getCapability(ForgeCapabilities.ITEM_HANDLER);
    }

    @Test
    void unavailableCapabilityBeforePlacementStillRejectsPreparation() {
        Fixture f = new Fixture();
        f.hideItemCapability();

        assertFalse(f.start());
        assertEquals(CraftPhase.FAILED, f.phase());
        assertTrue(f.inventory.getStackInSlot(0).isEmpty());
        assertTrue(f.inventory.getStackInSlot(2).isEmpty());
    }

    @Test
    void rejectedMaterialReservationCannotCompletePreparation() {
        Fixture f = new Fixture();
        assertFalse(f.start(List.of(new ItemStack(Items.STICK))));
        assertEquals(CraftPhase.FAILED, f.phase());
        assertFalse(f.phase() == CraftPhase.DONE);
    }

    @Test
    void replacedAltarCannotCompletePreparationOrLoseItsOwnMaterials() {
        Fixture f = new Fixture();
        assertTrue(f.start());
        BlockEntity replacement = mock(BlockEntity.class);
        when(replacement.getCapability(ForgeCapabilities.ITEM_HANDLER)).thenReturn(f.itemCapability);
        when(f.level.getBlockEntity(BlockPos.ZERO)).thenReturn(replacement);

        assertEquals(CraftPhase.FAILED, f.phase());
        assertFalse(f.phase() == CraftPhase.DONE);
        f.recover("altar replaced");

        assertEquals(1, f.inventory.getStackInSlot(0).getCount());
        assertEquals(1, f.inventory.getStackInSlot(2).getCount());
    }

    @Test
    void failureOnOriginalIdleAltarStillRecoversPlacedMaterials() {
        Fixture f = new Fixture();
        assertTrue(f.start());
        f.recover("cancelled before completion");

        assertTrue(f.inventory.getStackInSlot(0).isEmpty());
        assertTrue(f.inventory.getStackInSlot(2).isEmpty());
        assertEquals(2, f.delegate.failureRecoveredInputs().size());
        assertTrue(f.delegate.physicalFailureCleanupCompleted());
        assertFalse(f.phase() == CraftPhase.DONE);
    }

    @Test
    void missingOrRemovedAltarStillFailsAfterPlacement() {
        Fixture missing = new Fixture();
        assertTrue(missing.start());
        when(missing.level.getBlockEntity(BlockPos.ZERO)).thenReturn(null);
        assertEquals(CraftPhase.FAILED, missing.phase());

        Fixture removed = new Fixture();
        assertTrue(removed.start());
        when(removed.altar.isRemoved()).thenReturn(true);
        assertEquals(CraftPhase.FAILED, removed.phase());
    }

    @Test
    void unloadedAltarStillFailsAfterPlacement() {
        Fixture f = new Fixture();
        assertTrue(f.start());
        when(f.level.hasChunkAt(BlockPos.ZERO)).thenReturn(false);

        assertEquals(CraftPhase.FAILED, f.phase());
        assertFalse(f.phase() == CraftPhase.DONE);
    }

    @Test
    void switchingFromUnactivatedRecipeReturnsOldCatalystToStorage() {
        InteractiveInventory inv = prepareRecipeA();
        Fixture next = boneRecipe(inv, "recipe_b", Items.EMERALD);

        assertTrue(next.start(List.of(new ItemStack(Items.BONE), new ItemStack(Items.EMERALD))));

        assertEquals(2, next.recycled.size());
        assertEquals(1, countItem(next.recycled, Items.STICK));
        assertEquals(1, countItem(next.recycled, Items.DIAMOND));
        assertTrue(inv.getStackInSlot(0).is(Items.EMERALD));
        assertTrue(inv.getStackInSlot(2).is(Items.BONE));
        assertEquals(1, inv.getStackInSlot(2).getCount());
        assertFalse(inv.ritualStarted);
        assertEquals(0, inv.interactiveInsertions);
    }

    @Test
    void switchingRecipesCannotStartThirdRecipeMatchingOldInputsAndNewCatalyst() {
        InteractiveInventory inv = prepareRecipeA();
        Fixture next = boneRecipe(inv, "recipe_b", Items.DIAMOND, Items.EMERALD);

        assertTrue(next.start(List.of(new ItemStack(Items.BONE), new ItemStack(Items.EMERALD))));

        assertEquals(1, countItem(next.recycled, Items.STICK));
        assertTrue(inv.getStackInSlot(0).is(Items.DIAMOND));
        assertTrue(inv.getStackInSlot(1).is(Items.EMERALD));
        assertTrue(inv.getStackInSlot(2).is(Items.BONE));
        assertFalse(inv.ritualStarted);
        assertEquals(0, inv.interactiveInsertions);
    }

    @Test
    void orderingMatchingRecipeCOnlyPreparesItWithoutActivation() {
        InteractiveInventory inv = prepareRecipeA();
        Fixture next = boneRecipe(inv, "recipe_c", Items.DIAMOND);

        assertTrue(next.start(List.of(new ItemStack(Items.BONE))));
        assertEquals(CraftPhase.DONE, next.phase());

        assertEquals(1, countItem(next.recycled, Items.STICK));
        assertTrue(inv.getStackInSlot(0).is(Items.DIAMOND));
        assertEquals(1, inv.getStackInSlot(0).getCount());
        assertTrue(inv.getStackInSlot(2).is(Items.BONE));
        assertFalse(inv.ritualStarted);
        assertEquals(0, inv.interactiveInsertions);
    }

    @Test
    void rejectedCatalystRecycleRestoresRecipeAAndRejectsNewOrder() {
        InteractiveInventory inv = prepareRecipeA();
        Fixture next = boneRecipe(inv, "recipe_c", Items.DIAMOND);
        when(next.endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean()))
                .thenAnswer(call -> StorageOperationResult.inserted(
                        call.getArgument(2) ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM,
                        call.getArgument(1), call.getArgument(2) ? ItemStack.EMPTY : call.getArgument(1)));

        assertFalse(next.start(List.of(new ItemStack(Items.BONE))));

        assertTrue(inv.getStackInSlot(2).is(Items.STICK));
        assertEquals(1, inv.getStackInSlot(0).getCount());
        assertTrue(next.recycled.isEmpty());
        assertFalse(inv.ritualStarted);
        assertEquals(0, inv.interactiveInsertions);
    }

    @Test
    void partialRecycleFailureRestoresAllRemainingMaterialStacks() {
        InteractiveInventory inv = new InteractiveInventory();
        inv.setStackInSlot(0, new ItemStack(Items.DIAMOND, 130));
        inv.setStackInSlot(2, new ItemStack(Items.STICK));
        Fixture next = boneRecipe(inv, "recipe_b", Items.EMERALD);
        when(next.endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean()))
                .thenAnswer(call -> {
                    ItemStack stack = call.getArgument(1);
                    boolean simulate = call.getArgument(2);
                    boolean accepted = simulate || next.recycled.isEmpty();
                    if (!simulate && accepted) next.recycled.add(stack.copy());
                    return StorageOperationResult.inserted(
                            simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM,
                            stack, accepted ? ItemStack.EMPTY : stack);
                });

        assertFalse(next.start(List.of(new ItemStack(Items.BONE), new ItemStack(Items.EMERALD))));

        assertEquals(64, countItem(next.recycled, Items.DIAMOND));
        assertEquals(66, inv.getStackInSlot(0).getCount());
        assertTrue(inv.getStackInSlot(2).is(Items.STICK));
        assertFalse(inv.ritualStarted);
    }

    private static ItemStackHandler prefilledInventory(int diamonds) {
        ItemStackHandler inv = new ItemStackHandler(3);
        inv.setStackInSlot(0, new ItemStack(Items.DIAMOND, diamonds));
        inv.setStackInSlot(2, new ItemStack(Items.STICK));
        return inv;
    }

    private static Fixture boneRecipe(InteractiveInventory inv, String name, Item... inputs) {
        Fixture f = new Fixture(inv);
        List<IngredientSpec> specs = new ArrayList<>();
        for (Item item : inputs) specs.add(new IngredientSpec(Ingredient.of(item), 1));
        f.configureRecipe(name, Ingredient.of(Items.BONE), specs);
        return f;
    }

    private static InteractiveInventory prepareRecipeA() {
        InteractiveInventory inv = new InteractiveInventory();
        Fixture first = new Fixture(inv);
        assertTrue(first.start());
        first.cleanup();
        assertEquals(1, inv.getStackInSlot(0).getCount());
        assertTrue(inv.getStackInSlot(2).is(Items.STICK));
        return inv;
    }

    private static int countItem(List<ItemStack> stacks, Item item) {
        return stacks.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    /** 模拟 SRfix 的模拟写入、末槽提取失败及原祭坛的催化剂交互启动。 */
    private static final class InteractiveInventory extends ItemStackHandler {
        boolean ritualStarted;
        int interactiveInsertions;

        InteractiveInventory() { super(3); }
        @Override public int getSlotLimit(int slot) { return slot == 2 ? 1 : 4096; }

        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            interactiveInsertions++;
            if (slot != 2) return super.insertItem(slot, stack, false);
            if (getStackInSlot(2).isEmpty()) { setStackInSlot(2, stack.copyWithCount(1)); return ItemStack.EMPTY; }
            if (simulate) return ItemStack.EMPTY;
            setStackInSlot(2, stack.copyWithCount(1));
            if (stack.is(Items.BONE) && getStackInSlot(0).is(Items.DIAMOND)) { ritualStarted = true; return ItemStack.EMPTY; }
            setStackInSlot(2, ItemStack.EMPTY);
            return super.insertItem(0, stack, false);
        }

        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return slot == 2 ? ItemStack.EMPTY : super.extractItem(slot, amount, simulate);
        }
    }

    private static final class Fixture {
        final SummoningRitualAltarBatchDelegate delegate = new SummoningRitualAltarBatchDelegate();
        final BlockEntity altar = mock(BlockEntity.class);
        final ServerLevel level;
        final ServerPlayer player;
        final ItemStackHandler inventory;
        final LazyOptional<IItemHandler> itemCapability;
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final List<ItemStack> recycled = new ArrayList<>();

        Fixture() { this(new ItemStackHandler(3)); }

        Fixture(ItemStackHandler inventory) {
            this.inventory = inventory;
            this.itemCapability = LazyOptional.of(() -> inventory);
            var env = RsiTestKit.mockEnv().withBlockEntity(BlockPos.ZERO, altar);
            this.level = env.level();
            this.player = env.player();
            when(level.isLoaded(BlockPos.ZERO)).thenReturn(true);
            when(altar.getCapability(ForgeCapabilities.ITEM_HANDLER)).thenReturn(itemCapability);
            when(altar.getLevel()).thenReturn(level);
            when(altar.getBlockPos()).thenReturn(BlockPos.ZERO);
            when(altar.getBlockState()).thenReturn(Blocks.STONE.defaultBlockState());
            when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean()))
                    .thenAnswer(call -> {
                        ItemStack stack = call.getArgument(1);
                        boolean simulate = call.getArgument(2);
                        if (!simulate) recycled.add(stack.copy());
                        return StorageOperationResult.inserted(
                                simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM,
                                stack, ItemStack.EMPTY);
                    });

            setField(delegate, "altarPos", BlockPos.ZERO);
            setField(delegate, "player", player);
            configureRecipe("test_ritual", Ingredient.of(Items.STICK),
                    List.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 1)));
            List<ItemStack> snapshot = new ArrayList<>();
            for (int slot = 0; slot < inventory.getSlots(); slot++) snapshot.add(inventory.getStackInSlot(slot).copy());
            setField(delegate, "preparedSnapshot", List.copyOf(snapshot));
            delegate.setStorageEndpoint(endpoint);
        }

        void configureRecipe(String recipePath, Ingredient catalyst, List<IngredientSpec> inputs) {
            Recipe<?> recipe = mock(Recipe.class);
            when(recipe.getId()).thenReturn(new ResourceLocation("summoningrituals", recipePath));
            // 预设校验完成后的配方与库存快照，直接验证实际投料和完成观察入口。
            setField(delegate, "recipe", recipe);
            setField(delegate, "catalyst", catalyst);
            setField(delegate, "recipeInputs", inputs);
        }

        boolean start() { return start(List.of(new ItemStack(Items.STICK), new ItemStack(Items.DIAMOND))); }
        boolean start(List<ItemStack> materials) {
            return delegate.startPreparedOperation(player, materials, ExtractionLedger.external());
        }
        CraftPhase phase() { return delegate.machineOperation().observe(level).phase(); }
        void cleanup() { delegate.machineOperation().cleanup(player); }
        void recover(String reason) { delegate.machineOperation().recover(player, reason); }
        List<ItemStack> collectFinal() { return delegate.outputSource().collectFinal(player).stacks(); }

        void hideItemCapability() {
            // 模拟原祭坛在仪式运行时不再暴露 ITEM_HANDLER，保留其真实库存。
            when(altar.getCapability(ForgeCapabilities.ITEM_HANDLER)).thenReturn(LazyOptional.empty());
        }
    }
}
