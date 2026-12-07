package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.ExtractionLedger.ReservationToken;
import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.PlayerUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
    void frozenPlanCreditsMachineNutrientsOnceAndUsesExactExternalStacksAcrossRuns() {
        var taggedFuel = new ItemStack(Items.COAL);
        taggedFuel.getOrCreateTag().putInt("origin", 5);
        var frozenKey = StackKey.of(taggedFuel, true);
        taggedFuel.getOrCreateTag().putInt("origin", 9);
        var paste = new BiomancyNutrientPlan.Supply(frozenKey, 2L, 5, 64);
        var local = new BiomancyNutrientPlan.MachineStock(3, 12, 1, 2);
        var result = BiomancyNutrientPlan.freeze(local, List.of(paste), List.of(7, 8));
        assertNotNull(result);
        assertEquals(new BiomancyNutrientPlan.Run(3, 1,
                List.of(new BiomancyNutrientPlan.Fuel(frozenKey, 1, 5)), 3), result.get(0));
        assertEquals(new BiomancyNutrientPlan.Run(3, 0,
                List.of(new BiomancyNutrientPlan.Fuel(frozenKey, 1, 5)), 0), result.get(1));
        assertEquals(5, result.get(1).externalFuel().get(0).key().toStack().getTag().getInt("origin"));
        assertNull(BiomancyNutrientPlan.freeze(local, List.of(paste), List.of(7, 8, 1)));
        var other = new BiomancyNutrientPlan.MachineStock(0, 12, 0, 0);
        assertNull(BiomancyNutrientPlan.freeze(other, List.of(paste), List.of(7, 8)));
    }

    @Test
    void incompatiblePreferredFuelBacktracksWithoutSpendingItsSupply() {
        var preferred = new BiomancyNutrientPlan.Supply(new StackKey(Items.COAL, null), 1L, 7, 64);
        var fallback = new BiomancyNutrientPlan.Supply(new StackKey(Items.CHARCOAL, null), 2L, 6, 64);
        var local = new BiomancyNutrientPlan.MachineStock(0, 12, 0, 0);
        var result = BiomancyNutrientPlan.freeze(local, List.of(preferred, fallback), List.of(12, 7));
        assertNotNull(result);
        assertEquals(List.of(new BiomancyNutrientPlan.Fuel(fallback.key(), 2, 6)), result.get(0).externalFuel());
        assertEquals(List.of(new BiomancyNutrientPlan.Fuel(preferred.key(), 1, 7)), result.get(1).externalFuel());
        assertNull(BiomancyNutrientPlan.freeze(new BiomancyNutrientPlan.MachineStock(6, 12, 1, 7),
                List.of(fallback), List.of(12)));
    }

    @Test
    void ignitionRejectsLostNutrientsAndFuelSlotChangesBeforeConsumingExternalFuel() {
        var paste = new BiomancyNutrientPlan.Supply(new StackKey(Items.COAL, null), 1L, 5, 64);
        var local = new BiomancyNutrientPlan.MachineStock(3, 12, 1, 2);
        var result = BiomancyNutrientPlan.freeze(local, List.of(paste), List.of(10));
        assertNotNull(result);
        var plan = result.get(0);
        assertTrue(BiomancyNutrientPlan.canReplay(plan, local, 10));
        assertFalse(BiomancyNutrientPlan.canReplay(plan,
                new BiomancyNutrientPlan.MachineStock(2, 12, 1, 2), 10));
        assertFalse(BiomancyNutrientPlan.canReplay(plan,
                new BiomancyNutrientPlan.MachineStock(3, 12, 2, 2), 10));
        assertFalse(BiomancyNutrientPlan.canReplay(plan,
                new BiomancyNutrientPlan.MachineStock(3, 9, 1, 2), 10));
    }

    @Test
    void exhaustedSearchAndCancellationAreDifferentFromUnavailableFuel() {
        var local = new BiomancyNutrientPlan.MachineStock(0, 12, 0, 0);
        assertNull(BiomancyNutrientPlan.freeze(local, List.of(), List.of(1)));
        assertThrows(BiomancyNutrientPlan.Limit.class,
                () -> BiomancyNutrientPlan.freeze(local, List.of(), Collections.nCopies(257, 1)));
        Thread.currentThread().interrupt();
        try {
            assertThrows(CancellationException.class, () -> BiomancyNutrientPlan.freeze(local, List.of(), List.of(1)));
        } finally {
            Thread.interrupted();
        }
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
        load.changingMachine();
        assertTrue(load.finish(false, false, () -> true));
        load.finish(false, false, () -> true);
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
        load.changingMachine();
        assertFalse(load.finish(false, true, () -> fail("已消耗的营养不得恢复")));
        load.finish(false, false, () -> true);
        verify(ledger).settleAllCommitted();
        verify(ledger, never()).refundCommittedToEndpoint(null, null);
    }

    @Test
    void fuelDebitedBeforeBindingBecomesStaleRefundsWithoutTouchingReplacementMachine() {
        var endpoint = mock(CraftStorageEndpoint.class);
        var player = mock(ServerPlayer.class);
        var ledger = mock(ExtractionLedger.class);
        var load = new BiomancyFuelLoad(endpoint, player);
        load.track(ledger);
        assertTrue(load.finish(false, false, () -> fail("未经发料的机器不能写回旧营养值")));
        verify(ledger).refundCommittedToEndpoint(endpoint, player);
        verify(ledger, never()).settleAllCommitted();
    }

    @Test
    void partialHandoffRefundsOnlyUnplacedTokensWhenMachineCannotBeRestored() {
        var endpoint = mock(CraftStorageEndpoint.class);
        var player = mock(ServerPlayer.class);
        var ledger = mock(ExtractionLedger.class);
        var first = new ReservationToken(List.of(1));
        var second = new ReservationToken(List.of(2, 3));
        var load = new BiomancyFuelLoad(endpoint, player);
        load.track(ledger, List.of(first, second));
        load.changingMachine();
        load.handingOff(first);
        assertFalse(load.finish(false, false, () -> false));
        load.finish(false, false, () -> false);
        verify(ledger).refundCommittedToEndpoint(second, endpoint, player);
        verify(ledger, never()).refundCommittedToEndpoint(first, endpoint, player);
        verify(ledger).settleAllCommitted();
    }

    @Test
    void failedStartReturnsTheExactDebitedFuelFromTheRealLedgerOnlyOnce() throws Exception {
        var player = mock(ServerPlayer.class);
        var server = ServerPlayer.class.getField("server");
        server.setAccessible(true);
        server.set(player, mock(MinecraftServer.class));
        var inventory = new Inventory(player);
        when(player.getInventory()).thenReturn(inventory);
        var original = new ItemStack(Items.CHARCOAL, 2);
        original.getOrCreateTag().putInt("origin", 41);
        var other = original.copyWithCount(1);
        other.getOrCreateTag().putInt("origin", 99);
        inventory.setItem(0, original.copy());
        inventory.setItem(1, other);
        try (var playerUtils = mockStatic(PlayerUtils.class); var ledger = MaterialAccess.EXTERNAL.newLedger()) {
            playerUtils.when(() -> PlayerUtils.safeGiveToStorage(eq(player), any(ItemStack.class), isNull()))
                    .thenAnswer(call -> {
                        ItemStack stack = call.getArgument(1);
                        inventory.setItem(0, stack.copyWithCount(stack.getCount() + inventory.getItem(0).getCount()));
                        return true;
                    });
            int mark = ledger.reservationMark();
            assertEquals(2, ledger.reserveExactAcrossNetworkAndInventory(original, 2, null, player).getCount());
            var token = ledger.tokenSince(mark);
            assertTrue(ledger.commitToEndpoint(null, player));
            assertTrue(inventory.getItem(0).isEmpty());
            assertSame(other, inventory.getItem(1));

            var load = new BiomancyFuelLoad(null, player);
            load.track(ledger, List.of(token));
            load.changingMachine();
            load.handingOff(token);
            assertTrue(load.finish(false, false, () -> true));
            load.finish(false, false, () -> true);
            assertTrue(ItemStack.matches(original, inventory.getItem(0)));
            assertSame(other, inventory.getItem(1));
        }
    }
}
