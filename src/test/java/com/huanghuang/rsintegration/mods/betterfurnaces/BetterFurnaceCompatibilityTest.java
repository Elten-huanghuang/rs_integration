package com.huanghuang.rsintegration.mods.betterfurnaces;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.mods.vanilla.CookingMachineBatchDelegate;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BetterFurnaceCompatibilityTest extends BootstrapTest {
    private static final BlockPos POS = new BlockPos(3, 80, 7);
    private final ItemStack raw = new ItemStack(Items.RAW_IRON);
    private final ItemStack ingot = new ItemStack(Items.IRON_INGOT);
    private final SmeltingRecipe recipe = new SmeltingRecipe(ResourceLocation.fromNamespaceAndPath("test", "ore"), "",
            CookingBookCategory.MISC, Ingredient.of(raw), ingot, 0, 200);
    private final SimpleContainer slots = new SimpleContainer(14);
    private final ServerLevel level = mock(ServerLevel.class);
    private final ServerPlayer player = mock(ServerPlayer.class);
    private final Furnace furnace = mock(Furnace.class);
    private final AtomicReference<BetterFurnaceOperation> active = new AtomicReference<>();
    private final CookingMachineBatchDelegate delegate = new CookingMachineBatchDelegate();
    private final TaskOutputReception.Session session = TaskOutputReception.open();

    // 只模拟公开的容器和熔炼回调，不依赖本地模组 jar。
    abstract static class Furnace extends BlockEntity implements BetterFurnaceHook {
        public SimpleContainer inventory;
        Furnace() { super(null, POS, null); }
    }

    @BeforeEach
    void setup() {
        furnace.inventory = slots;
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.hasChunkAt(POS)).thenReturn(true);
        when(level.getBlockEntity(POS)).thenReturn(furnace);
        var manager = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(manager);
        when(manager.byKey(recipe.getId())).thenAnswer(call -> Optional.of(recipe));
        when(furnace.getInputs()).thenReturn(new int[]{0});
        when(furnace.getOutputs()).thenReturn(new int[]{2});
        when(furnace.getFuelIndexes()).thenReturn(new int[]{1});
        when(furnace.getUpgradeIndexes()).thenReturn(new int[]{3, 4, 5});
        when(furnace.rsi$burnTime()).thenReturn(100);
        when(furnace.getCookTime()).thenReturn(10);
        doReturn(RecipeType.SMELTING).when(furnace).rsi$recipeType();
        when(furnace.rsi$recipe(any())).thenReturn(Optional.of(recipe));
        when(furnace.rsi$result(any(), any())).thenReturn(ingot.copyWithCount(4));
        when(furnace.rsi$operation()).thenAnswer(call -> active.get());
        doAnswer(call -> { active.set(call.getArgument(0)); return null; }).when(furnace).rsi$operation(any());
    }

    @AfterEach void close() { session.close(); }

    private void start(int count) {
        assertEquals(PreparationState.READY, delegate.prepare(player, recipe.getId(), null, POS).state());
        delegate.prepareGraphBatch(count);
        assertEquals(count, delegate.getExpectedProduction().count());
        assertEquals(1, delegate.outputContract().ports().get(0).perOperation());
        delegate.bindProduction(session.writer());
        assertTrue(delegate.start(OperationStartContext.chainReserved(player, mock(ExtractionLedger.class),
                delegate.materialPlan(), List.of(new OperationStartContext.ReservedMaterial("slot:0",
                raw.copyWithCount(count))), delegate.inputBufferPlan(count))));
    }

    private void smelt(int from, int to, int yield) {
        assertTrue(active.get().beforeSmelt(recipe, from, to));
        slots.setItem(to, ingot.copyWithCount(yield));
        slots.getItem(from).shrink(1);
        active.get().afterSmelt(from, to);
        assertTrue(slots.getItem(to).isEmpty());
    }

    @Test void bonusIsSurplusAndCannotFinishThePhysicalBatchEarly() {
        start(3);
        smelt(0, 2, 4);
        assertEquals(CraftPhase.WORKING, delegate.observe(level).phase());
        smelt(0, 2, 2);
        smelt(0, 2, 1);
        assertEquals(CraftPhase.DONE, delegate.observe(level).phase());
        var id = new OutputPortId(new NodeId(1), 0);
        var accumulator = new NodeOutputAccumulator(List.of(
                OutputDeclaration.item(id, MaterialKey.of(ingot), 3, OutputKind.PRIMARY)));
        accumulator.add(session.drainStacks());
        assertEquals(3, accumulator.publishedQuantity(id));
        assertEquals(4, accumulator.drainSurplus().stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(accumulator.drainSurplus().isEmpty());
        delegate.cleanup(player);
        assertNull(active.get());
    }

    @Test void forgeSplitsInputsAndCancellationReturnsOnlyUnconsumedOre() {
        when(furnace.getInputs()).thenReturn(new int[]{0, 1, 2});
        when(furnace.getFuelIndexes()).thenReturn(new int[]{3});
        when(furnace.getOutputs()).thenReturn(new int[]{4, 5, 6});
        when(furnace.getUpgradeIndexes()).thenReturn(new int[]{7, 8, 9});
        slots.setItem(3, new ItemStack(Items.COAL, 7));
        start(6);
        assertEquals(2, slots.getItem(2).getCount());
        smelt(1, 5, 3);
        delegate.recover(player, "cancel");
        assertEquals(5, delegate.failureRecoveredInputs().stream().mapToInt(ItemStack::getCount).sum());
        assertEquals(3, session.received(TaskOutputReception.resource(ingot)));
        assertEquals(7, slots.getItem(3).getCount());
        assertNull(active.get());
    }

    @Test void storageBufferIsNotASecondSmeltingLane() {
        var layout = BetterFurnaceBatchDelegate.buffer(raw, 64, new int[]{0, 6}, true, OutputContract.none());
        assertEquals(64, layout.operationLimit());
        assertEquals(1, layout.plan(80).inputs().size());
        assertEquals(0, layout.plan(80).inputs().get(0).slot());
    }

    @Test void generatorSwitchRecoversInputBeforeEjectionAndPreservesFinishedOutput() {
        start(4);
        smelt(0, 2, 2);
        active.get().modeChanged(3);
        assertTrue(slots.getItem(0).isEmpty());
        delegate.recover(player, "mode change");
        assertEquals(3, delegate.failureRecoveredInputs().get(0).getCount());
        assertEquals(2, session.received(TaskOutputReception.resource(ingot)));
    }

    @Test void foreignSlotContentsAreNeverClaimed() {
        start(2);
        slots.setItem(2, ingot.copyWithCount(9));
        assertFalse(active.get().beforeSmelt(recipe, 0, 2));
        slots.setItem(0, new ItemStack(Items.GOLD_ORE));
        delegate.recover(player, "interference");
        assertTrue(delegate.failureRecoveredInputs().isEmpty());
        assertTrue(slots.getItem(0).is(Items.GOLD_ORE));
        assertEquals(9, slots.getItem(2).getCount());
        assertTrue(session.drainStacks().isEmpty());
    }

    @Test void unmatchedNativeRecipeDoesNotTakeInputOrFuel() {
        when(furnace.rsi$recipe(any())).thenReturn(Optional.empty());
        slots.setItem(1, new ItemStack(Items.COAL));
        assertEquals(PreparationState.READY, delegate.prepare(player, recipe.getId(), null, POS).state());
        delegate.bindProduction(session.writer());
        assertFalse(delegate.start(OperationStartContext.chainReserved(player, mock(ExtractionLedger.class),
                delegate.materialPlan(), List.of(new OperationStartContext.ReservedMaterial("slot:0", raw)),
                delegate.inputBufferPlan(1))));
        delegate.recover(player, "different native recipe");
        assertTrue(slots.getItem(0).isEmpty());
        assertTrue(slots.getItem(1).is(Items.COAL));
        assertEquals(1, delegate.failureRecoveredInputs().get(0).getCount());
        assertNull(active.get());
    }

    @Test void unloadedFurnaceReleasesCallbackWithoutCreditingUnrecoveredInput() {
        start(2);
        when(level.hasChunkAt(POS)).thenReturn(false);
        delegate.recover(player, "chunk unloaded");
        assertNull(active.get());
        assertEquals(2, slots.getItem(0).getCount());
        assertTrue(delegate.failureRecoveredInputs().isEmpty());
    }

    @Test void occupiedExtraSlotPreventsTakingOverTheFurnace() {
        when(furnace.getOutputs()).thenReturn(new int[]{2, 8});
        slots.setItem(8, ingot.copyWithCount(17));
        assertEquals(PreparationState.RETRY, delegate.prepare(player, recipe.getId(), null, POS).state());
        assertEquals(17, slots.getItem(8).getCount());
    }

    @Test void modeAndRecipeMustAgree() {
        assertEquals("vanilla_furnace", BetterFurnaceBinding.prefix(0));
        assertEquals("vanilla_blast_furnace", BetterFurnaceBinding.prefix(1));
        assertEquals("vanilla_smoker", BetterFurnaceBinding.prefix(2));
        assertEquals("custom_gui", BetterFurnaceBinding.prefix(3));
        assertTrue(BetterFurnaceBinding.supports(1, RecipeType.BLASTING));
        assertTrue(BetterFurnaceBinding.supports(2, RecipeType.SMOKING));
        assertFalse(BetterFurnaceBinding.supports(3, RecipeType.SMELTING));
        when(furnace.getUpdatedType()).thenReturn(1);
        assertNotEquals(PreparationState.READY, delegate.prepare(player, recipe.getId(), null, POS).state());
    }
}
