package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.api.consumer.*;
import com.huanghuang.rsintegration.crafting.RSICraftException;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.SessionCraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.server.PlanResponsePublisher;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressServer;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.service.*;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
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

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CraftingBatchConsolidatedTest1 {
    @Nested class BulkOperationMaterialsTest extends BootstrapTest {
        @Test void fiftyMillionOperationsKeepTemplatesAndLongSourceQuantities() {
            int ops = 50_000_000;
            var specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 64), IngredientSpec.EMPTY, new IngredientSpec(Ingredient.of(Items.GOLD_INGOT), 2));
            ItemStack tagged = new ItemStack(Items.GOLD_INGOT, ops * 2); tagged.getOrCreateTag().putString("origin", "producer");
            var init = List.of(new ItemStack(Items.IRON_INGOT, Integer.MAX_VALUE), new ItemStack(Items.IRON_INGOT, (int) (64L * ops - Integer.MAX_VALUE)));
            var plan = BulkOperationMaterials.tryCreate(MaterialPlan.graphSlots(specs), ops, init, List.of(tagged));
            assertNotNull(plan); assertEquals(2, plan.initialMaterials(0, ops).size());
            assertEquals(64L * ops, plan.initialMaterials(0, ops).stream().mapToLong(ItemStack::getCount).sum());
            assertEquals(Integer.MAX_VALUE / 64, plan.maxBatchSize());
            var batch = plan.batchMaterials(ops - 3, 3);
            assertEquals(192, batch.get(0).stack().getCount()); assertEquals("slot:2", batch.get(1).entryId());
            assertEquals(6, batch.get(1).stack().getCount()); assertEquals("producer", batch.get(1).stack().getTag().getString("origin"));
            batch.get(1).stack().getTag().putString("origin", "mutated");
            assertEquals("producer", plan.batchMaterials(0, 1).get(1).stack().getTag().getString("origin"));
            assertEquals(Integer.MAX_VALUE, init.get(0).getCount()); assertEquals(ops * 2, tagged.getCount());
            assertTrue(plan.initialRemainder().isEmpty()); assertTrue(plan.producerRemainder().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> plan.batchMaterials(0, ops));
        }

        @Test void repeatedSlotsShareOnePoolWithoutDoubleCounting() {
            var need = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2); var stock = List.of(new ItemStack(Items.IRON_INGOT, 11));
            var layout = MaterialPlan.graphSlots(List.of(need, need));
            var plan = BulkOperationMaterials.tryCreate(layout, 2, stock, List.of());
            assertNotNull(plan); assertEquals(3, plan.initialRemainder().get(0).getCount());
            assertEquals(8, plan.initialMaterials(0, 2).stream().mapToInt(ItemStack::getCount).sum());
            assertNull(BulkOperationMaterials.tryCreate(layout, 3, stock, List.of())); assertEquals(11, stock.get(0).getCount());
        }

        @Test void mixedNbtMixedSourcesAndReusableInputsKeepOriginalAllocationPath() {
            var spec = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
            ItemStack tagged = new ItemStack(Items.IRON_INGOT, 4); tagged.getOrCreateTag().putString("variant", "other");
            var stock = List.of(new ItemStack(Items.IRON_INGOT, 4), tagged); var layout = MaterialPlan.graphSlots(List.of(spec));
            assertNull(BulkOperationMaterials.tryCreate(layout, 8, stock, List.of()));
            assertNull(BulkOperationMaterials.tryCreate(layout, 8, List.of(new ItemStack(Items.IRON_INGOT, 4)), List.of(new ItemStack(Items.IRON_INGOT, 4))));
            assertNull(BulkOperationMaterials.tryCreate(MaterialPlan.graphSlots(List.of(new IngredientSpec(spec.ingredient(), 1, DemandRole.CATALYST))), 4, stock, List.of()));
        }
    }

    @Nested class CachedCraftingOutputTest extends BootstrapTest {
        @Test void cachedExecutionUsesSpecializedResultForRecipeWithoutStaticOutput() {
            CraftingRecipe r = mock(CraftingRecipe.class); when(r.getId()).thenReturn(id("rsi_test:cached_dynamic_result")); when(r.getResultItem(any())).thenReturn(ItemStack.EMPTY);
            ModRecipeHandler h = mock(ModRecipeHandler.class); when(h.canHandle(r)).thenReturn(true); when(h.getResultItem(r, RegistryAccess.EMPTY)).thenReturn(new ItemStack(Items.DIAMOND));
            ModRecipeHandlers.register(h);
            assertEquals(Items.DIAMOND, CraftExecutionRequestService.resolveCachedRecipeOutput(r, RegistryAccess.EMPTY, null).getItem());
        }
    }

    @Nested class ConsumerOrderJournalTest extends BootstrapTest {
        @Test void journalRestoresOrdersAndIdempotencyResults() {
            UUID pid = UUID.randomUUID(); ResourceLocation cid = id("consumer");
            var oid = new ConsumerOrderId(UUID.randomUUID()); var reqId = new ConsumerExternalRequestId(UUID.randomUUID());
            var rcpt = new ConsumerOrderReceipt(oid, ConsumerOrderState.ACCEPTED);
            var req = new ConsumerOrderRequest(cid, reqId, new ConsumerPlanId(UUID.randomUUID()));
            var sk = new ConsumerCraftingRuntime.SubmitKey(pid, cid, reqId.value());
            var bid = new ConsumerBatchRequestId(UUID.randomUUID()); var bk = new ConsumerCraftingRuntime.BatchSubmitKey(pid, cid, bid.value());
            var ck = new ConsumerCraftingRuntime.CancelKey(pid, cid, UUID.randomUUID());
            var j = new ConsumerCraftingRuntime.Journal();
            j.putOrder(new ConsumerCraftingRuntime.OrderRecord(oid, pid, cid, reqId, id("recipe"), ConsumerOutputDestination.PLAYER_INVENTORY, 100L));
            j.putSubmission(sk, new ConsumerCraftingRuntime.SubmissionRecord(req.planId(), ConsumerResult.success(rcpt)));
            j.putBatch(bk, new ConsumerCraftingRuntime.BatchSubmissionRecord(List.of(req), ConsumerResult.success(new ConsumerBatchOrderReceipt(bid, List.of(new ConsumerBatchOrderEntry(reqId, ConsumerResult.success(rcpt)))))));
            j.putCancel(ck, new ConsumerCraftingRuntime.CancelRecord(oid, ConsumerResult.success(new ConsumerCancelResult(oid, ConsumerOrderState.CANCELLED))));
            var loaded = new ConsumerCraftingRuntime.Journal(j.save(new CompoundTag()));
            assertEquals(1, loaded.orders.size()); assertEquals(ConsumerOrderState.FAILED, loaded.orders.get(oid).status().state());
            assertEquals(rcpt, loaded.submissions.get(sk).result().value()); assertTrue(loaded.batches.containsKey(bk));
            assertEquals(ConsumerOrderState.CANCELLED, loaded.cancellations.get(ck).result().value().state());
        }

        @Test void corruptEntriesDoNotBlockOtherJournalRecords() {
            CompoundTag tag = new CompoundTag(), c = new CompoundTag(); tag.putInt("version", 1); ListTag orders = new ListTag();
            c.putUUID("id", UUID.randomUUID()); c.putUUID("player", UUID.randomUUID()); c.putUUID("external", UUID.randomUUID());
            c.putString("consumer", "test:consumer"); c.putByteArray("status", new byte[]{1, 2, 3}); orders.add(c); tag.put("orders", orders);
            assertTrue(new ConsumerCraftingRuntime.Journal(tag).orders.isEmpty());
        }
    }

    @Nested class CraftFailureMessagesTest {
        @Test void structuredNetworkReasonDoesNotDependOnExceptionText() {
            var f = RSICraftException.networkUnavailable(new RuntimeException("third-party detail"));
            var c = (TranslatableContents) CraftFailureMessages.build(f, id("recipe")).getContents();
            assertEquals("rsi.generic.error.network_unavailable", c.getKey());
            assertEquals(RSICraftException.Reason.NETWORK_UNAVAILABLE, f.reason()); assertTrue(f.retryable());
        }
        @Test void unexpectedExceptionUsesCleanFallbackMessageWithoutRawExceptionText() {
            var c = (TranslatableContents) CraftFailureMessages.build(new IllegalStateException("internal stack leak"), id("recipe")).getContents();
            assertEquals("rsi.generic.error.craft_failed_generic", c.getKey()); assertEquals(0, c.getArgs().length);
        }
    }

    @Nested class CraftRequestCoordinatorTest extends BootstrapTest {
        @Test void typedPreviewBorrowsOnlyAvailableTickTimeAndKeepsTheBaseOnBusyTicks() {
            long ms = 1_000_000L, base = 5 * ms, idle = 20 * ms;
            assertEquals(idle, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idle, 40 * ms, true));
            assertEquals(8 * ms, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idle, 20 * ms, true));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idle, 13 * ms, true));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idle, 40 * ms, false));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, idle, 0L, true));
            assertEquals(base, CraftRequestCoordinator.typedPreviewBudgetNanos(base, 0L, 40 * ms, true));
        }

        @Test void cancelRemovesOnlyTheMatchingPreviewFromBothQueues() {
            ServerPlayer p = mock(ServerPlayer.class), op = mock(ServerPlayer.class); UUID pid = UUID.randomUUID(), opid = UUID.randomUUID();
            when(p.getUUID()).thenReturn(pid); when(p.hasDisconnected()).thenReturn(true); when(op.getUUID()).thenReturn(opid);
            ResourceLocation rid = id("rsi:test"); var reqs = CraftPlanningRuntime.planRequests(); var tq = CraftPlanningRuntime.typedPreviewRequests();
            var adm = new ArrayList<Long>(); Consumer<ServerPlayer> act = i -> {};
            try {
                long can = CraftRequestCoordinator.beginPreview(p, 1L, rid), ret = CraftRequestCoordinator.beginPreview(p, 2L, rid), oth = CraftRequestCoordinator.beginPreview(op, 1L, rid);
                assertNotEquals(0L, can); assertNotEquals(0L, ret); assertNotEquals(0L, oth);
                var retW = new DeferredCraftRequestQueue.Entry<>(pid, true, ret, act);
                var othW = new DeferredCraftRequestQueue.Entry<>(opid, true, oth, act);
                var wExec = new DeferredCraftRequestQueue.Entry<>(pid, false, 0L, act);
                var qExec = new DeferredCraftRequestQueue.Entry<>(pid, false, 0L, act);
                assertTrue(CraftRequestQueues.offerWarmUp(new DeferredCraftRequestQueue.Entry<>(pid, true, can, act)));
                assertTrue(CraftRequestQueues.offerWarmUp(retW)); assertTrue(CraftRequestQueues.offerWarmUp(othW));
                assertTrue(CraftRequestQueues.offerWarmUp(wExec)); assertTrue(CraftRequestQueues.offerExecution(qExec));
                enqueueTyped(tq, pid, can, adm); enqueueTyped(tq, pid, ret, adm); enqueueTyped(tq, opid, oth, adm);
                CraftRequestCoordinator.cancelPlanning(p, 1L); CraftRequestCoordinator.cancelPlanning(p, 1L);
                assertFalse(reqs.isCurrent(pid, can)); assertTrue(reqs.isCurrent(pid, ret)); assertTrue(reqs.isCurrent(opid, oth));
                assertEquals(0L, reqs.generationForRequest(pid, 1L)); assertEquals(oth, reqs.generationForRequest(opid, 1L));
                assertSame(retW, CraftRequestQueues.pollWarmUp()); assertSame(othW, CraftRequestQueues.pollWarmUp());
                assertSame(wExec, CraftRequestQueues.pollWarmUp()); assertNull(CraftRequestQueues.pollWarmUp());
                assertSame(qExec, CraftRequestQueues.pollExecution()); assertNull(CraftRequestQueues.pollExecution());
                tq.run(3, System.nanoTime(), -1L, r -> true); assertEquals(List.of(ret, oth), adm);
            } finally { CraftRequestCoordinator.onPlayerLogout(pid); CraftRequestCoordinator.onPlayerLogout(opid); }
        }

        @Test void longColdStartReleasesPreviewOnceWhenCatalogBecomesReady() {
            UUID pid = UUID.randomUUID();
            ServerPlayer player = mock(ServerPlayer.class);
            when(player.getUUID()).thenReturn(pid);
            MinecraftServer server = mock(MinecraftServer.class);
            PlayerList players = mock(PlayerList.class);
            ServerLevel level = mock(ServerLevel.class);
            when(server.getPlayerList()).thenReturn(players);
            when(players.getPlayer(pid)).thenReturn(player);
            when(server.overworld()).thenReturn(level);
            var admitted = new ArrayList<ServerPlayer>();
            try (var index = mockStatic(RecipeIndex.class); var progress = mockStatic(PlanningProgressServer.class)) {
                long generation = CraftRequestCoordinator.beginPreview(player, 1L, id("cold_start"));
                assertTrue(CraftRequestQueues.offerWarmUp(new DeferredCraftRequestQueue.Entry<>(
                        pid, true, generation, admitted::add, System.nanoTime() - TimeUnit.SECONDS.toNanos(141))));
                CraftRequestCoordinator.tickWarmUpRequests(server);
                assertTrue(admitted.isEmpty());
                index.when(() -> RecipeIndex.isReady(level)).thenReturn(true);
                CraftRequestCoordinator.tickWarmUpRequests(server);
                CraftRequestCoordinator.tickWarmUpRequests(server);
                assertEquals(List.of(player), admitted);
            } finally { CraftRequestCoordinator.onPlayerLogout(pid); }
        }

        @Test void timedOutPreviewDropsLateResultsAndReleasesOnlyItsQueueEntries() {
            ServerPlayer p = mock(ServerPlayer.class); UUID pid = UUID.randomUUID();
            when(p.getUUID()).thenReturn(pid); when(p.hasDisconnected()).thenReturn(true);
            MinecraftServer srv = mock(MinecraftServer.class); PlayerList pl = mock(PlayerList.class);
            when(srv.getPlayerList()).thenReturn(pl); when(pl.getPlayer(pid)).thenReturn(p); when(srv.overworld()).thenReturn(mock(ServerLevel.class));
            ResourceLocation rid = id("timed_out_plan"); var reqs = CraftPlanningRuntime.planRequests(); var tq = CraftPlanningRuntime.typedPreviewRequests();
            var adm = new ArrayList<Long>(); Consumer<ServerPlayer> act = i -> fail("超时的目录队列项不应运行");
            long old = CraftRequestCoordinator.beginPreview(p, 1L, rid), cur = CraftRequestCoordinator.beginPreview(p, 2L, rid);
            var late = CraftPlanResultDispatcher.networkSink(p, 1L, old);
            try (var r = mockStatic(RecipeIndex.class); var pub = mockStatic(PlanResponsePublisher.class)) {
                assertTrue(CraftRequestQueues.offerWarmUp(new DeferredCraftRequestQueue.Entry<>(pid, true, old, act, System.nanoTime() - TimeUnit.MINUTES.toNanos(3))));
                var ret = new DeferredCraftRequestQueue.Entry<>(pid, true, cur, act); assertTrue(CraftRequestQueues.offerWarmUp(ret));
                enqueueTyped(tq, pid, old, adm); enqueueTyped(tq, pid, cur, adm);
                CraftRequestCoordinator.tickWarmUpRequests(srv); late.success(mock(PlanResponse.class), null); late.cancelled(Component.empty());
                pub.verifyNoInteractions(); assertFalse(reqs.isCurrent(pid, old)); assertTrue(reqs.isCurrent(pid, cur));
                assertSame(ret, CraftRequestQueues.pollWarmUp()); assertNull(CraftRequestQueues.pollWarmUp());
                tq.run(2, System.nanoTime(), -1L, req -> true); assertEquals(List.of(cur), adm);
            } finally { CraftRequestCoordinator.onPlayerLogout(pid); }
        }

        @Test void responseIsPublishedOnceAndItsLeaseSurvivesUntilThePreviewIsClosed() {
            ServerPlayer p = mock(ServerPlayer.class); UUID pid = UUID.randomUUID();
            when(p.getUUID()).thenReturn(pid); when(p.hasDisconnected()).thenReturn(true);
            ResourceLocation rid = id("confirmed_preview"); long reqId = 11L, gen = CraftRequestCoordinator.beginPreview(p, reqId, rid);
            var key = new PlanCache.Key(pid, rid, Map.of(), 1, "");
            var snap = PlanningSnapshotFactory.capture(pid, gen, rid, Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "", "", false);
            var plan = mock(PlanResponse.class); when(plan.outcome()).thenReturn(PlanOutcome.READY);
            try (var pub = mockStatic(PlanResponsePublisher.class)) {
                CraftPlanningRuntime.planCache().put(key, plan, snap, System.nanoTime());
                CraftPlanResultDispatcher.networkSink(p, reqId, gen).success(plan, snap);
                CraftPlanResultDispatcher.networkSink(p, reqId, gen).error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.INTERNAL_ERROR));
                pub.verify(() -> PlanResponsePublisher.send(p, plan, reqId, gen, snap.preferences().materialSources()), times(1));
                pub.verifyNoMoreInteractions(); assertFalse(CraftPlanningRuntime.planRequests().isCurrent(pid, gen));
                assertNotNull(CraftPlanningRuntime.planCache().peekForRequest(key, reqId));
                CraftRequestCoordinator.cancelPlanning(p, reqId); assertNull(CraftPlanningRuntime.planCache().peekForRequest(key, reqId));
            } finally { CraftRequestCoordinator.onPlayerLogout(pid); }
        }

        private static void enqueueTyped(TypedPreviewAdmissionQueue q, UUID pid, long gen, List<Long> adm) {
            assertEquals(TypedPreviewAdmissionQueue.OfferResult.QUEUED, q.offer(new TypedPreviewAdmissionQueue.Request(pid, gen, System.nanoTime(), () -> adm.add(gen), () -> {}, i -> {})));
        }
    }

    @Nested class CraftStatusRequestPacketTest extends BootstrapTest {
        @Test void allCraftsRequestRoundTrips() {
            var buf = new FriendlyByteBuf(Unpooled.buffer()); new CraftStatusRequestPacket().encode(buf);
            var d = CraftStatusRequestPacket.decode(buf); assertTrue(d.requestsAll()); assertNull(d.craftId()); assertEquals(0, buf.readableBytes());
        }
        @Test void specificCraftRequestRoundTrips() {
            UUID cid = UUID.randomUUID(); var buf = new FriendlyByteBuf(Unpooled.buffer()); new CraftStatusRequestPacket(cid).encode(buf);
            var d = CraftStatusRequestPacket.decode(buf); assertFalse(d.requestsAll()); assertEquals(cid, d.craftId()); assertEquals(0, buf.readableBytes());
        }
        @Test void rejectedRequestsDoNotExtendCooldownAndLogoutResetsIt() {
            UUID p = UUID.randomUUID();
            try {
                assertTrue(CraftStatusRequestPacket.tryAcceptRequest(p, 1000)); assertFalse(CraftStatusRequestPacket.tryAcceptRequest(p, 1499));
                assertTrue(CraftStatusRequestPacket.tryAcceptRequest(p, 1500)); CraftStatusRequestPacket.onPlayerLogout(p);
                assertTrue(CraftStatusRequestPacket.tryAcceptRequest(p, 1501));
            } finally { CraftStatusRequestPacket.onPlayerLogout(p); }
        }
    }

    @Nested class CraftStorageSelectionServiceTest extends BootstrapTest {
        private static ServerPlayer player() { ServerPlayer p = mock(ServerPlayer.class); when(p.getGameProfile()).thenReturn(new GameProfile(UUID.randomUUID(), "selection-test")); return p; }
        @Test void currentEndpointIsSharedByPreviewAndExecutionSelection() {
            ServerPlayer p = player(); StorageSession s = mock(StorageSession.class); CraftStorageEndpoint ep = new SessionCraftStorageEndpoint(s);
            when(s.reference()).thenReturn(new StorageReference(new StorageBackendId("beyonddimensions"), "current"));
            try (var r = mockStatic(StorageRestockSupport.class)) {
                r.when(() -> StorageRestockSupport.resolve(p)).thenReturn(Optional.of(ep));
                var sel = CraftStorageSelectionService.select(p, null, null, null, null);
                assertSame(ep, sel.endpoint()); assertSame(ep.session().reference(), sel.reference());
            }
        }
        @Test void unavailableExplicitReferenceDoesNotFallBackToAnotherNetwork() {
            ServerPlayer p = player(); var req = new StorageReference(new StorageBackendId("refinedstorage"), "v1|missing");
            try (var eps = mockStatic(CraftStorageEndpoints.class)) {
                eps.when(() -> CraftStorageEndpoints.resolve(req, p)).thenReturn(Optional.empty());
                var sel = CraftStorageSelectionService.select(p, null, null, null, req);
                assertTrue(sel.failed()); assertSame(req, sel.reference());
            }
        }
    }

    @Nested class DeferredCraftRequestQueueTest {
        @Test void loadingRequestsExpireWithoutExecutingAndCanBeRetried() {
            var q = new DeferredCraftRequestQueue<Runnable>(2); UUID p = UUID.randomUUID();
            Runnable no = () -> { throw new AssertionError("到期请求不应执行"); };
            q.offer(new DeferredCraftRequestQueue.Entry<>(p, true, 1L, no, 100L)); q.offer(new DeferredCraftRequestQueue.Entry<>(p, false, 0L, no, 110L));
            long executionDeadline = 110L + TimeUnit.SECONDS.toNanos(30);
            assertNull(q.pollExpired(executionDeadline - 1));
            assertFalse(q.pollExpired(executionDeadline).preview());
            assertNull(q.pollExpired(100L + TimeUnit.SECONDS.toNanos(73)));
            long previewDeadline = 100L + TimeUnit.MINUTES.toNanos(3);
            assertNull(q.pollExpired(previewDeadline - 1));
            assertTrue(q.pollExpired(previewDeadline).preview());
            assertNull(q.poll());
            assertTrue(q.offer(new DeferredCraftRequestQueue.Entry<>(p, false, 0L, no, previewDeadline + 1)));
            assertEquals(1, q.size());
        }
        @Test void separatePreviewsDoNotReplaceEachOther() {
            var q = new DeferredCraftRequestQueue<String>(3); UUID p = UUID.randomUUID();
            assertTrue(q.offer(new DeferredCraftRequestQueue.Entry<>(p, true, 1L, "old")));
            assertTrue(q.offer(new DeferredCraftRequestQueue.Entry<>(p, false, 0L, "execute")));
            assertTrue(q.offer(new DeferredCraftRequestQueue.Entry<>(p, true, 2L, "new")));
            assertEquals("old", q.poll().payload()); assertEquals("execute", q.poll().payload()); assertEquals("new", q.poll().payload()); assertNull(q.poll());
        }
        @Test void capacityRejectsAdditionalExecutionButAllowsPreviewReplacement() {
            var q = new DeferredCraftRequestQueue<String>(2); UUID f = UUID.randomUUID();
            assertTrue(q.offer(new DeferredCraftRequestQueue.Entry<>(f, true, 1L, "old")));
            assertTrue(q.offer(new DeferredCraftRequestQueue.Entry<>(UUID.randomUUID(), false, 0L, "run")));
            assertFalse(q.offer(new DeferredCraftRequestQueue.Entry<>(UUID.randomUUID(), false, 0L, "full")));
            assertFalse(q.offer(new DeferredCraftRequestQueue.Entry<>(f, true, 2L, "new task")));
            assertTrue(q.offer(new DeferredCraftRequestQueue.Entry<>(f, true, 1L, "new"))); assertEquals(2, q.size());
        }
        @Test void logoutRemovesOnlyThatPlayersRequests() {
            var q = new DeferredCraftRequestQueue<String>(3); UUID leave = UUID.randomUUID(), stay = UUID.randomUUID();
            q.offer(new DeferredCraftRequestQueue.Entry<>(leave, false, 0L, "leave")); q.offer(new DeferredCraftRequestQueue.Entry<>(stay, false, 0L, "stay"));
            q.removePlayer(leave); assertEquals("stay", q.poll().payload()); assertNull(q.poll());
        }
    }
}
