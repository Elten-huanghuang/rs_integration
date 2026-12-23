package com.huanghuang.rsintegration.feature.villager;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.SessionCraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VillagerRestockRequestPacketTest extends BootstrapTest {
    private static final StorageBackendId BACKEND = new StorageBackendId("test");

    @Test
    void untaggedTradeAcceptsTaggedInventoryStacksWithoutCombiningDifferentTags() {
        var trade = new Trade(new ItemStack(Items.WHEAT, 20));
        trade.inventory.setItem(9, variant("a", 11));
        trade.inventory.setItem(10, variant("b", 24));
        trade.inventory.setItem(11, variant("b", 40));

        var result = trade.restock(null);

        assertEquals(VillagerRestockResultPacket.Status.COMPLETE, result.status());
        assertEquals(64, result.inventoryCount());
        assertStack(variant("b", 64), trade.payment());
        assertStack(variant("a", 11), trade.inventory.getItem(9));
        assertFalse(trade.menu.getSlot(2).getItem().isEmpty());
    }

    @Test
    void taggedTradeRequiresItsTagsButAcceptsAdditionalTagsFromStorage() {
        ItemStack cost = variant("required", 15);
        var trade = new Trade(cost);
        ItemStack extra = variant("required", 64);
        extra.getOrCreateTag().putBoolean("extra", true);
        trade.inventory.setItem(9, variant("wrong", 64));
        trade.inventory.setItem(10, extra.copyWithCount(3));
        StorageSession session = trade.storage();
        when(session.snapshotItems(trade.player, Set.of(Items.WHEAT))).thenReturn(
                StorageSnapshotResult.success(new StorageSnapshot(BACKEND, List.of(
                        new StoredItem(key(variant("wrong", 1)), 100),
                        new StoredItem(key(extra), 61)))));
        when(session.extractExact(trade.player, key(extra), 61, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 61, List.of(extra.copyWithCount(61))));

        var result = trade.restock(new SessionCraftStorageEndpoint(session));

        assertEquals(VillagerRestockResultPacket.Status.COMPLETE, result.status());
        assertEquals(3, result.inventoryCount());
        assertEquals(61, result.rsCount());
        assertStack(extra, trade.payment());
        assertStack(variant("wrong", 64), trade.inventory.getItem(9));
        assertFalse(trade.menu.getSlot(2).getItem().isEmpty());
    }

    @Test
    void usableNetworkVariantWinsOverInventoryThatCannotPayForOneTrade() {
        var trade = new Trade(new ItemStack(Items.WHEAT, 20));
        trade.inventory.setItem(9, variant("a", 1));
        ItemStack stored = variant("b", 64);
        StorageSession session = trade.storage();
        when(session.snapshotItems(trade.player, Set.of(Items.WHEAT))).thenReturn(
                StorageSnapshotResult.success(new StorageSnapshot(BACKEND, List.of(new StoredItem(key(stored), 64)))));
        when(session.extractExact(trade.player, key(stored), 64, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 64, List.of(stored)));

        var result = trade.restock(new SessionCraftStorageEndpoint(session));

        assertEquals(VillagerRestockResultPacket.Status.COMPLETE, result.status());
        assertStack(stored, trade.payment());
        assertStack(variant("a", 1), trade.inventory.getItem(9));
    }

    @Test
    void existingPaymentKeepsItsIdentityAndUpdatesTheResultWhenToppedUp() {
        var trade = new Trade(new ItemStack(Items.WHEAT, 20));
        trade.menu.getSlot(0).set(variant("existing", 2));
        trade.inventory.setItem(9, new ItemStack(Items.WHEAT, 64));
        ItemStack stored = variant("existing", 18);
        StorageSession session = trade.storage();
        when(session.extractExact(trade.player, key(stored), 62, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 62, List.of(stored)));

        var result = trade.restock(new SessionCraftStorageEndpoint(session));

        assertEquals(VillagerRestockResultPacket.Status.PARTIAL, result.status());
        assertEquals(0, result.inventoryCount());
        assertEquals(18, result.rsCount());
        assertStack(stored.copyWithCount(20), trade.payment());
        assertEquals(44, result.missing().get(0).count());
        assertStack(stored.copyWithCount(1), result.missing().get(0).stack());
        assertFalse(trade.menu.getSlot(2).getItem().isEmpty());
    }

    @Test
    void unstackableStorageResponseIsRefundedEvenWhenItsBackendKeyMatches() {
        var trade = new Trade(new ItemStack(Items.WHEAT, 20));
        ItemStack payment = variant("existing", 2);
        ItemStack wrongVariant = variant("different", 18);
        trade.menu.getSlot(0).set(payment);
        StorageSession session = trade.storage();
        doReturn(key(payment)).when(session).itemKey(any());
        when(session.extractExact(trade.player, key(payment), 62, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 62, List.of(wrongVariant)));
        when(session.insert(eq(trade.player), argThat(stack -> ItemStack.matches(wrongVariant, stack)), eq(false)))
                .thenReturn(
                StorageOperationResult.inserted(StorageOperationMode.PERFORM, wrongVariant, ItemStack.EMPTY));

        var result = trade.restock(new SessionCraftStorageEndpoint(session));

        assertEquals(VillagerRestockResultPacket.Status.PARTIAL, result.status());
        assertEquals(0, result.rsCount());
        assertStack(payment, trade.payment());
        assertTrue(trade.menu.getSlot(2).getItem().isEmpty());
        verify(session).insert(eq(trade.player), argThat(stack -> ItemStack.matches(wrongVariant, stack)), eq(false));
    }

    @Test
    void twoPaymentsKeepTheirOwnTagRequirements() {
        var trade = new Trade(new ItemStack(Items.WHEAT, 20), variant("required", 15));
        trade.inventory.setItem(9, variant("required", 64));
        ItemStack plain = new ItemStack(Items.WHEAT, 30);
        trade.inventory.setItem(10, plain.copy());

        trade.restock(null);

        assertStack(plain, trade.payment());
        assertStack(variant("required", 64), trade.menu.getSlot(1).getItem());
        assertFalse(trade.menu.getSlot(2).getItem().isEmpty());
    }

    @Test
    void soldOutTradeDoesNotWithdrawAnotherBatch() {
        var trade = new Trade(new ItemStack(Items.WHEAT, 32));
        trade.inventory.setItem(9, new ItemStack(Items.WHEAT, 64));
        trade.menu.getOffers().get(0).setToOutOfStock();
        var result = VillagerRestockRequestPacket.restock(trade.player, trade.menu, 0, () -> {
            throw new AssertionError("售罄时不应访问存储网络");
        });
        assertEquals(VillagerRestockResultPacket.Status.INVALID, result.status());
        assertTrue(trade.payment().isEmpty());
        assertEquals(64, trade.inventory.getItem(9).getCount());
    }

    @Test
    void blockedPaymentSlotDoesNotExtractOrOverwriteItems() {
        var trade = new Trade(new ItemStack(Items.WHEAT));
        for (int i = 0; i < trade.inventory.items.size(); i++) {
            trade.inventory.setItem(i, new ItemStack(Items.DIRT, 64));
        }
        trade.menu.getSlot(0).set(new ItemStack(Items.DIAMOND, 5));

        var result = VillagerRestockRequestPacket.restock(trade.player, trade.menu, 0, () -> {
            throw new AssertionError("blocked payment must not access storage");
        });

        assertEquals(VillagerRestockResultPacket.Status.INVALID, result.status());
        assertStack(new ItemStack(Items.DIAMOND, 5), trade.payment());
    }

    @Test
    void cannotViewStorageStillAllowsExactExtraction() {
        ItemStack cost = new ItemStack(Items.WHEAT);
        var trade = new Trade(cost);
        StorageSession session = trade.storage();
        when(session.snapshotItems(trade.player, Set.of(Items.WHEAT))).thenReturn(
                StorageSnapshotResult.failure(StorageSnapshotStatus.DENIED));
        when(session.extractExact(trade.player, key(cost), 64, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 64, List.of(cost.copyWithCount(64))));

        var result = trade.restock(new SessionCraftStorageEndpoint(session));

        assertEquals(VillagerRestockResultPacket.Status.COMPLETE, result.status());
        verify(session).extractExact(trade.player, key(cost), 64, false);
        assertStack(cost.copyWithCount(64), trade.payment());
    }

    private static ItemStack variant(String value, int count) {
        ItemStack stack = new ItemStack(Items.WHEAT, count);
        stack.getOrCreateTag().putString("variant", value);
        return stack;
    }

    private static void assertStack(ItemStack expected, ItemStack actual) {
        assertTrue(ItemStack.matches(expected, actual));
    }

    private static StorageItemKey key(ItemStack stack) {
        return StorageItemKey.fromItemStack(BACKEND, stack);
    }

    private static final class Trade {
        private final ServerPlayer player = mock(ServerPlayer.class);
        private final Inventory inventory = new Inventory(player);
        private final MerchantMenu menu;

        private Trade(ItemStack cost) {
            this(cost, ItemStack.EMPTY);
        }

        private Trade(ItemStack costA, ItemStack costB) {
            Merchant merchant = mock(Merchant.class);
            MerchantOffers offers = new MerchantOffers();
            offers.add(new MerchantOffer(costA, costB, new ItemStack(Items.EMERALD), 12, 1, 0.05F));
            when(merchant.getOffers()).thenReturn(offers);
            menu = new MerchantMenu(1, inventory, merchant);
        }

        private StorageSession storage() {
            StorageSession session = mock(StorageSession.class);
            when(session.hasPermission(player, StoragePermission.EXTRACT)).thenReturn(true);
            when(session.itemKey(any())).thenAnswer(call -> key(call.getArgument(0)));
            return session;
        }

        private VillagerRestockResultPacket restock(CraftStorageEndpoint endpoint) {
            return VillagerRestockRequestPacket.restock(player, menu, 0, () -> endpoint);
        }

        private ItemStack payment() {
            return menu.getSlot(0).getItem();
        }
    }
}
