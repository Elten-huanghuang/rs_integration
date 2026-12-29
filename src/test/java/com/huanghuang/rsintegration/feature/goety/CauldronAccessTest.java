package com.huanghuang.rsintegration.feature.goety;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.goety.brewing.CauldronAccess;
import com.huanghuang.rsintegration.feature.goety.brewing.CauldronCraft;
import com.huanghuang.rsintegration.api.storage.RSIStorageApi;
import com.huanghuang.rsintegration.api.storage.StorageLink;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.feature.goety.integration.RsiStorageLink;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;

class CauldronAccessTest extends BootstrapTest {
    @Test
    void emptyAndPlainWaterCauldronsAllowTheSameIdleEntry() {
        // 空锅与清水锅都是 IDLE；水位不应成为进入编辑器的限制。
        assertTrue(CauldronAccess.canOpen("IDLE", false, false));
        assertFalse(CauldronAccess.canOpen("IDLE", true, false));
        assertFalse(CauldronAccess.canOpen("IDLE", false, true));
        assertTrue(CauldronAccess.canOpen("CRAFTED", true, false));
        assertFalse(CauldronAccess.canOpen("CRAFTING", true, false));
    }

    @Test
    void potionWasteAndPreparedOrRunningRecipesCannotBeReopened() {
        for (String mode : List.of("BREWING", "CRAFTING", "COMPLETED", "CRAFTED", "FAILED")) {
            assertFalse(CauldronAccess.canOpen(mode, false, false), mode);
            assertFalse(CauldronAccess.canOpen(mode, true, true), mode);
        }
    }

    @Test
    void bothPreviousDefaultListsGainCauldronWaterWithoutChangingCustomLists() {
        var defaults = RSIntegrationConfig.DEFAULT_FREE_WATER_MACHINES;
        assertEquals(defaults, RSIntegrationConfig.migrateFreeWaterMachines(6,
                defaults.subList(0, defaults.size() - 2)));
        assertEquals(defaults, RSIntegrationConfig.migrateFreeWaterMachines(7,
                defaults.subList(0, defaults.size() - 1)));
        assertEquals(List.of(), RSIntegrationConfig.migrateFreeWaterMachines(7, List.of()));
        var custom = List.of("eidolon_crucible");
        assertEquals(custom, RSIntegrationConfig.migrateFreeWaterMachines(7, custom));
        assertEquals(custom, RSIntegrationConfig.migrateFreeWaterMachines(8, custom));
    }

    @Test
    void sharedVirtualCandleConfigurationAccepts1024ButRejectsLargerValues() {
        ForgeConfigSpec.ValueSpec spec = RSIntegrationConfig.COMMON_SPEC.getSpec()
                .get(RSIntegrationConfig.GOETY_BRAZIER_VIRTUAL_CANDLE_COUNT.getPath());
        assertTrue(spec.test(1024));
        assertFalse(spec.test(1025));
        assertFalse(spec.test(0));
    }

    @Test
    void cauldronIngredientsRespectQuantitiesAndOverlappingAlternatives() {
        var stock = new ArrayList<CauldronCraft.Stock>();
        stock.add(new CauldronCraft.Stock(new ItemStack(Items.APPLE), 1L));
        stock.add(new CauldronCraft.Stock(new ItemStack(Items.CARROT), 1L));
        var apple = Ingredient.of(Items.APPLE);
        var flexible = Ingredient.of(Items.APPLE, Items.CARROT);
        var matched = CauldronCraft.allocate(List.of(flexible, apple), stock);
        assertEquals(2, matched.size());
        assertTrue(matched.get(0).is(Items.CARROT));
        assertTrue(matched.get(1).is(Items.APPLE));
        assertTrue(CauldronCraft.allocate(List.of(apple, apple), stock).isEmpty());
        stock.set(0, new CauldronCraft.Stock(new ItemStack(Items.APPLE), 2L));
        assertEquals(2, CauldronCraft.allocate(List.of(apple, apple), stock).size());
    }

    @Test
    void collectionRequiresActualNativeTransitionIncludingExtraYield() {
        // 正常领取不增加额外计数；奖励领取只有计数增长而没有液位变化。
        assertTrue(CauldronAccess.craftTakeAccepted(3, 0, 2, 0));
        assertTrue(CauldronAccess.craftTakeAccepted(1, 3, 0, 3));
        assertTrue(CauldronAccess.craftTakeAccepted(3, 1, 3, 2));
        assertFalse(CauldronAccess.craftTakeAccepted(3, 1, 3, 1));
        assertFalse(CauldronAccess.craftTakeAccepted(3, 1, 3, 3));
        assertFalse(CauldronAccess.craftTakeAccepted(3, 1, 1, 1));
        assertFalse(CauldronAccess.craftTakeAccepted(3, -1, 2, -1));
        assertFalse(CauldronAccess.craftTakeAccepted(3, 1, -1, 1));
    }

    @Test
    void originalCraftAndReloadedDirectoryCanHaveDifferentContainerRules() {
        var id = ResourceLocation.parse("rsi:test");
        var output = new ItemStack(Items.APPLE);
        var ingredients = List.of(Ingredient.of(Items.CARROT));
        var original = new CauldronCraft(id, output, ingredients, Ingredient.of(Items.GLASS_BOTTLE), 1, 3);
        var reloaded = new CauldronCraft(id, output, ingredients, Ingredient.of(Items.BUCKET), 1, 3);
        assertTrue(original.acceptsContainer(new ItemStack(Items.GLASS_BOTTLE)));
        assertFalse(original.acceptsContainer(new ItemStack(Items.BUCKET)));
        assertTrue(reloaded.acceptsContainer(new ItemStack(Items.BUCKET)));
        assertTrue(original.matchesClaimOutput(reloaded, output.copy()));
        assertFalse(original.acceptsContainer(ItemStack.EMPTY));
        var changed = new CauldronCraft(id, new ItemStack(Items.POTATO), ingredients,
                Ingredient.of(Items.BUCKET), 500, 1);
        // 不能把重载后现行配方计算得到的新产物当成原批次产物，即使二者的 ID 相同。
        assertFalse(original.matchesClaimOutput(changed, changed.output()));
        assertFalse(original.matchesClaimOutput(reloaded, changed.output()));
        assertFalse(original.matchesClaimOutput(changed, output));
        assertFalse(original.matchesClaimOutput(reloaded, output.copyWithCount(2)));
        var tagged = output.copy();
        tagged.setHoverName(Component.literal("新产物"));
        assertFalse(original.matchesClaimOutput(reloaded, tagged));
        var another = new CauldronCraft(ResourceLocation.parse("rsi:other"), output, ingredients,
                Ingredient.of(Items.BUCKET), 1, 3);
        assertFalse(original.matchesClaimOutput(another, output));
        var hand = new CauldronCraft(id, output, ingredients, Ingredient.EMPTY, 1, 3);
        assertTrue(hand.acceptsContainer(ItemStack.EMPTY));
        assertFalse(hand.acceptsContainer(new ItemStack(Items.GLASS_BOTTLE)));
    }

    @Test
    void networkOnlyNamedStacksAreEligibleAndRemainExact() {
        var player = mock(ServerPlayer.class);
        var inventory = new Inventory(player);
        when(player.getInventory()).thenReturn(inventory);
        var named = new ItemStack(Items.APPLE);
        named.setHoverName(Component.literal("指定"));
        var alternative = new ItemStack(Items.APPLE);
        alternative.setHoverName(Component.literal("普通"));
        var backend = new StorageBackendId("refinedstorage");
        var reference = new StorageReference(backend, "test-network");
        var link = mock(StorageLink.class);
        when(link.backendId()).thenReturn(backend.value());
        when(link.networkId()).thenReturn(reference.networkId());

        var session = mock(StorageSession.class);
        when(session.hasPermission(player, StoragePermission.EXTRACT)).thenReturn(true);
        var endpoint = mock(CraftStorageEndpoint.class);
        when(endpoint.session()).thenReturn(session);
        var stocks = new StorageSnapshot(backend, List.of(
                new StoredItem(StorageItemKey.fromItemStack(backend, named), 1L),
                new StoredItem(StorageItemKey.fromItemStack(backend, alternative), Long.MAX_VALUE),
                new StoredItem(StorageItemKey.fromItemStack(backend, new ItemStack(Items.CARROT)), 100L)));
        when(endpoint.snapshot(player, Set.of(Items.APPLE))).thenReturn(StorageSnapshotResult.success(stocks));
        var api = mock(RSIStorageApi.class);
        when(api.isCurrentDefault(player, link)).thenReturn(true);

        try (var services = mockStatic(RSIStorageApi.class);
             var endpoints = mockStatic(CraftStorageEndpoints.class)) {
            services.when(RSIStorageApi::get).thenReturn(Optional.of(api));
            endpoints.when(() -> CraftStorageEndpoints.resolve(reference, player)).thenReturn(Optional.of(endpoint));
            var input = List.of(Ingredient.of(Items.APPLE), StrictNBTIngredient.of(named));
            var matched = RsiStorageLink.select(player, link, input);
            assertEquals(2, matched.size());
            assertTrue(ItemStack.isSameItemSameTags(alternative, matched.get(0)));
            assertTrue(ItemStack.isSameItemSameTags(named, matched.get(1)));
            when(api.extractExact(eq(player), eq(link),
                    argThat(stack -> ItemStack.isSameItemSameTags(named, stack)), eq(1)))
                    .thenReturn(List.of(named.copy()));
            var taken = RsiStorageLink.takeOne(player, link, matched.get(1));
            assertEquals(1, taken.getCount());
            assertTrue(ItemStack.isSameItemSameTags(named, taken));
            verify(api).extractExact(eq(player), eq(link),
                    argThat(stack -> ItemStack.isSameItemSameTags(named, stack)), eq(1));
            // 本地两份足够时不得读取网络快照，且原始 NBT 保持不变。
            inventory.items.set(0, alternative.copy());
            inventory.items.set(1, named.copy());
            var local = RsiStorageLink.select(player, link, input);
            assertEquals(2, local.size());
            assertTrue(ItemStack.isSameItemSameTags(alternative, local.get(0)));
            assertTrue(ItemStack.isSameItemSameTags(named, local.get(1)));
            inventory.items.set(0, ItemStack.EMPTY);
            inventory.items.set(1, ItemStack.EMPTY);
            when(session.hasPermission(player, StoragePermission.EXTRACT)).thenReturn(false);
            assertTrue(RsiStorageLink.select(player, link, input).isEmpty());
            verify(endpoint, times(1)).snapshot(player, Set.of(Items.APPLE));
            verify(endpoint, never()).snapshot(player);
        }
    }

    @Test
    void allocationPreservesActualEmptyCompoundInsteadOfRecreatingUntaggedStack() {
        var stack = new ItemStack(Items.APPLE);
        stack.setTag(new CompoundTag());
        var selected = CauldronCraft.allocate(List.of(Ingredient.of(Items.APPLE)),
                List.of(new CauldronCraft.Stock(stack, 1L)));
        assertEquals(1, selected.size());
        assertNotNull(selected.get(0).getTag());
        assertTrue(selected.get(0).getTag().isEmpty());
    }

    @Test
    void overlappingAssignmentsMatchSmallExhaustiveOracle() {
        var random = new Random(94218);
        var items = List.of(Items.APPLE, Items.CARROT, Items.COD, Items.POTATO);
        for (int trial = 0; trial < 250; trial++) {
            var inputs = new ArrayList<Ingredient>();
            var stocks = new ArrayList<CauldronCraft.Stock>();
            int[] quantities = new int[items.size()];
            for (int i = 0; i < items.size(); i++) {
                quantities[i] = random.nextInt(3);
                stocks.add(new CauldronCraft.Stock(new ItemStack(items.get(i)), quantities[i]));
            }
            int n = 1 + random.nextInt(6);
            for (int i = 0; i < n; i++) {
                var options = new ArrayList<ItemStack>();
                for (var item : items) if (random.nextBoolean()) options.add(new ItemStack(item));
                inputs.add(Ingredient.of(options.toArray(ItemStack[]::new)));
            }
            var selected = CauldronCraft.allocate(inputs, stocks);
            assertEquals(possible(inputs, stocks, quantities.clone(), 0), !selected.isEmpty(), "trial=" + trial);
            if (!selected.isEmpty()) {
                assertEquals(n, selected.size());
                for (int slot = 0; slot < n; slot++) {
                    var stack = selected.get(slot);
                    assertTrue(inputs.get(slot).test(stack));
                    assertTrue(--quantities[items.indexOf(stack.getItem())] >= 0);
                }
            }
        }
    }

    private static boolean possible(List<Ingredient> inputs, List<CauldronCraft.Stock> stocks,
                                    int[] counts, int slot) {
        if (slot == inputs.size()) return true;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == 0 || !inputs.get(slot).test(stocks.get(i).stack())) continue;
            counts[i]--;
            if (possible(inputs, stocks, counts, slot + 1)) return true;
            counts[i]++;
        }
        return false;
    }
}
