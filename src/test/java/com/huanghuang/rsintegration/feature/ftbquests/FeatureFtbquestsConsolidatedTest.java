package com.huanghuang.rsintegration.feature.ftbquests;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.QuotedVariant;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;

import java.math.BigInteger;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraftforge.server.ServerLifecycleHooks;
import java.util.ArrayList;
import java.util.Map;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class FeatureFtbquestsConsolidatedTest {
    @Nested
    class QuestScanItemsTest extends BootstrapTest {
        @Test
        void storageScanOwnsItsSingleCountStackWithoutChangingTheKey() {
            var backend = new StorageBackendId("test");
            var display = new ItemStack(Items.PAPER, 17);
            display.getOrCreateTagElement("quest").putString("variant", "original");
            var identity = display.save(new CompoundTag());
            var key = StorageItemKey.withOwnedCanonicalIdentity(backend, identity, identity, display);
            var snapshot = new StorageSnapshot(backend, List.of(new StoredItem(key, Long.MAX_VALUE)));

            var entries = QuestScanItems.fromStorage(snapshot);
            assertEquals(Long.MAX_VALUE, entries.get(0).amount());
            assertEquals(1, entries.get(0).stack().getCount());
            assertEquals(17, key.displayStack().getCount());
            entries.get(0).stack().getTagElement("quest").putString("variant", "changed");
            assertEquals(8L, QuestScanItems.countMatching(entries,
                    stack -> "original".equals(stack.getTagElement("quest").getString("variant")), 8L));

            // 即使第三方匹配器误改传入的栈，也不能污染仓储键或下一次扫描。
            QuestScanItems.countMatching(entries, stack -> {
                stack.getTagElement("quest").putString("variant", "mutated");
                return false;
            }, 1L);
            assertEquals("original", key.displayStack().getTagElement("quest").getString("variant"));
            assertEquals(1L, QuestScanItems.countMatching(QuestScanItems.fromStorage(snapshot),
                    stack -> "original".equals(stack.getTagElement("quest").getString("variant")), 1L));
        }

        @Test
        void borrowedStackAndItsTagRemainIndependentOfTheScanEntry() {
            var borrowed = new ItemStack(Items.PAPER, 5);
            borrowed.getOrCreateTagElement("quest").putInt("id", 42);
            var entry = new QuestScanItems.Entry(borrowed, 5L);
            assertEquals(5, borrowed.getCount());
            borrowed.getTagElement("quest").putInt("id", 7);
            assertEquals(42, entry.stack().getTagElement("quest").getInt("id"));
            assertEquals(1, entry.stack().getCount());
            assertEquals(5L, entry.amount());
            assertThrows(IllegalArgumentException.class, () -> new QuestScanItems.Entry(ItemStack.EMPTY, 1));
            assertThrows(IllegalArgumentException.class, () -> new QuestScanItems.Entry(borrowed, 0));
        }
    }

    @Nested
    class NativeSubmissionRecoveryPolicyTest {
        @Test
        void startsRecursiveCraftingWhenNoMaterialWasSubmitted() {
            assertTrue(NativeSubmissionRecoveryPolicy.shouldCraftRemainder(
                    false, false, 8L));
        }

        @Test
        void startsRecursiveCraftingForTheRemainderAfterPartialSubmission() {
            assertTrue(NativeSubmissionRecoveryPolicy.shouldCraftRemainder(
                    true, true, 6L));
        }

        @Test
        void doesNotCraftRemainderAfterAnUnsafeOrRefundedTransaction() {
            assertFalse(NativeSubmissionRecoveryPolicy.shouldCraftRemainder(
                    true, false, 6L));
        }

        @Test
        void doesNotStartRecursiveCraftingWithoutRemainingProgress() {
            assertFalse(NativeSubmissionRecoveryPolicy.shouldCraftRemainder(
                    true, true, 0L));
        }
    }

    @Nested
    class QuestSubmissionEscrowTest extends BootstrapTest {
        @Test
        void combinesStoredAndInventoryItemsWithoutOverbookingAnotherTask() throws Exception {
            ServerPlayer player = mock(ServerPlayer.class);
            var serverField = ServerPlayer.class.getField("server");
            serverField.setAccessible(true);
            serverField.set(player, mock(MinecraftServer.class));
            Inventory inventory = new Inventory(player);
            inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 4));
            when(player.getInventory()).thenReturn(inventory);
            StorageBackendId backend = new StorageBackendId("test");
            StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
            when(session.reference()).thenReturn(new StorageReference(backend, "quest-test"));
            ItemStack stored = new ItemStack(Items.IRON_INGOT, 6);
            StorageSnapshot snapshot = new StorageSnapshot(backend,
                    List.of(new StoredItem(session.itemKey(stored), 6L)));
            when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(snapshot));
            CraftStorageEndpoint endpoint = () -> session;

            try (QuestSubmissionEscrow escrow = new QuestSubmissionEscrow(player, endpoint)) {
                assertTrue(escrow.reserve(1L, Ingredient.of(Items.IRON_INGOT), 10));
                assertFalse(escrow.reserve(2L, Ingredient.of(Items.IRON_INGOT), 1));
            }
        }

        @Test
        void commitsDifferentAcceptedVariantsWithoutConsumingWrongNbt() throws Exception {
            ServerPlayer player = mock(ServerPlayer.class);
            var serverField = ServerPlayer.class.getField("server");
            serverField.setAccessible(true);
            serverField.set(player, mock(MinecraftServer.class));
            var inventoryMenuField = ServerPlayer.class.getField("inventoryMenu");
            inventoryMenuField.setAccessible(true);
            inventoryMenuField.set(player, mock(InventoryMenu.class));
            player.containerMenu = player.inventoryMenu;
            Inventory inventory = new Inventory(player);
            ItemStack carried = variant("carried", 4);
            ItemStack wrong = variant("wrong", 12);
            inventory.setItem(0, carried);
            inventory.setItem(1, wrong);
            when(player.getInventory()).thenReturn(inventory);
            StorageBackendId backend = new StorageBackendId("test");
            StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
            when(session.reference()).thenReturn(new StorageReference(backend, "quest-variants"));
            ItemStack stored = variant("stored", 6);
            var storedKey = session.itemKey(stored);
            var snapshot = new StorageSnapshot(backend, List.of(new StoredItem(storedKey, 6L)));
            when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(snapshot));
            when(session.extractExact(player, storedKey, 6L, false)).thenReturn(
                    StorageOperationResult.extracted(StorageOperationMode.PERFORM, 6L, List.of(stored)));
            CraftStorageEndpoint endpoint = () -> session;
            var matcher = new QuestTaskIngredient(stack -> stack.getItem() == Items.IRON_INGOT
                    && stack.hasTag() && !"wrong".equals(stack.getTag().getString("variant")), List.of(carried));

            try (QuestSubmissionEscrow escrow = new QuestSubmissionEscrow(player, endpoint)) {
                assertFalse(escrow.reserve(1L, matcher, 11));
                assertTrue(escrow.reserve(2L, matcher, 10));
                assertTrue(escrow.commit());
                var entry = escrow.entry(2L);
                List<ItemStack> actual = escrow.committedStacks(entry);
                assertEquals(2, actual.size());
                assertEquals(10, actual.stream().mapToInt(ItemStack::getCount).sum());
                assertEquals(List.of("carried", "stored"), actual.stream()
                        .map(stack -> stack.getTag().getString("variant")).toList());
                assertEquals(12, inventory.getItem(1).getCount());
                escrow.settle(entry);
            }
        }

        @Test
        void fullInventorySharesOneWalletAndOnlyRefundsUnsettledTasks() {
            ServerPlayer player = mock(ServerPlayer.class);
            Inventory inventory = new Inventory(player);
            for (int i = 0; i < inventory.items.size(); i++) inventory.setItem(i, new ItemStack(Items.STONE, 64));
            when(player.getInventory()).thenReturn(inventory);
            var coin = Ingredient.of(Items.EMERALD);
            var contents = new SimpleContainer(new ItemStack(Items.EMERALD, 7), new ItemStack(Items.EMERALD, 3));
            List<Integer> writes = new ArrayList<>();
            var wallet = new QuestWallet(contents, coin::test, () -> writes.add(contents.countItem(Items.EMERALD)));
            try (var provider = mockStatic(QuestWallet.class, CALLS_REAL_METHODS)) {
                provider.when(() -> QuestWallet.open(player)).thenReturn(wallet);
                assertEquals(10L, QuestWallet.mergeAvailable(player, Map.of()).get(StackKey.of(new ItemStack(Items.EMERALD), true)));
                try (var escrow = new QuestSubmissionEscrow(player, null)) {
                    assertTrue(escrow.reserve(1, coin, 6));
                    assertFalse(escrow.reserve(2, coin, 5));
                    assertTrue(escrow.reserve(2, coin, 4));
                    assertTrue(writes.isEmpty());
                    assertTrue(escrow.commit());
                    var first = escrow.entry(1);
                    assertEquals(6, escrow.committedStacks(first).get(0).getCount());
                    escrow.settle(first);
                }
                assertEquals(List.of(0, 4), writes);
                assertEquals(1, contents.getItem(0).getCount());
                assertEquals(3, contents.getItem(1).getCount());
                assertTrue(inventory.items.stream().allMatch(stack -> stack.is(Items.STONE) && stack.getCount() == 64));
            }
        }

        @Test
        void spendsUnreservedPersonalCoinsBeforeSharedStorage() {
            ServerPlayer player = mock(ServerPlayer.class);
            Inventory inventory = new Inventory(player);
            inventory.setItem(0, new ItemStack(Items.EMERALD, 4));
            when(player.getInventory()).thenReturn(inventory);
            var coin = Ingredient.of(Items.EMERALD);
            var contents = new SimpleContainer(new ItemStack(Items.EMERALD, 4));
            var wallet = new QuestWallet(contents, coin::test, () -> true);
            var network = mock(CraftStorageEndpoint.class);
            try (var provider = mockStatic(QuestWallet.class, CALLS_REAL_METHODS)) {
                provider.when(() -> QuestWallet.open(player)).thenReturn(wallet);
                try (var escrow = new QuestSubmissionEscrow(player, network)) {
                    assertTrue(escrow.reserve(1, coin, 4));
                    assertEquals(4, contents.countItem(Items.EMERALD));
                    assertTrue(escrow.reserve(2, coin, 4));
                    assertEquals(0, contents.countItem(Items.EMERALD));
                    assertEquals(4, inventory.countItem(Items.EMERALD));
                    verifyNoInteractions(network);
                }
            }
        }

        @Test
        void nativePartialSubmissionMatchesOnlyCoinsAndPreservesNbt() {
            ServerPlayer player = mock(ServerPlayer.class);
            when(player.getInventory()).thenReturn(new Inventory(player));
            var contents = new SimpleContainer(new ItemStack(Items.STONE), variant("wrong", 8), variant("wanted", 2));
            var wallet = new QuestWallet(contents, stack -> stack.is(Items.IRON_INGOT), () -> true);
            var filter = new QuestTaskIngredient(stack -> !stack.hasTag()
                    || "wanted".equals(stack.getTag().getString("variant")), List.of(variant("wanted", 1)));
            try (var provider = mockStatic(QuestWallet.class, CALLS_REAL_METHODS)) {
                provider.when(() -> QuestWallet.open(player)).thenReturn(wallet);
                try (var escrow = new QuestSubmissionEscrow(player, null)) {
                    assertEquals(2, escrow.reserveNative(1, filter, 5));
                    assertTrue(escrow.commit());
                    var entry = escrow.entry(1);
                    assertTrue(ItemStack.matches(variant("wanted", 2), escrow.committedStacks(entry).get(0)));
                    escrow.settle(entry);
                }
                assertEquals(8, contents.countItem(Items.IRON_INGOT));
                assertEquals(1, contents.countItem(Items.STONE));
            }
        }

        private static ItemStack variant(String name, int count) {
            ItemStack stack = new ItemStack(Items.IRON_INGOT, count);
            stack.getOrCreateTag().putString("variant", name);
            return stack;
        }
    }

    @Nested
    class QuestSubmissionPlanTest extends BootstrapTest {
        @Test
        void quotesOnlyExtensionSharesAcrossCraftInputsAndQuestTargets() {
            var iron = MaterialKey.plain(Items.IRON_INGOT);
            ItemStack taggedStack = new ItemStack(Items.IRON_INGOT);
            taggedStack.getOrCreateTag().putString("variant", "任务材料");
            var taggedIron = MaterialKey.of(taggedStack);
            var firstSource = ResourceLocation.parse("test:first_source");
            var secondSource = ResourceLocation.parse("test:second_source");
            var firstPool = ResourceLocation.parse("test:first_balance");
            var secondPool = ResourceLocation.parse("test:second_balance");
            var firstQuote = new QuotedVariant(firstSource, StackKey.plain(Items.IRON_INGOT),
                    firstPool, BigInteger.ONE);
            var secondQuote = new QuotedVariant(secondSource, StackKey.plain(Items.IRON_INGOT),
                    secondPool, BigInteger.TWO);
            var taggedQuote = new QuotedVariant(firstSource, StackKey.of(taggedStack, true),
                    firstPool, BigInteger.TEN);
            var quote = mock(StockSnapshot.class);
            when(quote.quotedVariant(firstSource, firstQuote.key())).thenReturn(firstQuote);
            when(quote.quotedVariant(secondSource, secondQuote.key())).thenReturn(secondQuote);
            when(quote.quotedVariant(firstSource, taggedQuote.key())).thenReturn(taggedQuote);

            var nodeId = new NodeId(0);
            var input = new InputPortId(nodeId, 0);
            var output = new OutputPortId(nodeId, 0);
            var ingredient = Ingredient.of(Items.IRON_INGOT);
            var node = new CraftNode(nodeId, ResourceLocation.parse("test:quest_material"), "test", null,
                    1, List.of(), List.of(), false, null, null,
                    List.of(new InputDemand(input, ingredient, 2, DemandRole.CONSUMED, iron.toStack(1))),
                    List.of(OutputDeclaration.item(output, iron, 7, OutputKind.PRIMARY)));
            var graph = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(node),
                    List.of(new MaterialAllocation(new AllocationId(0), input,
                            new MaterialSource.InitialPool(iron, firstSource), iron, 2)),
                    List.of(new RootDemand(ingredient, 19, 0, iron.toStack(1), List.of(
                                    new RootAllocation(new MaterialSource.InitialPool(iron, firstSource), iron, 3),
                                    new RootAllocation(new MaterialSource.InitialPool(iron, secondSource), iron, 4),
                                    new RootAllocation(new MaterialSource.InitialPool(iron), iron, 5),
                                    new RootAllocation(new MaterialSource.ProducerOutput(output), iron, 7))),
                            new RootDemand(ingredient, 6, 0, taggedStack, List.of(
                                    new RootAllocation(new MaterialSource.InitialPool(taggedIron, firstSource),
                                            taggedIron, 6)))),
                    List.of(), List.of(nodeId));
            var snapshot = new QuestSubmissionSnapshot(7L, "测试任务", iron.toStack(1), false, false,
                    QuestSubmissionEligibility.ELIGIBLE, List.of(), List.of(), 0, false);
            var prepared = new QuestSubmissionPlan.Prepared(snapshot, graph, Map.of(), List.of(), quote);

            assertEquals(Map.of(firstQuote, 5L, secondQuote, 4L, taggedQuote, 6L), prepared.quotedAmounts());
        }
    }

    @Nested
    class QuestSubmissionPreviewResponseTest extends BootstrapTest {
        @BeforeEach
        void loadServerConfig() {
            CommentedConfig config = CommentedConfig.inMemory();
            RSIntegrationConfig.SERVER_SPEC.correct(config);
            RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        }

        @AfterEach
        void unloadServerConfig() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(null);
        }

        @ParameterizedTest
        @CsvSource({"3, false", "20, true"})
        void questPreviewSeparatesRewardFromNamedCurrencyAndExplainsRejectedStock(int count, boolean choice) {
            var coin = new ItemStack(Items.GOLD_NUGGET).setHoverName(Component.literal("成就硬币"));
            var task = new QuestTaskIngredient(stack -> ItemStack.isSameItemSameTags(coin, stack), List.of(coin));
            var graph = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(), List.of(),
                    List.of(new RootDemand(task, count, count, coin, List.of())), List.of(), List.of());
            var snapshot = new QuestSubmissionSnapshot(7L, choice ? "刻蚀板" : "嗅探兽蛋", coin, true, false,
                    QuestSubmissionEligibility.ELIGIBLE, List.of(),
                    choice ? List.of() : List.of(new QuestItemRewardPreview(8L, new ItemStack(Items.SNIFFER_EGG))),
                    1, choice);
            var available = Map.of(StackKey.plain(Items.GOLD_NUGGET), 2415L, StackKey.plain(Items.COAL), 99L);
            var plan = new QuestSubmissionPlan.Prepared(snapshot, graph, available,
                    List.of(coin.getDescriptionId()), StockSnapshot.EMPTY).preview();
            var response = QuestSubmissionPreviewResponse.create(plan, available, 1);
            var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 0L)).plan();
            assertTrue(decoded.targetResult().is(choice ? Items.BOOK : Items.SNIFFER_EGG));
            assertEquals(snapshot.title(), decoded.targetName());
            assertFalse(decoded.canConfirmExecution());
            assertEquals(new PlanResponse.Availability(count, 0, count), decoded.materials().get(IngredientKey.of(coin)));
            assertEquals(1, decoded.modWarnings().size());
            assertEquals(Component.translatable("rsi.ftb_quest.variant_mismatch",
                    coin.getHoverName(), "2415"), decoded.modWarnings().get(0));
            assertTrue(QuestSubmissionPreviewResponse.create(plan, Map.of(StackKey.plain(Items.COAL), 99L), 1)
                    .modWarnings().isEmpty());
        }

        @Test
        void rejectedPreviewRetainsItsTargetAndBlocksExecutionAfterPacketRoundTrip() {
            long questId = 0x1234L;
            QuestSubmissionSnapshot snapshot = new QuestSubmissionSnapshot(questId, "测试任务",
                    new ItemStack(Items.IRON_INGOT), false, false,
                    QuestSubmissionEligibility.QUEST_NOT_STARTABLE, List.of(), List.of(), 0, false);
            Component message = Component.translatable("rsi.ftb_quest.error.not_eligible");
            PlanResponse failure = QuestSubmissionPreviewResponse.failure(questId, 2, snapshot, message);
            PlanResponse decoded = PlanResponsePacket.decodePayload(
                    PlanResponsePacket.encodePayload(failure, 0L)).plan();

            assertFalse(decoded.success());
            assertTrue(decoded.executionBlocked());
            assertFalse(decoded.canConfirmExecution());
            assertEquals(questId, QuestSubmissionTargetIds.questId(
                    ResourceLocation.tryParse(decoded.recipeId())));
            assertEquals("测试任务", decoded.targetName());
            assertTrue(ItemStack.isSameItemSameTags(snapshot.icon(), decoded.targetResult()));
            assertEquals(message, decoded.modWarnings().get(0));
            assertEquals(2, decoded.repeatCount());
        }

        @ParameterizedTest
        @CsvSource({"10_000, 10_000", "10_000, 10_001", "512, 10_000", "2_147_483_647, 2_147_483_647"})
        void questPreviewAndExecutePacketsUseTheSameLimitAsCrafting(int limit, int requested) {
            RSIntegrationConfig.REPEAT_COUNT_MAX.set(limit);
            int expected = Math.min(limit, requested);
            for (boolean preview : new boolean[] {true, false}) {
                FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    QuestSubmissionRequestPacket.encode(new QuestSubmissionRequestPacket(7L, preview, requested), buffer);
                    QuestSubmissionRequestPacket decoded = QuestSubmissionRequestPacket.decode(buffer);
                    buffer.clear();
                    QuestSubmissionRequestPacket.encode(decoded, buffer);
                    assertEquals(7L, buffer.readLong());
                    assertEquals(preview, buffer.readBoolean());
                    assertEquals(expected, buffer.readVarInt());
                } finally {
                    buffer.release();
                }
            }

            PlanResponse failure = QuestSubmissionPreviewResponse.failure(7L, requested, null,
                    Component.translatable("rsi.plan.failure.internal_error"));
            assertEquals(expected, failure.repeatCount());
        }

        @Test
        void unavailableQuestStillReturnsADisplayableFailureWithTheRequestedQuestId() {
            PlanResponse failure = QuestSubmissionPreviewResponse.failure(7L, 1, null,
                    Component.translatable("rsi.plan.failure.internal_error"));
            assertTrue(QuestSubmissionTargetIds.isQuestSubmission(
                    ResourceLocation.tryParse(failure.recipeId())));
            assertTrue(failure.executionBlocked());
            assertFalse(failure.targetName().isBlank());
            assertFalse(failure.modWarnings().isEmpty());
        }

        @Test
        void repeatChangeReusesCachedPreviewWithoutReplanningAndSchedulesNextTick() {
            var emerald = new ItemStack(Items.EMERALD_BLOCK);
            var requirement = new QuestItemRequirement(10L, emerald, List.of(emerald), 32L, 0L,
                    true, false, false, false);
            var snapshot = new QuestSubmissionSnapshot(99L, "绿宝石提交", emerald, true, false,
                    QuestSubmissionEligibility.ELIGIBLE, List.of(requirement), List.of(), 0, false);
            var changedSnapshot = new QuestSubmissionSnapshot(99L, "绿宝石提交", emerald, true, false,
                    QuestSubmissionEligibility.ELIGIBLE,
                    List.of(new QuestItemRequirement(10L, emerald, List.of(emerald), 32L, 16L,
                            true, false, false, false)),
                    List.of(), 0, false);
            var graph = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(), List.of(),
                    List.of(new RootDemand(new QuestTaskIngredient(stack -> stack.is(Items.EMERALD_BLOCK),
                            List.of(emerald), Set.of(Items.EMERALD_BLOCK)), 32L, 0L, emerald, List.of())),
                    List.of(), List.of());
            var direct = new QuestSubmissionPlan.Direct(snapshot, List.of(List.of()),
                    StockSnapshot.EMPTY, graph.planningRevision());
            var plan = new QuestSubmissionPlan.Prepared(snapshot, graph, Map.of(), List.of(), StockSnapshot.EMPTY)
                    .preview();
            var response = QuestSubmissionPreviewResponse.create(plan, Map.of(), 1);
            var quote = new FtbQuestSubmissionService.Quote(99L, 1, MaterialSourceSelection.current(),
                    Map.of(), direct, graph.planningRevision(), 100, snapshot, response);

            // 有效期内修改 repeatCount 直接复用，保留 direct 并更新 repeatCount。
            var reused = FtbQuestSubmissionService.reusePreviewForRepeatChange(quote, snapshot, 11, 140);
            assertNotNull(reused);
            assertEquals(11, reused.repeats());
            assertEquals(11, reused.response().repeatCount());
            assertSame(direct, reused.direct());
            assertTrue(reused.matches(99L, 11));

            // 相同 repeatCount（刷新或重开）、超时、快照变化、来源切换都必须重新规划。
            assertNull(FtbQuestSubmissionService.reusePreviewForRepeatChange(reused, snapshot, 11, 141));
            assertNull(FtbQuestSubmissionService.reusePreviewForRepeatChange(
                    quote, snapshot, 10, 100 + FtbQuestSubmissionService.PREVIEW_REUSE_TICKS + 1));
            assertNull(FtbQuestSubmissionService.reusePreviewForRepeatChange(quote, changedSnapshot, 10, 140));
            var reducedSources = new MaterialSourceSelection(false, true, false);
            try (var ignored = reducedSources.enter()) {
                assertNull(FtbQuestSubmissionService.reusePreviewForRepeatChange(quote, snapshot, 10, 140));
            }
            assertEquals(101, FtbQuestSubmissionService.nextIterationTick(100));
        }
    }

    @Nested
    class QuestTaskIngredientTest extends BootstrapTest {
        @Test
        void serverUsesConfiguredItemWithoutTouchingFtbDisplayCache() {
            ItemStack configured = new ItemStack(Items.PAPER);
            assertSame(configured, QuestTaskIngredient.displayItems(configured, false,
                    () -> fail("Dedicated server must not load FTB's creative tab cache")).get(0));
            ItemStack clientVariant = new ItemStack(Items.IRON_INGOT);
            assertSame(clientVariant, QuestTaskIngredient.displayItems(
                    configured, true, () -> List.of(clientVariant)).get(0));
        }

        @Test
        void serverProbesKeepOnlyVariantsAcceptedByTaskIncludingTaggedOutputs() {
            ItemStack configured = new ItemStack(Items.PAPER);
            ItemStack accepted = namedVariant("wanted");
            ItemStack rejected = namedVariant("other");
            var candidates = QuestTaskIngredient.matchingCandidates(configured,
                    stack -> ItemStack.isSameItemSameTags(accepted, stack),
                    Stream.of(StackKey.of(rejected, true), StackKey.of(accepted, true)));

            assertEquals(1, candidates.size());
            assertTrue(ItemStack.isSameItemSameTags(accepted, candidates.get(0)));
            var ingredient = new QuestTaskIngredient(stack -> ItemStack.isSameItemSameTags(accepted, stack),
                    candidates);
            assertTrue(IngredientMatcher.test(ingredient, StackKey.of(accepted, true)));
            assertFalse(IngredientMatcher.test(ingredient, StackKey.of(rejected, true)));
            assertThrows(UnsupportedOperationException.class, ingredient::toJson);
        }

        @Test
        void craftingCompatibilityDoesNotOverrideFtbExactNbtMatching() {
            ItemStack water = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
            ItemStack changed = water.copy();
            changed.getOrCreateTag().putInt("Purity", 1);
            assertTrue(IngredientMatcher.matchesWaterBottleIgnoringPurity(water, changed));
            var ingredient = new QuestTaskIngredient(stack -> ItemStack.isSameItemSameTags(water, stack),
                    List.of(water));
            assertTrue(IngredientMatcher.test(ingredient, water));
            assertFalse(IngredientMatcher.test(ingredient, changed));
        }

        @Test
        void frozenBusinessPlanUsesTaskPredicateOnStockAndGuaranteedOutputs() {
            if (!RSIntegrationConfig.SERVER_SPEC.isLoaded()) {
                var config = CommentedConfig.inMemory();
                RSIntegrationConfig.SERVER_SPEC.correct(config);
                RSIntegrationConfig.SERVER_SPEC.setConfig(config);
            }
            ItemStack wanted = namedVariant("wanted");
            ItemStack rejected = namedVariant("other");
            var wantedRef = ImmutableRecipeGraphProjector.material(wanted, true);
            var recipe = new RecipeNode(ResourceLocation.parse("test:tagged_iron"), wantedRef, 1,
                    List.of(new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.COAL), true)),
                            1, NbtMatchMode.ANY)));
            var manager = mock(RecipeManager.class);
            var level = mock(Level.class);
            when(level.getRecipeManager()).thenReturn(manager);
            var server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            var ingredient = new QuestTaskIngredient(stack -> ItemStack.isSameItemSameTags(wanted, stack), List.of(rejected));
            var requests = List.of(new IngredientSpec(ingredient, 1));
            try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
                lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
                ImmutableRecipeGraphProjector.publishCompiled(manager, CraftPlanningRevision.current(),
                        new ImmutableRecipeGraph(Map.of(wantedRef, List.of(recipe))), 0);
                var missing = new ArrayList<String>();
                var blocked = CraftPlanningApplicationService.planMaterials(requests,
                        Map.of(StackKey.of(rejected, true), 1), level, null, null, missing, 5000);
                assertEquals(1, blocked.rootDemands().get(0).unresolvedQuantity());
                assertTrue(blocked.rootDemands().get(0).allocations().isEmpty());
                assertFalse(missing.isEmpty());

                missing.clear();
                var planned = CraftPlanningApplicationService.planMaterials(requests,
                        Map.of(StackKey.of(rejected, true), 1, StackKey.of(new ItemStack(Items.COAL), true), 1),
                        level, null, null, missing, 5000);
                assertTrue(missing.isEmpty(), missing.toString());
                assertEquals(1, planned.nodes().size());
                assertTrue(ItemStack.isSameItemSameTags(wanted,
                        planned.rootDemands().get(0).allocations().get(0).material().toStack(1)));
            } finally {
                ImmutableRecipeGraphProjector.clearCache();
            }
        }

        @Test
        void narrowedAuthoritativePredicateSkipsUnrelatedOutputsAndStock() {
            if (!RSIntegrationConfig.SERVER_SPEC.isLoaded()) {
                var config = CommentedConfig.inMemory();
                RSIntegrationConfig.SERVER_SPEC.correct(config);
                RSIntegrationConfig.SERVER_SPEC.setConfig(config);
            }
            ItemStack wanted = namedVariant("wanted");
            var wantedRef = ImmutableRecipeGraphProjector.material(wanted, true);
            var unrelatedGold = ImmutableRecipeGraphProjector.material(new ItemStack(Items.GOLD_INGOT), true);
            var unrelatedDiamond = ImmutableRecipeGraphProjector.material(new ItemStack(Items.DIAMOND), true);
            var coalInput = new IngredientRef(
                    List.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.COAL), true)),
                    1, NbtMatchMode.ANY);
            var graph = new ImmutableRecipeGraph(Map.of(
                    wantedRef, List.of(new RecipeNode(ResourceLocation.parse("test:tagged_iron"), wantedRef, 1, List.of(coalInput))),
                    unrelatedGold, List.of(new RecipeNode(ResourceLocation.parse("test:gold"), unrelatedGold, 1, List.of(coalInput))),
                    unrelatedDiamond, List.of(new RecipeNode(ResourceLocation.parse("test:diamond"), unrelatedDiamond, 1, List.of(coalInput)))
            ));
            var manager = mock(RecipeManager.class);
            var level = mock(Level.class);
            when(level.getRecipeManager()).thenReturn(manager);
            var server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            var ingredient = new QuestTaskIngredient(stack -> {
                if (!stack.is(Items.IRON_INGOT)) {
                    fail("单物品收窄谓词不应测试无关物品: " + stack.getItem());
                }
                return ItemStack.isSameItemSameTags(wanted, stack);
            }, List.of(wanted), Set.of(Items.IRON_INGOT));
            assertEquals(Set.of(Items.IRON_INGOT), IngredientMatcher.itemTypesForMatching(ingredient));

            try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
                lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
                ImmutableRecipeGraphProjector.publishCompiled(manager, CraftPlanningRevision.current(), graph, 0);
                var missing = new ArrayList<String>();
                var planned = CraftPlanningApplicationService.planMaterials(
                        List.of(new IngredientSpec(ingredient, 1)),
                        Map.of(StackKey.plain(Items.COAL), 1L, StackKey.plain(Items.DIAMOND), 99L,
                                StackKey.plain(Items.GOLD_INGOT), 99L),
                        level, null, null, missing, 5000);
                assertTrue(missing.isEmpty(), missing.toString());
                assertEquals(1, planned.nodes().size());
                assertTrue(ItemStack.isSameItemSameTags(wanted,
                        planned.rootDemands().get(0).allocations().get(0).material().toStack(1)));
            } finally {
                ImmutableRecipeGraphProjector.clearCache();
            }
        }

        @Test
        void unrestrictedFilterPredicateMatchesAcrossItemTypesAndSuppliesMissingDisplay() {
            if (!RSIntegrationConfig.SERVER_SPEC.isLoaded()) {
                var config = CommentedConfig.inMemory();
                RSIntegrationConfig.SERVER_SPEC.correct(config);
                RSIntegrationConfig.SERVER_SPEC.setConfig(config);
            }
            var diamondRef = ImmutableRecipeGraphProjector.material(new ItemStack(Items.DIAMOND), true);
            var coalInput = new IngredientRef(
                    List.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.COAL), true)),
                    1, NbtMatchMode.ANY);
            var graph = new ImmutableRecipeGraph(Map.of(
                    diamondRef, List.of(new RecipeNode(ResourceLocation.parse("test:coal_to_diamond"),
                            diamondRef, 1, List.of(coalInput)))
            ));
            var manager = mock(RecipeManager.class);
            var level = mock(Level.class);
            when(level.getRecipeManager()).thenReturn(manager);
            var server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            // 模拟 FTB 过滤器任务：展示物是占位符，candidateItemTypes 为 null，必须跨物品匹配。
            var filter = new QuestTaskIngredient(stack -> stack.is(Items.DIAMOND), List.of(new ItemStack(Items.PAPER)));
            assertNull(IngredientMatcher.itemTypesForMatching(filter));

            try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
                lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
                ImmutableRecipeGraphProjector.publishCompiled(manager, CraftPlanningRevision.current(), graph, 0);
                var missing = new ArrayList<String>();
                var blocked = CraftPlanningApplicationService.planMaterials(
                        List.of(new IngredientSpec(filter, 1)), Map.of(), level, null, null, missing, 5000);
                assertEquals(1, blocked.rootDemands().get(0).unresolvedQuantity());
                assertTrue(blocked.rootDemands().get(0).displayHint().is(Items.DIAMOND));

                missing.clear();
                var planned = CraftPlanningApplicationService.planMaterials(
                        List.of(new IngredientSpec(filter, 1)), Map.of(StackKey.plain(Items.COAL), 1L),
                        level, null, null, missing, 5000);
                assertTrue(missing.isEmpty(), missing.toString());
                assertEquals(1, planned.nodes().size());
                assertTrue(planned.rootDemands().get(0).allocations().get(0).material().toStack(1).is(Items.DIAMOND));
            } finally {
                ImmutableRecipeGraphProjector.clearCache();
            }
        }

        private static ItemStack namedVariant(String name) {
            ItemStack stack = new ItemStack(Items.IRON_INGOT);
            stack.getOrCreateTag().putString("variant", name);
            return stack;
        }
    }

}
