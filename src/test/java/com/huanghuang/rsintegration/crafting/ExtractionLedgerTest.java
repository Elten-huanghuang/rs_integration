package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 覆盖不依赖存储后端的账本状态、预留令牌与回收匹配逻辑。 */
class ExtractionLedgerTest extends BootstrapTest {

    @Test
    void recoveredRefundsAreLimitedByExactPhysicalQuantityAndNbt() {
        ItemStack first = new ItemStack(Items.IRON_INGOT, 3);
        ItemStack tagged = new ItemStack(Items.DIAMOND, 2);
        CompoundTag tag = new CompoundTag();
        tag.putInt("owner", 7);
        tagged.setTag(tag);

        List<ItemStack> matched = ExtractionLedger.matchRecoveredRefunds(
                List.of(first, tagged),
                List.of(new ItemStack(Items.IRON_INGOT, 2),
                        new ItemStack(Items.DIAMOND, 2)));

        assertEquals(2, matched.get(0).getCount());
        assertTrue(matched.get(1).isEmpty());
    }

    @Test
    void oneRecoveredStackIsDistributedAcrossCommittedFragmentsOnce() {
        List<ItemStack> matched = ExtractionLedger.matchRecoveredRefunds(
                List.of(new ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 2),
                        new ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 2)),
                List.of(new ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 3)));

        assertEquals(2, matched.get(0).getCount());
        assertEquals(1, matched.get(1).getCount());
    }

    @Test
    void refundsLeaveAnUnmatchedEarlierStackAvailableForLaterFragments() {
        var gold = new ItemStack(Items.GOLD_INGOT, 2);
        var iron = new ItemStack(Items.IRON_INGOT, 4);
        var recovered = List.of(gold, iron);
        var matched = ExtractionLedger.matchRecoveredRefunds(
                List.of(iron.copyWithCount(3), gold, iron.copyWithCount(3), gold), recovered);

        assertEquals(List.of(3, 2, 1, 0), matched.stream().map(ItemStack::getCount).toList());
        assertEquals(2, gold.getCount());
        assertEquals(4, iron.getCount());
    }

    @Test
    void exactAllocationCombinesNetworkAndInventory() {
        assertArrayEquals(new int[]{15, 1},
                ExtractionLedger.allocateExactAcrossSources(16, 15, 1));
        assertArrayEquals(new int[]{1, 11},
                ExtractionLedger.allocateExactAcrossSources(12, 1, 11));
    }

    @Test
    void exactAllocationRejectsInsufficientCombinedAvailability() {
        assertArrayEquals(new int[0],
                ExtractionLedger.allocateExactAcrossSources(16, 14, 1));
    }

    @Test
    void questAllocationConsumesMainInventoryBeforeNetwork() {
        assertArrayEquals(new int[]{12, 8},
                ExtractionLedger.allocateInventoryFirst(20, 12, 35));
        assertArrayEquals(new int[]{20, 0},
                ExtractionLedger.allocateInventoryFirst(20, 23, 0));
    }

    @Test
    void questAllocationSupportsPartialNetworkSubmission() {
        assertArrayEquals(new int[]{0, 19},
                ExtractionLedger.allocateInventoryFirst(20, 0, 19));
    }

    @Test
    void freshLedgerStartsIdleAndEmpty() {
        ExtractionLedger ledger = ExtractionLedger.external();
        assertEquals(ExtractionLedger.State.IDLE, ledger.state());
        assertEquals(0, ledger.size());
        assertFalse(ledger.isCommitted());
    }

    @Test
    void rollbackOnIdleIsNoopAndIdempotent() {
        ExtractionLedger ledger = ExtractionLedger.external();
        // rollback() returns early for IDLE/ROLLED_BACK without a state change.
        ledger.rollback(null);
        assertEquals(ExtractionLedger.State.IDLE, ledger.state());
        ledger.rollback(null);
        assertEquals(ExtractionLedger.State.IDLE, ledger.state());
    }

    @Test
    void closeOnEmptyIdleLedgerIsIdempotent() {
        ExtractionLedger ledger = ExtractionLedger.external();
        ledger.close();
        assertEquals(ExtractionLedger.State.ROLLED_BACK, ledger.state());
        // Second close() is a no-op terminal guard — no exception, no state churn.
        ledger.close();
        assertEquals(ExtractionLedger.State.ROLLED_BACK, ledger.state());
    }

    @Test
    void resetReturnsLedgerToIdle() {
        ExtractionLedger ledger = ExtractionLedger.external();
        ledger.close();
        assertEquals(ExtractionLedger.State.ROLLED_BACK, ledger.state());
        ledger.reset();
        assertEquals(ExtractionLedger.State.IDLE, ledger.state());
        assertEquals(0, ledger.size());
    }

    @Test
    void reservationMarkOnIdleIsZero() {
        ExtractionLedger ledger = ExtractionLedger.external();
        assertEquals(0, ledger.reservationMark());
    }

    @Test
    void tokenSinceZeroIsEmptyWhenNothingReserved() {
        ExtractionLedger ledger = ExtractionLedger.external();
        ExtractionLedger.ReservationToken token = ledger.tokenSince(0);
        assertTrue(token.entryIds().isEmpty());
    }

    @Test
    void tokenSinceRejectsOutOfRangeMark() {
        ExtractionLedger ledger = ExtractionLedger.external();
        assertThrows(IllegalArgumentException.class, () -> ledger.tokenSince(-1));
        assertThrows(IllegalArgumentException.class, () -> ledger.tokenSince(1));
    }

    @Test
    void cancelReservationsSinceRejectsInvalidMarkAndAcceptsCurrentEnd() {
        ExtractionLedger ledger = ExtractionLedger.external();

        ledger.cancelReservationsSince(0);

        assertEquals(0, ledger.size());
        assertThrows(IllegalArgumentException.class, () -> ledger.cancelReservationsSince(-1));
        assertThrows(IllegalArgumentException.class, () -> ledger.cancelReservationsSince(1));
    }

    @Test
    void settleCommittedRejectedWhenNotCommitted() {
        ExtractionLedger ledger = ExtractionLedger.external();
        ExtractionLedger.ReservationToken token =
                new ExtractionLedger.ReservationToken(List.of(1));
        // requireState(COMMITTED) rejects settlement on an IDLE ledger.
        assertThrows(RSICraftException.class, () -> ledger.settleCommitted(token));
    }

    @Test
    void releaseCommittedEntriesRejectedWhenNotCommitted() {
        ExtractionLedger ledger = ExtractionLedger.external();
        assertThrows(RSICraftException.class, () -> ledger.releaseCommittedEntries(List.of()));
    }

    @Test
    void reservationTokenDefensivelyCopiesEntryIds() {
        List<Integer> ids = new ArrayList<>(List.of(1, 2, 3));
        ExtractionLedger.ReservationToken token = new ExtractionLedger.ReservationToken(ids);
        ids.add(4);
        // The token must not observe mutation of the source list.
        assertEquals(List.of(1, 2, 3), token.entryIds());
        // And its own view must be unmodifiable.
        assertThrows(UnsupportedOperationException.class, () -> token.entryIds().add(5));
    }
}
