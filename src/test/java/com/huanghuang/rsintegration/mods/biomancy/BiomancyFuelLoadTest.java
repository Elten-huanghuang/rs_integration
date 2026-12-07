package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class BiomancyFuelLoadTest extends BootstrapTest {
    @Test
    void physicalNutrientCostCanReadExactStagedContentsWithoutWritingTheMachine() {
        var machine = new ItemStackHandler(1);
        var food = new ItemStack(Items.GOLDEN_CARROT, 2);
        food.getOrCreateTag().putInt("test_variant", 17);
        var staged = new SimpleContainer(1);
        assertTrue(BiomancyBatchDelegate.stageInputs(machine, staged, List.of(food)));
        assertTrue(ItemStack.matches(food, staged.getItem(0)));
        assertNotSame(food, staged.getItem(0));
        assertTrue(machine.getStackInSlot(0).isEmpty());

        machine.setStackInSlot(0, new ItemStack(Items.APPLE));
        assertFalse(BiomancyBatchDelegate.stageInputs(machine, new SimpleContainer(1), List.of(food)));
        assertTrue(machine.getStackInSlot(0).is(Items.APPLE));
    }

    @Test
    void machineCannotAbsorbAFuelItemWhoseWholeValueExceedsRemainingCapacity() {
        assertEquals(0, BiomancyFuelPolicy.absorbableItems(4, 5));
        assertEquals(1, BiomancyFuelPolicy.absorbableItems(9, 5));
        assertEquals(1, BiomancyFuelPolicy.requiredItems(8, 5, BiomancyFuelPolicy.absorbableItems(9, 5)));
    }

    @Test
    void rejectionsReturnPasteAndFallbackFuelThroughTheirOriginalLedgers() {
        var endpoint = mock(CraftStorageEndpoint.class);
        var player = mock(ServerPlayer.class);
        var paste = mock(ExtractionLedger.class);
        var fallback = mock(ExtractionLedger.class);
        var load = new BiomancyFuelLoad(endpoint, player);
        load.track(paste);
        load.track(fallback);
        load.finish(true);
        load.finish(true);
        verify(paste).refundCommittedToEndpoint(endpoint, player);
        verify(fallback).refundCommittedToEndpoint(endpoint, player);
        verify(paste, never()).settleAllCommitted();
        verify(fallback, never()).settleAllCommitted();
    }

    @Test
    void fuelAlreadyConvertedIntoConsumedNutrientsCannotBeRefunded() {
        var ledger = mock(ExtractionLedger.class);
        var load = new BiomancyFuelLoad(null, null);
        load.track(ledger);
        load.finish(false);
        load.finish(true);
        verify(ledger).settleAllCommitted();
        verify(ledger, never()).refundCommittedToEndpoint(null, null);
    }
}
