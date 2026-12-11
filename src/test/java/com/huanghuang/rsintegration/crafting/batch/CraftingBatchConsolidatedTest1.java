package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.ConsumerCraftingRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionRequestService;
import com.huanghuang.rsintegration.crafting.service.CraftFailureMessages;
import com.huanghuang.rsintegration.crafting.service.CraftPlanResultDispatcher;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.crafting.service.CraftRequestQueues;
import com.huanghuang.rsintegration.crafting.service.CraftStatusRequestPacket;
import com.huanghuang.rsintegration.crafting.service.CraftStorageSelectionService;
import com.huanghuang.rsintegration.crafting.service.DeferredCraftRequestQueue;

import com.huanghuang.rsintegration.api.consumer.ConsumerBatchOrderEntry;
import com.huanghuang.rsintegration.api.consumer.ConsumerBatchOrderReceipt;
import com.huanghuang.rsintegration.api.consumer.ConsumerBatchOrderRequest;
import com.huanghuang.rsintegration.api.consumer.ConsumerBatchRequestId;
import com.huanghuang.rsintegration.api.consumer.ConsumerCancelResult;
import com.huanghuang.rsintegration.api.consumer.ConsumerExternalRequestId;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderId;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderReceipt;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderRequest;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderState;
import com.huanghuang.rsintegration.api.consumer.ConsumerOutputDestination;
import com.huanghuang.rsintegration.api.consumer.ConsumerPlanId;
import com.huanghuang.rsintegration.api.consumer.ConsumerResult;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.RSICraftException;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.endpoint.SessionCraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.server.PlanResponsePublisher;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingBatchConsolidatedTest1 {
    @Nested
    class BulkOperationMaterialsTest extends BootstrapTest {
        @Test
        void fiftyMillionOperationsKeepTemplatesAndLongSourceQuantities() {
            int operations = 50_000_000;
            var specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 64),
                    IngredientSpec.EMPTY, new IngredientSpec(Ingredient.of(Items.GOLD_INGOT), 2));
            ItemStack tagged = new ItemStack(Items.GOLD_INGOT, operations * 2);
            tagged.getOrCreateTag().putString("origin", "producer");
            var initial = List.of(new ItemStack(Items.IRON_INGOT, Integer.MAX_VALUE),
                    new ItemStack(Items.IRON_INGOT, (int) (64L * operations - Integer.MAX_VALUE)));
            var plan = BulkOperationMaterials.tryCreate(MaterialPlan.graphSlots(specs), operations, initial, List.of(tagged));
            assertNotNull(plan);
            assertEquals(2, plan.initialMaterials(0, operations).size());
            assertEquals(64L * operations, plan.initialMaterials(0, operations).stream().mapToLong(ItemStack::getCount).sum());
            assertEquals(Integer.MAX_VALUE / 64, plan.maxBatchSize());
            var batch = plan.batchMaterials(operations - 3, 3);
            assertEquals(192, batch.get(0).stack().getCount());
            assertEquals("slot:2", batch.get(1).entryId());
            assertEquals(6, batch.get(1).stack().getCount());
            assertEquals("producer", batch.get(1).stack().getTag().getString("origin"));
            batch.get(1).stack().getTag().putString("origin", "mutated");
            assertEquals("producer", plan.batchMaterials(0, 1).get(1).stack().getTag().getString("origin"));
            assertEquals(Integer.MAX_VALUE, initial.get(0).getCount());
            assertEquals(operations * 2, tagged.getCount());
            assertTrue(plan.initialRemainder().isEmpty());
            assertTrue(plan.producerRemainder().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> plan.batchMaterials(0, operations));
        }

        @Test
        void repeatedSlotsShareOnePoolWithoutDoubleCounting() {
            var need = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2);
            var stock = List.of(new ItemStack(Items.IRON_INGOT, 11));
            var layout = MaterialPlan.graphSlots(List.of(need, need));
            var plan = BulkOperationMaterials.tryCreate(layout, 2, stock, List.of());
            assertNotNull(plan);
            assertEquals(3, plan.initialRemainder().get(0).getCount());
            assertEquals(8, plan.initialMaterials(0, 2).stream().mapToInt(ItemStack::getCount).sum());
            assertNull(BulkOperationMaterials.tryCreate(layout, 3, stock, List.of()));
            assertEquals(11, stock.get(0).getCount());
        }

        @Test
        void mixedNbtMixedSourcesAndReusableInputsKeepOriginalAllocationPath() {
            var spec = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
            ItemStack tagged = new ItemStack(Items.IRON_INGOT, 4);
            tagged.getOrCreateTag().putString("variant", "other");
            var stock = List.of(new ItemStack(Items.IRON_INGOT, 4), tagged);
            var layout = MaterialPlan.graphSlots(List.of(spec));
            assertNull(BulkOperationMaterials.tryCreate(layout, 8, stock, List.of()));
            assertNull(BulkOperationMaterials.tryCreate(layout, 8,
                    List.of(new ItemStack(Items.IRON_INGOT, 4)), List.of(new ItemStack(Items.IRON_INGOT, 4))));
            assertNull(BulkOperationMaterials.tryCreate(MaterialPlan.graphSlots(List.of(new IngredientSpec(spec.ingredient(), 1, DemandRole.CATALYST))),
                    4, stock, List.of()));
        }
    }

    @Nested
    class CachedCraftingOutputTest extends BootstrapTest {

        @Test
        void cachedExecutionUsesSpecializedResultForRecipeWithoutStaticOutput() {
            ResourceLocation recipeId = new ResourceLocation("rsi_test", "cached_dynamic_result");
            CraftingRecipe recipe = mock(CraftingRecipe.class);
            when(recipe.getId()).thenReturn(recipeId);
            when(recipe.getResultItem(any())).thenReturn(ItemStack.EMPTY);

            ModRecipeHandler handler = mock(ModRecipeHandler.class);
            when(handler.canHandle(recipe)).thenReturn(true);
            when(handler.getResultItem(recipe, RegistryAccess.EMPTY))
                    .thenReturn(new ItemStack(Items.DIAMOND));
            ModRecipeHandlers.register(handler);

            ItemStack result = CraftExecutionRequestService.resolveCachedRecipeOutput(
                    recipe, RegistryAccess.EMPTY, null);

            assertEquals(Items.DIAMOND, result.getItem());
        }
    }

    @Nested
    class ConsumerOrderJournalTest extends BootstrapTest {
        @Test
        void journalRestoresOrdersAndIdempotencyResults() {
            UUID playerId = UUID.randomUUID();
            ResourceLocation consumerId = resource("consumer");
            ConsumerOrderId orderId = new ConsumerOrderId(UUID.randomUUID());
            ConsumerExternalRequestId requestId =
                    new ConsumerExternalRequestId(UUID.randomUUID());
            ConsumerOrderReceipt receipt = new ConsumerOrderReceipt(
                    orderId, ConsumerOrderState.ACCEPTED);
            ConsumerOrderRequest request = new ConsumerOrderRequest(
                    consumerId, requestId, new ConsumerPlanId(UUID.randomUUID()));
            ConsumerCraftingRuntime.OrderRecord order =
                    new ConsumerCraftingRuntime.OrderRecord(
                            orderId,
                            playerId,
                            consumerId,
                            requestId,
                            resource("recipe"),
                            ConsumerOutputDestination.PLAYER_INVENTORY,
                            100L
                    );
            ConsumerCraftingRuntime.SubmitKey submitKey =
                    new ConsumerCraftingRuntime.SubmitKey(
                            playerId, consumerId, requestId.value());
            ConsumerCraftingRuntime.SubmissionRecord submission =
                    new ConsumerCraftingRuntime.SubmissionRecord(
                            request.planId(),
                            ConsumerResult.success(receipt)
                    );
            ConsumerBatchRequestId batchId =
                    new ConsumerBatchRequestId(UUID.randomUUID());
            ConsumerBatchOrderRequest batchRequest =
                    new ConsumerBatchOrderRequest(
                            consumerId, batchId, List.of(request));
            ConsumerCraftingRuntime.BatchSubmitKey batchKey =
                    new ConsumerCraftingRuntime.BatchSubmitKey(
                            playerId, consumerId, batchId.value());
            ConsumerCraftingRuntime.BatchSubmissionRecord batchRecord =
                    new ConsumerCraftingRuntime.BatchSubmissionRecord(
                            List.of(request),
                            ConsumerResult.success(
                                    new ConsumerBatchOrderReceipt(
                                            batchId,
                                            List.of(new ConsumerBatchOrderEntry(
                                                    requestId,
                                                    ConsumerResult.success(receipt)
                                            ))
                                    )
                            )
                    );
            ConsumerCraftingRuntime.CancelKey cancelKey =
                    new ConsumerCraftingRuntime.CancelKey(
                            playerId,
                            consumerId,
                            UUID.randomUUID()
                    );
            ConsumerCraftingRuntime.CancelRecord cancelRecord =
                    new ConsumerCraftingRuntime.CancelRecord(
                            orderId,
                            ConsumerResult.success(
                                    new ConsumerCancelResult(
                                            orderId,
                                            ConsumerOrderState.CANCELLED
                                    )
                            )
                    );

            ConsumerCraftingRuntime.Journal journal =
                    new ConsumerCraftingRuntime.Journal();
            journal.putOrder(order);
            journal.putSubmission(submitKey, submission);
            journal.putBatch(batchKey, batchRecord);
            journal.putCancel(cancelKey, cancelRecord);
            CompoundTag saved = journal.save(new CompoundTag());
            ConsumerCraftingRuntime.Journal loaded =
                    new ConsumerCraftingRuntime.Journal(saved);

            assertEquals(1, loaded.orders.size());
            assertEquals(
                    ConsumerOrderState.FAILED,
                    loaded.orders.get(orderId).status().state()
            );
            assertEquals(
                    receipt,
                    loaded.submissions.get(submitKey).result().value()
            );
            assertTrue(loaded.batches.containsKey(batchKey));
            assertEquals(
                    ConsumerOrderState.CANCELLED,
                    loaded.cancellations.get(cancelKey)
                            .result().value().state()
            );
        }

        @Test
        void corruptEntriesDoNotBlockOtherJournalRecords() {
            CompoundTag tag = new CompoundTag();
            tag.putInt("version", 1);
            ListTag orders = new ListTag();
            CompoundTag corrupt = new CompoundTag();
            corrupt.putUUID("id", UUID.randomUUID());
            corrupt.putUUID("player", UUID.randomUUID());
            corrupt.putUUID("external", UUID.randomUUID());
            corrupt.putString("consumer", "test:consumer");
            corrupt.putByteArray("status", new byte[]{1, 2, 3});
            orders.add(corrupt);
            tag.put("orders", orders);

            ConsumerCraftingRuntime.Journal loaded =
                    new ConsumerCraftingRuntime.Journal(tag);

            assertTrue(loaded.orders.isEmpty());
        }

        private static ResourceLocation resource(String path) {
            return new ResourceLocation("test", path);
        }
    }

    @Nested
    class CraftFailureMessagesTest {
        @Test
        void structuredNetworkReasonDoesNotDependOnExceptionText() {
            RSICraftException failure =
                    RSICraftException.networkUnavailable(new RuntimeException("third-party detail"));

            TranslatableContents contents = (TranslatableContents) CraftFailureMessages
                    .build(failure, new ResourceLocation("test", "recipe")).getContents();

            assertEquals("rsi.generic.error.network_unavailable", contents.getKey());
            assertEquals(RSICraftException.Reason.NETWORK_UNAVAILABLE, failure.reason());
            assertTrue(failure.retryable());
        }

        @Test
        void unexpectedExceptionUsesCleanFallbackMessageWithoutRawExceptionText() {
            TranslatableContents contents = (TranslatableContents) CraftFailureMessages
                    .build(new IllegalStateException("internal stack leak"), new ResourceLocation("test", "recipe"))
                    .getContents();

            assertEquals("rsi.generic.error.craft_failed_generic", contents.getKey());
            assertEquals(0, contents.getArgs().length);
        }
    }

    @Nested
    class CraftRequestCoordinatorTest extends BootstrapTest {
        @Test
        void typedPreviewBorrowsOnlyAvailableTickTimeAndKeepsTheBaseOnBusyTicks() {
            long ms = 1_000_000L;
            long base = 5 * ms;
            long idleMax = 20 * ms;
            assertEquals(idleMax, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idleMax, 40 * ms, true));
            assertEquals(8 * ms, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idleMax, 20 * ms, true));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idleMax, 13 * ms, true));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idleMax, 40 * ms, false));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idleMax, 0L, true));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, 0L, 40 * ms, true));
        }

        @Test
        void cancelRemovesOnlyTheMatchingPreviewFromBothQueues() {
            ServerPlayer player = mock(ServerPlayer.class);
            ServerPlayer otherPlayer = mock(ServerPlayer.class);
            UUID playerId = UUID.randomUUID();
            UUID otherPlayerId = UUID.randomUUID();
            when(player.getUUID()).thenReturn(playerId);
            when(player.hasDisconnected()).thenReturn(true);
            when(otherPlayer.getUUID()).thenReturn(otherPlayerId);

            ResourceLocation recipeId = new ResourceLocation("rsi", "test");
            var requests = CraftPlanningRuntime.planRequests();
            var typedQueue = CraftPlanningRuntime.typedPreviewRequests();
            var admitted = new ArrayList<Long>();
            Consumer<ServerPlayer> action = ignored -> {};

            try {
                long cancelled = CraftRequestCoordinator.beginPreview(player, 1L, recipeId);
                long retained = CraftRequestCoordinator.beginPreview(player, 2L, recipeId);
                long other = CraftRequestCoordinator.beginPreview(otherPlayer, 1L, recipeId);
                assertNotEquals(0L, cancelled);
                assertNotEquals(0L, retained);
                assertNotEquals(0L, other);
                var retainedWarmUp = new DeferredCraftRequestQueue.Entry<>(playerId, true, retained, action);
                var otherWarmUp = new DeferredCraftRequestQueue.Entry<>(otherPlayerId, true, other, action);
                var warmUpExecution = new DeferredCraftRequestQueue.Entry<>(playerId, false, 0L, action);
                var queuedExecution = new DeferredCraftRequestQueue.Entry<>(playerId, false, 0L, action);

                assertTrue(CraftRequestQueues.offerWarmUp(
                        new DeferredCraftRequestQueue.Entry<>(playerId, true, cancelled, action)));
                assertTrue(CraftRequestQueues.offerWarmUp(retainedWarmUp));
                assertTrue(CraftRequestQueues.offerWarmUp(otherWarmUp));
                assertTrue(CraftRequestQueues.offerWarmUp(warmUpExecution));
                assertTrue(CraftRequestQueues.offerExecution(queuedExecution));
                enqueueTyped(typedQueue, playerId, cancelled, admitted);
                enqueueTyped(typedQueue, playerId, retained, admitted);
                enqueueTyped(typedQueue, otherPlayerId, other, admitted);

                CraftRequestCoordinator.cancelPlanning(player, 1L);
                CraftRequestCoordinator.cancelPlanning(player, 1L);

                assertFalse(requests.isCurrent(playerId, cancelled));
                assertTrue(requests.isCurrent(playerId, retained));
                assertTrue(requests.isCurrent(otherPlayerId, other));
                assertEquals(0L, requests.generationForRequest(playerId, 1L));
                assertEquals(other, requests.generationForRequest(otherPlayerId, 1L));
                assertSame(retainedWarmUp, CraftRequestQueues.pollWarmUp());
                assertSame(otherWarmUp, CraftRequestQueues.pollWarmUp());
                assertSame(warmUpExecution, CraftRequestQueues.pollWarmUp());
                assertNull(CraftRequestQueues.pollWarmUp());
                assertSame(queuedExecution, CraftRequestQueues.pollExecution());
                assertNull(CraftRequestQueues.pollExecution());
                typedQueue.run(3, System.nanoTime(), -1L, request -> true);
                assertEquals(List.of(retained, other), admitted);
            } finally {
                CraftRequestCoordinator.onPlayerLogout(playerId);
                CraftRequestCoordinator.onPlayerLogout(otherPlayerId);
            }
        }

        @Test
        void timedOutPreviewDropsLateResultsAndReleasesOnlyItsQueueEntries() {
            ServerPlayer player = mock(ServerPlayer.class);
            UUID playerId = UUID.randomUUID();
            when(player.getUUID()).thenReturn(playerId);
            when(player.hasDisconnected()).thenReturn(true);
            MinecraftServer server = mock(MinecraftServer.class);
            PlayerList players = mock(PlayerList.class);
            ServerLevel level = mock(ServerLevel.class);
            when(server.getPlayerList()).thenReturn(players);
            when(players.getPlayer(playerId)).thenReturn(player);
            when(server.overworld()).thenReturn(level);

            ResourceLocation recipeId = new ResourceLocation("test", "timed_out_plan");
            var requests = CraftPlanningRuntime.planRequests();
            var typed = CraftPlanningRuntime.typedPreviewRequests();
            var admitted = new ArrayList<Long>();
            Consumer<ServerPlayer> action = ignored -> fail("超时的目录队列项不应运行");
            long old = CraftRequestCoordinator.beginPreview(player, 1L, recipeId);
            long current = CraftRequestCoordinator.beginPreview(player, 2L, recipeId);
            var late = CraftPlanResultDispatcher.networkSink(player, 1L, old);

            try (var recipes = mockStatic(RecipeIndex.class);
                 var publisher = mockStatic(PlanResponsePublisher.class)) {
                assertTrue(CraftRequestQueues.offerWarmUp(new DeferredCraftRequestQueue.Entry<>(
                        playerId, true, old, action, System.nanoTime() - CraftRequestQueues.CATALOG_TIMEOUT_NANOS)));
                var retained = new DeferredCraftRequestQueue.Entry<>(playerId, true, current, action);
                assertTrue(CraftRequestQueues.offerWarmUp(retained));
                enqueueTyped(typed, playerId, old, admitted);
                enqueueTyped(typed, playerId, current, admitted);

                CraftRequestCoordinator.tickWarmUpRequests(server);
                late.success(mock(PlanResponse.class), null);
                late.cancelled(Component.empty());
                publisher.verifyNoInteractions();
                assertFalse(requests.isCurrent(playerId, old));
                assertTrue(requests.isCurrent(playerId, current));
                assertSame(retained, CraftRequestQueues.pollWarmUp());
                assertNull(CraftRequestQueues.pollWarmUp());
                typed.run(2, System.nanoTime(), -1L, request -> true);
                assertEquals(List.of(current), admitted);
            } finally {
                CraftRequestCoordinator.onPlayerLogout(playerId);
            }
        }

        @Test
        void responseIsPublishedOnceAndItsLeaseSurvivesUntilThePreviewIsClosed() {
            ServerPlayer player = mock(ServerPlayer.class);
            UUID playerId = UUID.randomUUID();
            when(player.getUUID()).thenReturn(playerId);
            when(player.hasDisconnected()).thenReturn(true);
            ResourceLocation recipeId = new ResourceLocation("test", "confirmed_preview");
            long requestId = 11L;
            long generation = CraftRequestCoordinator.beginPreview(player, requestId, recipeId);
            var key = new PlanCache.Key(playerId, recipeId, Map.of(), 1, "");
            var snapshot = PlanningSnapshotFactory.capture(playerId, generation, recipeId, Map.of(),
                    Map.of(), new ImmutableRecipeGraph(Map.of()), "", "", false);
            var plan = mock(PlanResponse.class);
            when(plan.outcome()).thenReturn(PlanOutcome.READY);

            try (var publisher = mockStatic(PlanResponsePublisher.class)) {
                CraftPlanningRuntime.planCache().put(key, plan, snapshot, System.nanoTime());
                CraftPlanResultDispatcher.networkSink(player, requestId, generation).success(plan, snapshot);
                CraftPlanResultDispatcher.networkSink(player, requestId, generation).error(
                        PlanOutcome.RUNTIME_UNAVAILABLE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.INTERNAL_ERROR));
                publisher.verify(() -> PlanResponsePublisher.send(player, plan, requestId, generation,
                        snapshot.preferences().materialSources()), times(1));
                publisher.verifyNoMoreInteractions();
                assertFalse(CraftPlanningRuntime.planRequests().isCurrent(playerId, generation));
                assertNotNull(CraftPlanningRuntime.planCache().peekForRequest(key, requestId));

                CraftRequestCoordinator.cancelPlanning(player, requestId);
                assertNull(CraftPlanningRuntime.planCache().peekForRequest(key, requestId));
            } finally {
                CraftRequestCoordinator.onPlayerLogout(playerId);
            }
        }

        private static void enqueueTyped(TypedPreviewAdmissionQueue queue, UUID playerId,
                                         long generation, List<Long> admitted) {
            assertEquals(TypedPreviewAdmissionQueue.OfferResult.QUEUED, queue.offer(
                    new TypedPreviewAdmissionQueue.Request(playerId, generation, System.nanoTime(),
                            () -> admitted.add(generation), () -> {}, ignored -> {})));
        }
    }

    @Nested
    class CraftStatusRequestPacketTest extends BootstrapTest {

        private static FriendlyByteBuf buffer() {
            return new FriendlyByteBuf(Unpooled.buffer());
        }

        @Test
        void allCraftsRequestRoundTrips() {
            FriendlyByteBuf buf = buffer();
            new CraftStatusRequestPacket().encode(buf);

            CraftStatusRequestPacket decoded = CraftStatusRequestPacket.decode(buf);
            assertTrue(decoded.requestsAll());
            assertNull(decoded.craftId());
            assertEquals(0, buf.readableBytes());
        }

        @Test
        void specificCraftRequestRoundTrips() {
            UUID craftId = UUID.randomUUID();
            FriendlyByteBuf buf = buffer();
            new CraftStatusRequestPacket(craftId).encode(buf);

            CraftStatusRequestPacket decoded = CraftStatusRequestPacket.decode(buf);
            assertFalse(decoded.requestsAll());
            assertEquals(craftId, decoded.craftId());
            assertEquals(0, buf.readableBytes());
        }

        @Test
        void rejectedRequestsDoNotExtendCooldownAndLogoutResetsIt() {
            UUID player = UUID.randomUUID();
            try {
                assertTrue(CraftStatusRequestPacket.tryAcceptRequest(player, 1_000));
                assertFalse(CraftStatusRequestPacket.tryAcceptRequest(player, 1_499));
                assertTrue(CraftStatusRequestPacket.tryAcceptRequest(player, 1_500));
                CraftStatusRequestPacket.onPlayerLogout(player);
                assertTrue(CraftStatusRequestPacket.tryAcceptRequest(player, 1_501));
            } finally {
                CraftStatusRequestPacket.onPlayerLogout(player);
            }
        }
    }

    @Nested
    class CraftStorageSelectionServiceTest extends BootstrapTest {
        @Test
        void currentEndpointIsSharedByPreviewAndExecutionSelection() {
            ServerPlayer player = player();
            StorageSession session = mock(StorageSession.class);
            CraftStorageEndpoint endpoint = new SessionCraftStorageEndpoint(session);
            when(session.reference()).thenReturn(
                    new StorageReference(new StorageBackendId("beyonddimensions"), "current"));

            try (var restock = mockStatic(StorageRestockSupport.class)) {
                restock.when(() -> StorageRestockSupport.resolve(player))
                        .thenReturn(Optional.of(endpoint));

                CraftStorageSelectionService.Selection selected =
                        CraftStorageSelectionService.select(player, null, null, null, null);

                assertSame(endpoint, selected.endpoint());
                assertSame(endpoint.session().reference(), selected.reference());
            }
        }

        @Test
        void unavailableExplicitReferenceDoesNotFallBackToAnotherNetwork() {
            ServerPlayer player = player();
            StorageReference requested =
                    new StorageReference(new StorageBackendId("refinedstorage"), "v1|missing");

            try (var endpoints = mockStatic(CraftStorageEndpoints.class)) {
                endpoints.when(() -> CraftStorageEndpoints.resolve(requested, player))
                        .thenReturn(Optional.empty());

                CraftStorageSelectionService.Selection selected =
                        CraftStorageSelectionService.select(player, null, null, null, requested);

                assertTrue(selected.failed());
                assertSame(requested, selected.reference());
            }
        }

        private static ServerPlayer player() {
            ServerPlayer player = mock(ServerPlayer.class);
            when(player.getGameProfile()).thenReturn(
                    new GameProfile(UUID.randomUUID(), "selection-test"));
            return player;
        }
    }

    @Nested
    class DeferredCraftRequestQueueTest {
        @Test
        void loadingRequestsExpireWithoutExecutingAndCanBeRetried() {
            DeferredCraftRequestQueue<Runnable> queue = new DeferredCraftRequestQueue<>(2);
            UUID player = UUID.randomUUID();
            Runnable mustNotRun = () -> { throw new AssertionError("到期请求不应执行"); };
            queue.offer(new DeferredCraftRequestQueue.Entry<>(player, true, 1L, mustNotRun, 100L));
            queue.offer(new DeferredCraftRequestQueue.Entry<>(player, false, 0L, mustNotRun, 110L));

            assertNull(queue.pollExpired(129L, 30L));
            assertTrue(queue.pollExpired(130L, 30L).preview());
            assertFalse(queue.pollExpired(140L, 30L).preview());
            assertNull(queue.poll());
            assertTrue(queue.offer(new DeferredCraftRequestQueue.Entry<>(player, false, 0L, mustNotRun, 141L)));
            assertEquals(1, queue.size());
        }

        @Test
        void separatePreviewsDoNotReplaceEachOther() {
            DeferredCraftRequestQueue<String> queue = new DeferredCraftRequestQueue<>(3);
            UUID player = UUID.randomUUID();

            assertTrue(queue.offer(new DeferredCraftRequestQueue.Entry<>(player, true, 1L, "old")));
            assertTrue(queue.offer(new DeferredCraftRequestQueue.Entry<>(player, false, 0L, "execute")));
            assertTrue(queue.offer(new DeferredCraftRequestQueue.Entry<>(player, true, 2L, "new")));

            assertEquals("old", queue.poll().payload());
            assertEquals("execute", queue.poll().payload());
            assertEquals("new", queue.poll().payload());
            assertNull(queue.poll());
        }

        @Test
        void capacityRejectsAdditionalExecutionButAllowsPreviewReplacement() {
            DeferredCraftRequestQueue<String> queue = new DeferredCraftRequestQueue<>(2);
            UUID first = UUID.randomUUID();

            assertTrue(queue.offer(new DeferredCraftRequestQueue.Entry<>(first, true, 1L, "old")));
            assertTrue(queue.offer(new DeferredCraftRequestQueue.Entry<>(UUID.randomUUID(), false, 0L, "run")));
            assertFalse(queue.offer(new DeferredCraftRequestQueue.Entry<>(UUID.randomUUID(), false, 0L, "full")));
            assertFalse(queue.offer(new DeferredCraftRequestQueue.Entry<>(first, true, 2L, "new task")));
            assertTrue(queue.offer(new DeferredCraftRequestQueue.Entry<>(first, true, 1L, "new")));
            assertEquals(2, queue.size());
        }

        @Test
        void logoutRemovesOnlyThatPlayersRequests() {
            DeferredCraftRequestQueue<String> queue = new DeferredCraftRequestQueue<>(3);
            UUID leaving = UUID.randomUUID();
            UUID staying = UUID.randomUUID();
            queue.offer(new DeferredCraftRequestQueue.Entry<>(leaving, false, 0L, "leave"));
            queue.offer(new DeferredCraftRequestQueue.Entry<>(staying, false, 0L, "stay"));

            queue.removePlayer(leaving);

            assertEquals("stay", queue.poll().payload());
            assertNull(queue.poll());
        }
    }

}
