package com.huanghuang.rsintegration.feature.foodorder;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderEntry;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderKind;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderSnapshot;
import com.huanghuang.rsintegration.feature.foodorder.network.FoodOrderRequestListPacket;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.consumer.RSICraftConsumerApi;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderListPacket;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotRecipeHandler;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotTestFixtures;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe;
import io.netty.buffer.Unpooled;
import net.minecraft.core.NonNullList;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

class FoodOrderListServiceTest extends BootstrapTest {
    private final AtomicLong time = new AtomicLong(1);
    private final List<FoodOrderSnapshot> sent = new ArrayList<>();
    private MockedStatic<FoodOrderFoods> foods;
    private MockedStatic<FoodOrderService> orders;
    private MockedStatic<RecipeIndex> recipes;
    private MockedStatic<RSICraftConsumerApi> api;
    private MockedStatic<StorageRestockSupport> storage;
    private MockedStatic<CraftStorageEndpoints> endpoints;
    private MockedStatic<MaterialSources> materials;
    private MockedStatic<FoodOrderListPacket> packets;
    private MinecraftServer server;
    private ServerPlayer player;
    private ServerLevel level;

    @BeforeEach
    void setUp() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.COMMON_SPEC.correct(config);
        RSIntegrationConfig.COMMON_SPEC.setConfig(config);
        server = mock(MinecraftServer.class);
        level = mock(ServerLevel.class);
        player = mock(ServerPlayer.class);
        PlayerList players = mock(PlayerList.class);
        UUID playerId = UUID.randomUUID();
        when(server.overworld()).thenReturn(level);
        when(server.getPlayerList()).thenReturn(players);
        when(level.getGameTime()).thenAnswer(ignored -> time.get());
        when(player.serverLevel()).thenReturn(level);
        when(player.getUUID()).thenReturn(playerId);
        when(players.getPlayer(playerId)).thenReturn(player);
        foods = mockStatic(FoodOrderFoods.class);
        foods.when(() -> FoodOrderFoods.uneaten(player)).thenReturn(List.of(Items.APPLE, Items.CARROT));
        FoodOrderListService.holdingOverride = p -> p == player;
        orders = mockStatic(FoodOrderService.class);
        orders.when(() -> FoodOrderService.holding(player)).thenReturn(true);
        recipes = mockStatic(RecipeIndex.class);
        recipes.when(() -> RecipeIndex.get(level)).thenReturn(Map.of());
        api = mockStatic(RSICraftConsumerApi.class);
        api.when(RSICraftConsumerApi::get).thenReturn(Optional.empty());
        storage = mockStatic(StorageRestockSupport.class);
        endpoints = mockStatic(CraftStorageEndpoints.class);
        materials = mockStatic(MaterialSources.class);
        materials.when(() -> MaterialSources.countInventory(player)).thenReturn(Map.of());
        packets = mockStatic(FoodOrderListPacket.class);
        packets.when(() -> FoodOrderListPacket.send(eq(player), any(FoodOrderSnapshot.class)))
                .thenAnswer(call -> {
                    sent.add(call.getArgument(1));
                    return null;
                });
        FoodOrderListService.invalidate();
    }

    @AfterEach
    void tearDown() {
        FoodOrderListService.holdingOverride = null;
        FoodOrderListService.invalidate();
        packets.close();
        materials.close();
        endpoints.close();
        storage.close();
        api.close();
        recipes.close();
        orders.close();
        foods.close();
    }

    @Test
    void indexingAutomaticallyContinuesToFullCatalogWithoutAnotherRefresh() {
        foods.when(() -> FoodOrderFoods.uneaten(player))
                .thenReturn(Collections.nCopies(6001, Items.APPLE));
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(6001, sent.get(0).entries().size());
        assertTrue(sent.get(0).indexing());

        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        for (int tick = 2; tick < 500 && sent.get(sent.size() - 1).partial(); tick++) {
            time.set(tick);
            FoodOrderListService.tick(server);
        }
        FoodOrderSnapshot complete = sent.get(sent.size() - 1);
        assertEquals(6001, complete.entries().size());
        assertFalse(complete.indexing());
        assertFalse(complete.partial());
        assertTrue(complete.entries().stream().allMatch(entry -> entry.kind() == FoodOrderKind.NORECIPE));
        foods.verify(() -> FoodOrderFoods.uneaten(player), times(1));
        materials.verify(() -> MaterialSources.countInventory(player), times(1));
    }

    @Test
    void refreshDuringIndexingKeepsExistingBuild() {
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        time.set(11);
        FoodOrderListService.request(player);
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        FoodOrderListService.tick(server);

        assertEquals(2, sent.size());
        assertFalse(sent.get(1).partial());
        foods.verify(() -> FoodOrderFoods.uneaten(player), times(1));
    }

    @Test
    void refreshWithinCooldownIsEventuallyAnsweredInsteadOfDropped() {
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());

        time.set(2);
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());
        time.set(11);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
        assertFalse(sent.get(1).partial());
        assertEquals(11, sent.get(1).epoch());
    }

    @Test
    void clearingPlayerCancelsPendingContinuation() {
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        FoodOrderListService.clearPlayer(player.getUUID());
        time.set(11);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());
    }

    @Test
    void browsingLongerThanOneSecondKeepsOrderableCatalog() {
        prepareOrderableBread();
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        FoodOrderSnapshot displayed = sent.get(0);
        assertFalse(displayed.partial());
        assertEquals(1, displayed.totalOrderable());

        time.set(1201);
        FoodOrderSnapshot cached = FoodOrderListService.cached(player);
        assertSame(displayed, cached);
        assertTrue(cached.entries().get(0).orderable());
        foods.verify(() -> FoodOrderFoods.uneaten(player), times(1));
        materials.verify(() -> MaterialSources.countInventory(player), times(1));
    }

    @Test
    void refreshReplacesOldAvailabilityAndClearingPlayerDiscardsCatalog() {
        prepareOrderableBread();
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.get(0).totalOrderable());

        time.set(1201);
        materials.when(() -> MaterialSources.countInventory(player)).thenReturn(Map.of());
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        FoodOrderSnapshot refreshed = sent.get(1);
        assertSame(refreshed, FoodOrderListService.cached(player));
        assertEquals(0, refreshed.totalOrderable());
        assertEquals(FoodOrderKind.MISSING, refreshed.entries().get(0).kind());

        FoodOrderListService.clearPlayer(player.getUUID());
        assertNull(FoodOrderListService.cached(player));
    }

    @Test
    void closedTerminalNeverBuildsOnFoodChangesAndOpeningGetsFreshCatalog() {
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        // 玩家始终持有终端，但未打开界面。
        for (int i = 1; i <= 32; i++) {
            time.set(i);
            FoodOrderListService.foodChanged(player);
            FoodOrderListService.tick(server);
        }
        assertTrue(sent.isEmpty());
        foods.verify(() -> FoodOrderFoods.uneaten(player), times(0));
        materials.verify(() -> MaterialSources.countInventory(player), times(0));

        time.set(33);
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());
        assertEquals(2, sent.get(0).entries().size());

        time.set(34);
        foods.when(() -> FoodOrderFoods.uneaten(player)).thenReturn(List.of(Items.CARROT));
        FoodOrderListService.foodChanged(player);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
        assertEquals(1, sent.get(1).entries().size());

        FoodOrderListService.close(player.getUUID());
        assertNull(FoodOrderListService.cached(player));
        foods.when(() -> FoodOrderFoods.uneaten(player)).thenReturn(List.of());
        time.set(35);
        FoodOrderListService.foodChanged(player);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
        foods.verify(() -> FoodOrderFoods.uneaten(player), times(2));
        materials.verify(() -> MaterialSources.countInventory(player), times(2));

        time.set(43);
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(3, sent.size());
        assertTrue(sent.get(2).entries().isEmpty());
    }

    @Test
    void closingDuringIndexingCancelsPendingWorkWithoutBlockingReopen() {
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertTrue(sent.get(0).indexing());
        FoodOrderListService.close(player.getUUID());
        time.set(2);
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        FoodOrderListService.foodChanged(player);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());
        materials.verify(() -> MaterialSources.countInventory(player), times(0));

        time.set(11);
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
        assertFalse(sent.get(1).partial());
        materials.verify(() -> MaterialSources.countInventory(player), times(1));
    }

    @Test
    void recipesReloadOnlyQueuesSubscribedPlayersAndDoesNotResubscribeClosedUi() {
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        time.set(2);
        FoodOrderListService.recipesReloaded(server);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
        FoodOrderListService.close(player.getUUID());
        time.set(3);
        FoodOrderListService.recipesReloaded(server);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
    }

    @Test
    void losingTerminalWithNoPendingBuildReleasesSubscription() {
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());

        FoodOrderListService.holdingOverride = p -> false;
        time.set(11);
        FoodOrderListService.tick(server);
        assertNull(FoodOrderListService.cached(player));
        // 重新拿到终端不是打开界面，必须等待真实请求。
        FoodOrderListService.holdingOverride = p -> p == player;
        time.set(12);
        FoodOrderListService.foodChanged(player);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());
        FoodOrderListService.request(player);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
    }

    @Test
    void latePacketsFromReplacedPlayerCannotChangeNewConnectionSubscription() {
        UUID uuid = player.getUUID();
        var replacement = mock(ServerPlayer.class);
        RsiTestKit.setField(player, "server", server);
        RsiTestKit.setField(replacement, "server", server);
        when(replacement.getUUID()).thenReturn(uuid);
        when(replacement.serverLevel()).thenReturn(level);
        when(server.getPlayerList().getPlayer(uuid)).thenReturn(replacement);
        // 两个实例本身都可声称持有终端；玩家列表只承认新实例。
        FoodOrderListService.holdingOverride = p -> p == player || p == replacement;
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        foods.when(() -> FoodOrderFoods.uneaten(replacement)).thenReturn(List.of(Items.CARROT));
        materials.when(() -> MaterialSources.countInventory(replacement)).thenReturn(Map.of());
        packets.when(() -> FoodOrderListPacket.send(eq(replacement), any(FoodOrderSnapshot.class)))
                .thenAnswer(call -> { sent.add(call.getArgument(1)); return null; });

        FoodOrderListService.updateSubscription(player, true);
        FoodOrderListService.tick(server);
        assertTrue(sent.isEmpty());
        FoodOrderListService.updateSubscription(replacement, true);
        FoodOrderListService.tick(server);
        assertEquals(1, sent.size());
        FoodOrderListService.updateSubscription(player, false);
        assertSame(sent.get(0), FoodOrderListService.cached(replacement));

        time.set(2);
        FoodOrderListService.foodChanged(replacement);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
        FoodOrderListService.updateSubscription(replacement, false);
        assertNull(FoodOrderListService.cached(replacement));

        time.set(20);
        FoodOrderListService.updateSubscription(player, true);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
        when(replacement.hasDisconnected()).thenReturn(true);
        FoodOrderListService.updateSubscription(replacement, true);
        FoodOrderListService.tick(server);
        assertEquals(2, sent.size());
    }

    @Test
    void existingListRequestPacketCarriesBothOpenAndClose() {
        for (boolean subscribed : List.of(true, false)) {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                FoodOrderRequestListPacket.encode(new FoodOrderRequestListPacket(subscribed), buffer);
                assertEquals(1, buffer.readableBytes());
                assertEquals(subscribed, FoodOrderRequestListPacket.decode(buffer).subscribed());
                assertEquals(0, buffer.readableBytes());
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void categoryOnlyCrockPotFoodIsOrderableWithFoodAndEnoughFiller() {
        FoodOrderEntry entry = crockPotEntry(CrockPotTestFixtures.fishRecipe(), Map.of(
                new StackKey(Items.COD, null), 1L,
                new StackKey(Items.STICK, null), 3L), true);

        assertEquals(FoodOrderKind.READY, entry.kind());
        assertTrue(entry.orderable());
    }

    @Test
    void categoryOnlyCrockPotFoodWithInsufficientFillerIsMissingInsteadOfNoRecipe() {
        FoodOrderEntry entry = crockPotEntry(CrockPotTestFixtures.fishRecipe(), Map.of(
                new StackKey(Items.COD, null), 1L,
                new StackKey(Items.STICK, null), 2L), true);

        assertEquals(FoodOrderKind.MISSING, entry.kind());
        assertFalse(entry.orderable());
    }

    @Test
    void fixedStickAloneDoesNotMakeFishSticksOrderable() {
        FoodOrderEntry entry = crockPotEntry(CrockPotTestFixtures.fishSticksRecipe(),
                Map.of(new StackKey(Items.STICK, null), 64L), true);

        assertEquals(FoodOrderKind.MISSING, entry.kind());
        assertFalse(entry.orderable());
    }

    @Test
    void mixedCrockPotFoodIsOrderableWhenEveryDynamicSlotCanBeFilled() {
        FoodOrderEntry entry = crockPotEntry(CrockPotTestFixtures.fishSticksRecipe(), Map.of(
                new StackKey(Items.STICK, null), 1L,
                new StackKey(Items.COD, null), 1L,
                new StackKey(Items.CARROT, null), 2L), true);

        assertEquals(FoodOrderKind.READY, entry.kind());
        assertTrue(entry.orderable());
    }

    @Test
    void crockPotFoodStillRequiresABoundMachine() {
        FoodOrderEntry entry = crockPotEntry(CrockPotTestFixtures.fishRecipe(), Map.of(
                new StackKey(Items.COD, null), 1L,
                new StackKey(Items.STICK, null), 3L), false);

        assertEquals(FoodOrderKind.NO_MACHINE, entry.kind());
        assertFalse(entry.orderable());
    }

    private FoodOrderEntry crockPotEntry(CrockPotCookingRecipe recipe,
                                          Map<StackKey, Long> available, boolean bound) {
        try (CrockPotTestFixtures fixture = new CrockPotTestFixtures();
             MockedStatic<ModRecipeHandlers> handlers = mockStatic(ModRecipeHandlers.class);
             MockedStatic<AltarBindingRegistry> bindings = mockStatic(AltarBindingRegistry.class)) {
            CrockPotRecipeHandler handler = new CrockPotRecipeHandler();
            handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                    .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            ModType type = mock(ModType.class);
            bindings.when(() -> AltarBindingRegistry.hasBindingForRecipe(player, recipe, type))
                    .thenReturn(bound);
            foods.when(() -> FoodOrderFoods.uneaten(player)).thenReturn(List.of(Items.COOKED_COD));
            recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
            recipes.when(() -> RecipeIndex.get(level)).thenReturn(Map.of(Items.COOKED_COD,
                    List.of(new RecipeCatalogEntry(recipe, type,
                            ResourceLocation.fromNamespaceAndPath("crockpot", "crock_pot_cooking")))));
            materials.when(() -> MaterialSources.countInventory(player)).thenReturn(available);

            FoodOrderListService.request(player);
            for (int tick = 0; tick < 20 && (sent.isEmpty() || sent.get(sent.size() - 1).partial()); tick++) {
                time.incrementAndGet();
                FoodOrderListService.tick(server);
            }

            FoodOrderSnapshot snapshot = sent.get(sent.size() - 1);
            assertFalse(snapshot.partial());
            materials.verify(() -> MaterialSources.countInventory(player), times(1));
            return snapshot.entries().get(0);
        }
    }

    private void prepareOrderableBread() {
        ShapelessRecipe recipe = new ShapelessRecipe(new ResourceLocation("test", "bread"), "",
                CraftingBookCategory.MISC, new ItemStack(Items.BREAD),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.WHEAT)));
        foods.when(() -> FoodOrderFoods.uneaten(player)).thenReturn(List.of(Items.BREAD));
        recipes.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
        recipes.when(() -> RecipeIndex.get(level)).thenReturn(Map.of(Items.BREAD,
                List.of(new RecipeCatalogEntry(recipe, ModType.GENERIC,
                        new ResourceLocation("minecraft", "crafting")))));
        materials.when(() -> MaterialSources.countInventory(player))
                .thenReturn(Map.of(new StackKey(Items.WHEAT, null), 1L));
    }
}
