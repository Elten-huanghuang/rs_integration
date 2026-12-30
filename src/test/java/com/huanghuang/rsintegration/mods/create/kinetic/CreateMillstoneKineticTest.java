package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.recipe.OutputSemantics;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.simibubi.create.content.kinetics.fan.processing.HauntingRecipe;
import com.simibubi.create.content.kinetics.fan.processing.SplashingRecipe;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.kinetics.millstone.MillstoneBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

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
 * Tests Create 6.0.8 Millstone ({@code create:milling}):
 * cobblestone -> gravel, wheat milling guaranteed + same-item random bonus + random seeds,
 * full output slot halt guard, real timer progress, container/byproduct collection, and
 * direct {@code public inputInv} unconsumed rollback.
 */
class CreateMillstoneKineticTest extends BootstrapTest {

    private static ModType millstoneType() {
        return ModType.register(CreateModIds.ID_MILLSTONE, new String[0],
                new String[]{"millstone"}, new String[]{CreateModIds.ID_MILLSTONE});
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
    void cobblestoneMillingIsDeterministicAndProjectsCleanly() {
        CreateMillstoneRecipeHandler handler = new CreateMillstoneRecipeHandler(millstoneType());
        MillingRecipe cobbleToGravel = mockMillingRecipe(
                new ResourceLocation("create", "milling/cobblestone"),
                new ItemStack(Items.COBBLESTONE),
                List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL, 1), 1.0F)),
                250);

        assertTrue(handler.canHandle(cobbleToGravel));
        assertTrue(handler.supportsDeterministicProjection(cobbleToGravel));
        assertNull(handler.terminalMode(cobbleToGravel));
        assertFalse(handler.usesFrozenTerminalPrefix(cobbleToGravel));

        ItemStack result = handler.getResultItem(cobbleToGravel, RegistryAccess.EMPTY);
        assertEquals(Items.GRAVEL, result.getItem());
        assertEquals(1, result.getCount());
        assertTrue(handler.getSecondaryOutputs(cobbleToGravel, RegistryAccess.EMPTY).isEmpty());
    }

    @Test
    void wheatMillingSeparatesGuaranteedPrimaryFromSameItemRandomExtraAndSeeds() {
        CreateMillstoneRecipeHandler handler = new CreateMillstoneRecipeHandler(millstoneType());
        // Mirror Create 6.0.8 milling/wheat: 1x flour (100%) + 2x flour (25%) + 1x seeds (25%).
        MillingRecipe wheatMilling = mockMillingRecipe(
                new ResourceLocation("create", "milling/wheat"),
                new ItemStack(Items.WHEAT),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.BREAD, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.BREAD, 2), 0.25F),
                        new ProcessingOutput(new ItemStack(Items.WHEAT_SEEDS, 1), 0.25F)),
                150);

        assertTrue(handler.canHandle(wheatMilling));
        assertTrue(handler.supportsDeterministicProjection(wheatMilling));
        assertNull(handler.terminalMode(wheatMilling));
        assertTrue(handler.usesFrozenTerminalPrefix(wheatMilling));

        List<RecipeOutputSpec> declared = handler.getDeclaredOutputs(wheatMilling, RegistryAccess.EMPTY);
        assertEquals(3, declared.size());
        assertEquals(1L, declared.get(0).guaranteedMinimum());
        assertEquals(0L, declared.get(1).guaranteedMinimum());
        assertEquals(2L, declared.get(1).maximumAmount());
        assertEquals(0L, declared.get(2).guaranteedMinimum());

        // Primary result stack must only declare the guaranteed 1x (never 3x).
        ItemStack primary = handler.getResultItem(wheatMilling, RegistryAccess.EMPTY);
        assertEquals(Items.BREAD, primary.getItem());
        assertEquals(1, primary.getCount());

        // Guaranteed secondary outputs must exclude both 25% entries.
        assertTrue(handler.getSecondaryOutputs(wheatMilling, RegistryAccess.EMPTY).isEmpty());

        assertFalse(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.BREAD))));
        assertTrue(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.WHEAT_SEEDS))));
    }

    @Test
    void handlerRejectsManualOnlyAndFanRecipes() {
        CreateMillstoneRecipeHandler handler = new CreateMillstoneRecipeHandler(millstoneType());
        MillingRecipe manualOnly = mockMillingRecipe(
                new ResourceLocation("create", "milling/custom_manual_only"),
                new ItemStack(Items.COBBLESTONE),
                List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL), 1.0F)),
                100);
        SplashingRecipe splashing = mock(SplashingRecipe.class);
        HauntingRecipe haunting = mock(HauntingRecipe.class);

        assertFalse(handler.canHandle(manualOnly));
        assertFalse(handler.canHandle(splashing));
        assertFalse(handler.canHandle(haunting));
    }

    @Test
    void millstoneFullOutputSlotDetectionAndProgressFormula() {
        ItemStackHandler outputInv = new ItemStackHandler(9);
        assertFalse(CreateMillstoneBatchDelegate.hasAnyFullOutputSlot(outputInv));
        assertTrue(CreateMillstoneBatchDelegate.isOutputInventoryEmpty(outputInv));
        assertEquals(9, CreateMillstoneBatchDelegate.emptyOutputSlotCount(outputInv));

        // Even 1 single full slot halts MillstoneBlockEntity.tick() while 8 slots remain empty.
        outputInv.setStackInSlot(3, new ItemStack(Items.GRAVEL, 64));
        assertTrue(CreateMillstoneBatchDelegate.hasAnyFullOutputSlot(outputInv));
        assertFalse(CreateMillstoneBatchDelegate.isOutputInventoryEmpty(outputInv));
        assertEquals(8, CreateMillstoneBatchDelegate.emptyOutputSlotCount(outputInv));

        // Non-stackable item (max stack 1) also saturates its slot at count 1, and 16-stackable saturates at 16.
        ItemStackHandler bucketInv = new ItemStackHandler(9);
        bucketInv.setStackInSlot(0, new ItemStack(Items.WATER_BUCKET, 1));
        assertTrue(CreateMillstoneBatchDelegate.hasAnyFullOutputSlot(bucketInv));

        ItemStackHandler emptyBucketInv = new ItemStackHandler(9);
        emptyBucketInv.setStackInSlot(0, new ItemStack(Items.BUCKET, 1));
        assertFalse(CreateMillstoneBatchDelegate.hasAnyFullOutputSlot(emptyBucketInv));
        emptyBucketInv.setStackInSlot(0, new ItemStack(Items.BUCKET, 16));
        assertTrue(CreateMillstoneBatchDelegate.hasAnyFullOutputSlot(emptyBucketInv));

        // Real timer progress: duration 250, timer counts down from 250 -> 0.
        assertEquals(MachineCycleProgress.of(0, 250), CreateMillstoneBatchDelegate.computeProgress(250, 250));
        assertEquals(MachineCycleProgress.of(125, 250), CreateMillstoneBatchDelegate.computeProgress(125, 250));
        assertEquals(MachineCycleProgress.of(249, 250), CreateMillstoneBatchDelegate.computeProgress(1, 250));
        assertEquals(MachineCycleProgress.UNKNOWN, CreateMillstoneBatchDelegate.computeProgress(0, 250));
    }

    @Test
    void delegateRunsRealTimerCollectsOutputsAndRecoversUnconsumedFromPublicInputInv() {
        BlockPos pos = new BlockPos(10, 64, 10);
        ResourceLocation recipeId = new ResourceLocation("create", "milling/wheat");
        MillingRecipe wheatRecipe = mockMillingRecipe(
                recipeId,
                new ItemStack(Items.WHEAT),
                List.of(
                        new ProcessingOutput(new ItemStack(Items.BREAD, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.BREAD, 2), 0.25F),
                        new ProcessingOutput(new ItemStack(Items.WHEAT_SEEDS, 1), 0.25F)),
                150);

        MillstoneBlockEntity millstone = mock(MillstoneBlockEntity.class);
        millstone.inputInv = new ItemStackHandler(1);
        millstone.outputInv = new ItemStackHandler(9);
        millstone.timer = 0;
        when(millstone.getBlockPos()).thenReturn(pos);
        when(millstone.isRemoved()).thenReturn(false);
        when(millstone.getSpeed()).thenReturn(64.0F);
        when(millstone.isOverStressed()).thenReturn(false);

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        RecipeManager manager = mock(RecipeManager.class);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ExtractionLedger sharedLedger = mock(ExtractionLedger.class);
        ResourceKey<Level> overworld = Level.OVERWORLD;

        when(level.dimension()).thenReturn(overworld);
        when(level.isLoaded(pos)).thenReturn(true);
        when(level.hasChunkAt(pos)).thenReturn(true);
        when(level.getBlockEntity(pos)).thenReturn(millstone);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.getGameTime()).thenReturn(100L);
        doReturn(Optional.of(wheatRecipe)).when(manager).byKey(recipeId);
        doReturn(List.of(wheatRecipe)).when(manager).getRecipes();
        when(server.getLevel(overworld)).thenReturn(level);
        RsiTestKit.setField(player, "server", server);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(sharedLedger.storageEndpoint()).thenReturn(endpoint);

        // 1) Overstressed millstone waits before consuming inputs.
        when(millstone.isOverStressed()).thenReturn(true);
        CreateMillstoneBatchDelegate waitingDelegate = new CreateMillstoneBatchDelegate();
        waitingDelegate.setStorageEndpoint(endpoint);
        IBatchDelegate.PreparationResult overstressed = waitingDelegate.prepare(
                player, recipeId, overworld.location(), pos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, overstressed.state());
        assertNotNull(overstressed.userMessage());
        assertTrue(overstressed.userMessage().toString().contains("rsi.create.error.overstressed"));
        when(millstone.isOverStressed()).thenReturn(false);

        // 2) Full output slot blocks preparation before consuming inputs.
        millstone.outputInv.setStackInSlot(0, new ItemStack(Items.BREAD, 64));
        IBatchDelegate.PreparationResult occupied = waitingDelegate.prepare(
                player, recipeId, overworld.location(), pos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, occupied.state());
        millstone.outputInv.setStackInSlot(0, ItemStack.EMPTY);

        // 3) Happy path: prepare -> start -> observe real timer -> complete -> collect all outputs + remainder.
        CreateMillstoneBatchDelegate delegate = new CreateMillstoneBatchDelegate();
        delegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(player, recipeId, overworld.location(), pos).state());

        OutputContract contract = delegate.outputContract();
        assertEquals(3, contract.ports().size());
        assertFalse(contract.permitsEmptyResult());

        assertTrue(delegate.startPreparedOperation(player, List.of(new ItemStack(Items.WHEAT, 1)), sharedLedger));
        assertEquals(Items.WHEAT, millstone.inputInv.getStackInSlot(0).getItem());
        assertEquals(0, millstone.timer); // Never skips timer!

        // Simulate real Millstone timer ticking down.
        millstone.timer = 75;
        MachineOperation.CraftObservation midObs = delegate.observe(level);
        assertEquals(MachineOperation.CraftPhase.WORKING, midObs.phase());
        assertEquals(MachineCycleProgress.of(75, 150), delegate.monitorCycleProgress());

        // Simulate Millstone.process() finishing: input consumed, outputs + byproduct written to outputInv.
        millstone.inputInv.setStackInSlot(0, ItemStack.EMPTY);
        millstone.timer = 0;
        millstone.outputInv.setStackInSlot(0, new ItemStack(Items.BREAD, 3)); // 1 guaranteed + 2 bonus
        millstone.outputInv.setStackInSlot(1, new ItemStack(Items.WHEAT_SEEDS, 1));
        millstone.outputInv.setStackInSlot(2, new ItemStack(Items.BOWL, 1)); // container return

        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(level).phase());
        List<ItemStack> collected = delegate.outputSource().collectFinal(player).stacks();
        assertEquals(3, collected.size());
        assertEquals(3, collected.get(0).getCount());
        assertEquals(Items.WHEAT_SEEDS, collected.get(1).getItem());
        assertEquals(Items.BOWL, collected.get(2).getItem());
        assertTrue(CreateMillstoneBatchDelegate.isOutputInventoryEmpty(millstone.outputInv));
        delegate.cleanup(player);

        // 4) Cancel BEFORE consumption: must extract unconsumed input directly from public inputInv!
        CreateMillstoneBatchDelegate cancelDelegate = new CreateMillstoneBatchDelegate();
        cancelDelegate.setStorageEndpoint(endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelDelegate.prepare(player, recipeId, overworld.location(), pos).state());
        assertTrue(cancelDelegate.startPreparedOperation(player, List.of(new ItemStack(Items.WHEAT, 1)), sharedLedger));
        millstone.timer = 90;

        cancelDelegate.recover(player, "cancelled");
        assertTrue(millstone.inputInv.getStackInSlot(0).isEmpty());
        assertEquals(0, millstone.timer);
        List<ItemStack> recovered = cancelDelegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(1, recovered.size());
        assertEquals(Items.WHEAT, recovered.get(0).getItem());
        assertEquals(1, recovered.get(0).getCount());
    }
}
