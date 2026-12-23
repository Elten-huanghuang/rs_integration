package com.huanghuang.rsintegration.feature.villager.client;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockResultPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.huanghuang.rsintegration.feature.villager.client.VillagerRestockClient.Decision.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VillagerRestockClientTest extends BootstrapTest {
    private static MerchantOffer offer() {
        return new MerchantOffer(new ItemStack(Items.EMERALD), new ItemStack(Items.BREAD, 3), 8, 1, 0.05f);
    }

    private static MerchantOffers offers(MerchantOffer... trades) {
        var offers = new MerchantOffers();
        offers.addAll(List.of(trades));
        return offers;
    }

    @Test
    void autoTradeRequestsStorageOnlyWhenPaymentIsMissingAndNoRequestIsOutstanding() {
        var refill = new VillagerRestockClient.Refill();
        assertEquals(RESTOCK, refill.next(false, false));
        assertEquals(WAIT, refill.next(false, false));
        assertEquals(WAIT, refill.next(true, true));
        assertTrue(refill.accept(new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.PARTIAL, 0, 15, List.of())));
        assertEquals(WAIT, refill.next(false, false));
        assertEquals(MOVE, refill.next(true, true));
        refill.reset();
        assertEquals(RESTOCK, refill.next(false, false));
        assertFalse(refill.accept(new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.PARTIAL, 0, 0, List.of())));
    }

    @Test
    void refillNeverRetriesAfterTimeoutOrUnusablePayment() {
        var refill = new VillagerRestockClient.Refill();
        assertEquals(RESTOCK, refill.next(false, false));
        for (int i = 1; i < 100; i++) assertEquals(WAIT, refill.next(false, false));
        assertEquals(STOP, refill.next(false, false));
        refill.reset();
        assertEquals(RESTOCK, refill.next(false, false));
        assertTrue(refill.accept(new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.PARTIAL, 0, 1, List.of())));
        for (int i = 1; i < 10; i++) assertEquals(WAIT, refill.next(false, false));
        assertEquals(STOP, refill.next(false, false));
        refill.reset();
        assertEquals(WAIT, refill.next(false, true));
        assertEquals(MOVE, refill.next(true, true));
    }

    @Test
    void refillRequestTimesOutOnceAndPartialRefillCanStillTrade() {
        var refill = new VillagerRestockClient.Refill();
        assertEquals(RESTOCK, refill.next(false, false));
        for (int i = 1; i < 100; i++) assertEquals(WAIT, refill.next(false, false));
        assertEquals(STOP, refill.next(false, false));
        refill.reset();
        assertEquals(RESTOCK, refill.next(false, false));
        assertTrue(refill.accept(new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.PARTIAL, 1, 0, List.of())));
        assertEquals(MOVE, refill.next(true, true));
    }

    @Test
    void autoTradeRecognizesEitherPaymentOrderWithoutChangingSlots() {
        var selected = new MerchantOffer(new ItemStack(Items.EMERALD, 2), new ItemStack(Items.BOOK),
                new ItemStack(Items.BREAD, 3), 8, 1, 0.05f);
        var book = new ItemStack(Items.BOOK);
        var emeralds = new ItemStack(Items.EMERALD, 2);
        assertTrue(VillagerRestockClient.paymentReady(selected, book, emeralds));
        assertTrue(VillagerRestockClient.paymentReady(selected, emeralds, book));
        assertFalse(VillagerRestockClient.paymentReady(selected, book, new ItemStack(Items.DIAMOND)));
        assertFalse(VillagerRestockClient.paymentReady(offer(), ItemStack.EMPTY, ItemStack.EMPTY));
        assertEquals(1, book.getCount());
        assertEquals(2, emeralds.getCount());
    }

    @Test
    void autoTradeRequiresOutputSpaceBeforeWithdrawingPaymentFromStorage() {
        var bread = new ItemStack(Items.BREAD, 3);
        assertTrue(VillagerRestockClient.canAcceptOneResult(List.of(ItemStack.EMPTY), bread));
        assertTrue(VillagerRestockClient.canAcceptOneResult(List.of(new ItemStack(Items.BREAD, 61)), bread));
        assertFalse(VillagerRestockClient.canAcceptOneResult(List.of(new ItemStack(Items.BREAD, 63)), bread));
        assertFalse(VillagerRestockClient.canAcceptOneResult(List.of(new ItemStack(Items.STONE, 64)), bread));
    }

    @Test
    void tradesAcrossThreeBatchesAndStopsBeforeRequestingMoreAfterSellout() {
        var player = mock(ServerPlayer.class);
        var inventory = new Inventory(player);
        when(player.getInventory()).thenReturn(inventory);
        var merchant = mock(Merchant.class);
        when(merchant.isClientSide()).thenReturn(true);
        when(merchant.getTradingPlayer()).thenReturn(player);
        var selected = new MerchantOffer(new ItemStack(Items.WHEAT, 32), new ItemStack(Items.EMERALD), 5, 1, 0.05f);
        when(merchant.getOffers()).thenReturn(offers(selected));
        doAnswer(call -> {
            selected.increaseUses();
            return null;
        }).when(merchant).notifyTrade(selected);
        var menu = new MerchantMenu(1, inventory, merchant);
        var loop = new VillagerRestockClient.Refill();
        menu.getSlot(0).set(new ItemStack(Items.WHEAT, 64));
        assertEquals(MOVE, loop.step(menu, 0, inventory.items));
        menu.clicked(2, 0, ClickType.QUICK_MOVE, player);
        assertEquals(2, selected.getUses());

        assertEquals(RESTOCK, loop.step(menu, 0, inventory.items));
        menu.getSlot(0).set(new ItemStack(Items.WHEAT, 64));
        assertEquals(WAIT, loop.step(menu, 0, inventory.items), "槽位早于回包同步时不能再次提交");
        assertTrue(loop.accept(new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.COMPLETE, 0, 64, List.of())));
        assertEquals(MOVE, loop.step(menu, 0, inventory.items));
        menu.clicked(2, 0, ClickType.QUICK_MOVE, player);
        assertEquals(4, selected.getUses());

        assertEquals(RESTOCK, loop.step(menu, 0, inventory.items));
        assertTrue(loop.accept(new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.NO_NETWORK, 32, 0, List.of())));
        assertEquals(WAIT, loop.step(menu, 0, inventory.items));
        menu.getSlot(0).set(new ItemStack(Items.WHEAT, 32));
        assertEquals(MOVE, loop.step(menu, 0, inventory.items));
        menu.clicked(2, 0, ClickType.QUICK_MOVE, player);
        assertEquals(5, inventory.countItem(Items.EMERALD));
        assertTrue(selected.isOutOfStock());
        assertEquals(STOP, loop.step(menu, 0, inventory.items));
    }

    @Test
    void neverResubmitsAnUnchangedTradeOrTakesAnotherOffersResult() {
        var merchant = mock(Merchant.class);
        when(merchant.getOffers()).thenReturn(offers(offer(), offer()));
        var inventory = new Inventory(mock(ServerPlayer.class));
        var menu = new MerchantMenu(1, inventory, merchant);
        var loop = new VillagerRestockClient.Refill();
        menu.getSlot(0).set(new ItemStack(Items.EMERALD));
        assertEquals(CONFLICT, loop.step(menu, 1, inventory.items));
        menu.getSlot(2).getItem().setCount(2);
        assertEquals(CONFLICT, loop.step(menu, 0, inventory.items));
        menu.getSlot(2).getItem().setCount(3);
        assertEquals(MOVE, loop.step(menu, 0, inventory.items));
        assertEquals(STOP, loop.step(menu, 0, inventory.items));
    }

    @Test
    void inventoryOnlyRefillIsUsableWithoutStoragePermission() {
        var loop = new VillagerRestockClient.Refill();
        assertEquals(RESTOCK, loop.next(false, false));
        assertTrue(loop.accept(new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.NO_PERMISSION, 1, 0, List.of())));
        assertEquals(MOVE, loop.next(true, true));
    }

    @Test
    void quickMoveNeverPaysForPartialOutputAtTheEndOfABatch() {
        for (int space : new int[]{2, 3, 4, 5, 6}) {
            var player = mock(ServerPlayer.class);
            var inventory = new Inventory(player);
            when(player.getInventory()).thenReturn(inventory);
            var merchant = mock(Merchant.class);
            when(merchant.isClientSide()).thenReturn(true);
            when(merchant.getTradingPlayer()).thenReturn(player);
            var offers = offers(offer());
            when(merchant.getOffers()).thenReturn(offers);
            var menu = new MerchantMenu(1, inventory, merchant);
            for (int i = 0; i < inventory.items.size(); i++) inventory.setItem(i, new ItemStack(Items.STONE, 64));
            inventory.setItem(1, new ItemStack(Items.BREAD, 64 - space));
            menu.getSlot(0).set(new ItemStack(Items.EMERALD, 2));
            var action = VillagerRestockClient.checkBatch(inventory.items, offers, 0,
                    menu.getSlot(0).getItem(), menu.getSlot(1).getItem());
            assertEquals(space == 6 ? MOVE : FULL, action);
            if (action == MOVE) {
                menu.clicked(2, 0, ClickType.QUICK_MOVE, player);
            }
            int paid = 2 - menu.getSlot(0).getItem().getCount();
            assertEquals(space == 6 ? 2 : 0, paid, "剩余空间：" + space);
            assertEquals(3 * paid, inventory.getItem(1).getCount() - (64 - space));
        }
    }

    @Test
    void batchRespectsSecondPaymentReversedSlotsAndRemainingUses() {
        var selected = new MerchantOffer(new ItemStack(Items.EMERALD, 2), new ItemStack(Items.BOOK),
                new ItemStack(Items.BREAD, 3), 2, 1, 0.05f);
        var emeralds = new ItemStack(Items.EMERALD, 8);
        var books = new ItemStack(Items.BOOK, 2);
        var roomForOne = List.of(new ItemStack(Items.BREAD, 62), new ItemStack(Items.BREAD, 63));
        var offers = offers(offer(), selected);
        assertEquals(FULL, VillagerRestockClient.checkBatch(roomForOne, offers, 1, books, emeralds));
        assertEquals(MOVE, VillagerRestockClient.checkBatch(roomForOne, offers, 1, books.copyWithCount(1), emeralds));
        assertEquals(MOVE, VillagerRestockClient.checkBatch(roomForOne, offers, 1, emeralds.copyWithCount(3), books));
        selected.increaseUses();
        assertEquals(MOVE, VillagerRestockClient.checkBatch(roomForOne, offers, 1, emeralds, books));
        assertEquals(STOP, VillagerRestockClient.checkBatch(roomForOne, offers, 1, emeralds, ItemStack.EMPTY));
    }

    @Test
    void batchCanReversePaymentOrderBetweenTradesWithoutTouchingInputs() {
        var selected = new MerchantOffer(new ItemStack(Items.EMERALD, 2), new ItemStack(Items.EMERALD),
                new ItemStack(Items.BREAD, 3), 8, 1, 0.05f);
        var first = new ItemStack(Items.EMERALD, 3);
        var second = first.copy();
        assertEquals(FULL, VillagerRestockClient.checkBatch(List.of(new ItemStack(Items.BREAD, 60)), offers(selected), 0, first, second));
        assertEquals(MOVE, VillagerRestockClient.checkBatch(List.of(new ItemStack(Items.BREAD, 58)), offers(selected), 0, first, second));
        assertEquals(3, first.getCount());
        assertEquals(3, second.getCount());
        assertEquals(0, selected.getUses());
    }

    @Test
    void firstRowCannotChainIntoAnotherOfferForTheSameItem() {
        var costly = new MerchantOffer(new ItemStack(Items.EMERALD, 2), new ItemStack(Items.BREAD, 5), 8, 1, 0.05f);
        assertEquals(CONFLICT, VillagerRestockClient.checkBatch(List.of(ItemStack.EMPTY), offers(costly, offer()), 0,
                new ItemStack(Items.EMERALD, 3), ItemStack.EMPTY));
    }

    @Test
    void emptySlotDoesNotFitTwoNonStackableResults() {
        var selected = new MerchantOffer(new ItemStack(Items.EMERALD), new ItemStack(Items.BOW), 8, 1, 0.05f);
        assertEquals(FULL, VillagerRestockClient.checkBatch(List.of(ItemStack.EMPTY), offers(selected), 0,
                new ItemStack(Items.EMERALD, 2), ItemStack.EMPTY));
        assertEquals(MOVE, VillagerRestockClient.checkBatch(List.of(ItemStack.EMPTY, ItemStack.EMPTY), offers(selected), 0,
                new ItemStack(Items.EMERALD, 2), ItemStack.EMPTY));
    }
}
