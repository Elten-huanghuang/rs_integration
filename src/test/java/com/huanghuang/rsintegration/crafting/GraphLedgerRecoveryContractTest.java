package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.CraftNodeRuntime;
import com.huanghuang.rsintegration.crafting.runtime.GlobalMaterialCoordinator;
import com.huanghuang.rsintegration.crafting.runtime.RuntimeMaterialAccount;

import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.DagScheduler;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeAdmissionCoordinator;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 联合验证图资产交接与物理提取退款，存储替身会实际增减库存。 */
class GraphLedgerRecoveryContractTest extends BootstrapTest {
    private static final NodeId PRODUCER = new NodeId(0);
    private static final NodeId CONSUMER = new NodeId(1);
    private static final ResourceLocation RECIPE = new ResourceLocation("test", "consumer");
    private static final Ingredient IRON = Ingredient.of(Items.IRON_INGOT);
    private static final Ingredient GOLD = Ingredient.of(Items.GOLD_INGOT);

    @BeforeAll
    static void initializeRuntime() throws Exception {
        CommentedConfig common = CommentedConfig.inMemory();
        RSIntegrationConfig.COMMON_SPEC.correct(common);
        RSIntegrationConfig.COMMON_SPEC.setConfig(common);
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (MockedStatic<FMLJavaModLoadingContext> loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            Class.forName("com.huanghuang.rsintegration.RSIntegrationMod");
        }
    }

    enum FailurePoint {
        BEFORE_RESERVATION,
        AFTER_RESERVATION,
        AFTER_COMMIT
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void silentTerminationPersistsOnlyTheUndeliveredPortionOfEveryOutput(boolean serverStopping)
            throws Exception {
        var fixture = new Fixture();
        fixture.broker.drainAvailableProducerAssets();
        fixture.stock.clear();
        var server = fixture.player.server;
        var players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        var level = mock(ServerLevel.class);
        when(server.overworld()).thenReturn(level);
        when(level.getSharedSpawnPos()).thenReturn(BlockPos.ZERO);
        when(level.addFreshEntity(any(ItemEntity.class))).thenReturn(true);
        if (serverStopping) {
            when(players.getPlayer(fixture.player.getUUID())).thenReturn(fixture.player);
            doAnswer(call -> {
                ItemStack stack = call.getArgument(1);
                int accepted = "0".equals(stack.getTag().getString("variant")) ? 2 : 0;
                if (accepted > 0) fixture.stock.add(stack.copyWithCount(accepted));
                return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack,
                        stack.copyWithCount(stack.getCount() - accepted));
            }).when(fixture.session).insert(eq(fixture.player), any(), eq(false));
        }
        var outputs = IntStream.range(0, 24).mapToObj(i -> tagged(Integer.toString(i), 3)).toList();
        fixture.chain.virtualInventory().addAll(outputs);
        var recovery = new CraftItemRecovery();
        try (var savedData = mockStatic(CraftItemRecovery.class)) {
            savedData.when(() -> CraftItemRecovery.get(server)).thenReturn(recovery);
            if (serverStopping) fixture.chain.abortForServerStop();
            else fixture.chain.abortOffline("test logout");
            fixture.chain.abortForServerStop();
        }

        assertAmounts(serverStopping ? List.of(tagged("0", 2)) : List.of(), fixture.stock);
        assertAmounts(fixture.stock, fixture.chain.deliveredFinalOutputs());
        var expected = new ArrayList<>(outputs);
        if (serverStopping) expected.set(0, tagged("0", 1));
        assertAmounts(expected, fixture.chain.recoveryFinalOutputs());
        var persisted = recovery.save(new CompoundTag()).getList("pending", Tag.TAG_COMPOUND);
        List<ItemStack> saved = new ArrayList<>();
        for (int i = 0; i < persisted.size(); i++) {
            var entry = persisted.getCompound(i);
            assertEquals(fixture.player.getUUID(), entry.getUUID("owner"));
            saved.add(ItemStack.of(entry.getCompound("stack")).copyWithCount(entry.getInt("amount")));
        }
        assertAmounts(expected, saved);
        verify(level, never()).addFreshEntity(any(ItemEntity.class));
    }

    @Test
    void largeGraphOutputKeepsItsFullQuantityThroughSettlementAndRecovery() throws Exception {
        var fixture = new Fixture();
        fixture.broker.drainAvailableProducerAssets();
        var stack = tagged("bulk", Integer.MAX_VALUE - 3);
        var key = MaterialKey.of(stack);
        var source = new MaterialSource.ProducerOutput(new OutputPortId(PRODUCER, 0));
        fixture.broker.publishActual(source, key, stack);
        fixture.broker.publishActual(source, key, stack.copyWithCount(12));
        var separate = tagged("separate", 5);
        fixture.broker.publishActual(source, MaterialKey.of(separate), separate);

        var recovery = new CraftItemRecovery();
        var server = fixture.player.server;
        when(server.getPlayerList()).thenReturn(mock(PlayerList.class));
        try (var savedData = mockStatic(CraftItemRecovery.class)) {
            savedData.when(() -> CraftItemRecovery.get(server)).thenReturn(recovery);
            fixture.chain.abortOffline("test bulk output recovery");
        }

        var outputs = fixture.chain.recoveryFinalOutputs();
        assertEquals(List.of(Integer.MAX_VALUE, 9), outputs.stream()
                .filter(output -> ItemStack.isSameItemSameTags(stack, output))
                .map(ItemStack::getCount).toList());
        assertEquals(5, outputs.stream().filter(output -> ItemStack.isSameItemSameTags(separate, output))
                .mapToLong(ItemStack::getCount).sum());
        var saved = recovery.save(new CompoundTag()).getList("pending", Tag.TAG_COMPOUND);
        assertEquals((long) Integer.MAX_VALUE + 14, IntStream.range(0, saved.size())
                .mapToLong(index -> saved.getCompound(index).getInt("amount")).sum());
        assertTrue(fixture.broker.drainAvailableProducerAssets().isEmpty());
    }

    @Test
    void unknownFinalDeliveryIsAuditedButOtherSettledOutputStillArrives() throws Exception {
        var fixture = new Fixture();
        when(fixture.player.getName()).thenReturn(Component.literal("tester"));
        fixture.broker.drainAvailableProducerAssets();
        fixture.stock.clear();
        var server = fixture.player.server;
        var players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        when(players.getPlayer(fixture.player.getUUID())).thenReturn(fixture.player);
        doAnswer(call -> {
            ItemStack stack = call.getArgument(1);
            if (stack.getTag().getString("variant").equals("unknown")) {
                fixture.stock.add(stack.copyWithCount(2));
                return StorageOperationResult.indeterminateInsert(stack,
                        StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
            }
            fixture.stock.add(stack.copy());
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
        }).when(fixture.session).insert(eq(fixture.player), any(), eq(false));
        fixture.chain.virtualInventory().addAll(List.of(tagged("unknown", 3), tagged("known", 4)));
        var audit = new MaterialTransferAuditLedger();
        try (var savedData = mockStatic(MaterialTransferAuditLedger.class)) {
            savedData.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(audit);
            Method finish = AsyncCraftChain.class.getDeclaredMethod("finish", ServerPlayer.class);
            finish.setAccessible(true);
            assertEquals(true, finish.invoke(fixture.chain, fixture.player));
            fixture.chain.abortForServerStop();
        }

        assertEquals(AsyncCraftChain.State.ABORTED, fixture.chain.state());
        assertAmounts(List.of(tagged("unknown", 2), tagged("known", 4)), fixture.stock);
        assertAmounts(List.of(tagged("known", 4)), fixture.chain.deliveredFinalOutputs());
        assertTrue(fixture.chain.recoveryFinalOutputs().isEmpty());
        assertEquals(1, audit.pendingAttempts().size());
        assertEquals(3, audit.pendingAttempts().get(0).amount());
        verify(fixture.session, times(2)).insert(eq(fixture.player), any(), eq(false));
    }

    @Test
    void supplementalAdmissionRefundsExtractedStockIfContextChangesDuringTake() throws Exception {
        var fixture = new Fixture();
        when(fixture.player.getInventory()).thenReturn(new Inventory(fixture.player));
        var account = new RuntimeMaterialAccount(fixture.chain.getCraftId(), fixture.player.getUUID(),
                fixture.player.server, fixture.endpoint);
        var valid = new AtomicBoolean(true);
        when(fixture.session.extractExact(eq(fixture.player), any(), anyLong(), eq(false))).thenAnswer(call -> {
            var result = fixture.extract(GOLD, call.getArgument(2));
            valid.set(false);
            return result;
        });
        long before = fixture.stock.stream().mapToLong(ItemStack::getCount).sum();
        assertFalse(account.ensureSupplement(Map.of(fixture.goldKey, 1L), List.of(), Map.of(),
                RegisteredMaterialSources.StockSnapshot.EMPTY, fixture.player, valid::get, null));
        assertEquals(0, account.count(fixture.goldKey));
        assertEquals(before, fixture.stock.stream().mapToLong(ItemStack::getCount).sum());
        verify(fixture.session).extractExact(eq(fixture.player), any(), eq(1L), eq(false));
    }

    @Test
    void taskAccessUsesOnlyAssignedMaterialsAndIndependentAccessOnlyUsesStock() throws Exception {
        var fixture = new Fixture();
        when(fixture.player.getInventory()).thenReturn(new Inventory(fixture.player));
        fixture.stock.clear();
        var account = new RuntimeMaterialAccount(fixture.chain.getCraftId(), fixture.player.getUUID(),
                fixture.player.server, fixture.endpoint);
        try (var bindings = mockStatic(CraftEndpointSelection.class);
             var updates = mockStatic(PlayerUtils.class, CALLS_REAL_METHODS);
             var node = account.access.newLedger();
             var independent = ExtractionLedger.external()) {
            bindings.when(() -> CraftEndpointSelection.resolveEndpointCandidatesForCraft(
                    fixture.player, Level.OVERWORLD, BlockPos.ZERO)).thenReturn(List.of(fixture.endpoint));
            node.setStorageEndpoint(fixture.endpoint);
            fixture.stock.add(gold(1));
            assertTrue(MaterialAccess.ensureMaterialAvailable(fixture.player,
                    Level.OVERWORLD, BlockPos.ZERO, GOLD, 1, node).isEmpty());
            assertEquals(1, fixture.stock.get(0).getCount(), "发料调用栈不从公共库存重新取料");
            fixture.stock.clear();
            assertTrue(MaterialAccess.ensureMaterialAvailable(fixture.player,
                    Level.OVERWORLD, BlockPos.ZERO, GOLD, 1, independent).isEmpty());
            assertTrue(MaterialAccess.ensureMaterialAvailable(fixture.player,
                    Level.OVERWORLD, BlockPos.ZERO, GOLD, 1, null).isEmpty());
            assertTrue(fixture.stock.isEmpty(), "缺料不会在发料栈内启动备料");

            fixture.stock.add(gold(1));
            try (var afterRestock = ExtractionLedger.external()) {
                assertEquals(1, MaterialAccess.ensureMaterialAvailable(fixture.player,
                        Level.OVERWORLD, BlockPos.ZERO, GOLD, 1, afterRestock).getCount());
                assertEquals(1, fixture.stock.get(0).getCount(), "私有账本只预留现货");
                afterRestock.rollback(fixture.player);
            }
            updates.when(() -> PlayerUtils.broadcastInventoryChanges(fixture.player)).thenAnswer(call -> null);
            fixture.player.getInventory().items.set(0, gold(1));
            fixture.stock.clear();
            assertEquals(1, MaterialAccess.ensureMaterialAvailable(fixture.player,
                    Level.OVERWORLD, BlockPos.ZERO, GOLD, 1, null).getCount());
            assertTrue(fixture.player.getInventory().items.get(0).isEmpty(), "无账本时直接扣取现货");
        }
    }

    @ParameterizedTest
    @EnumSource(FailurePoint.class)
    void privateDelegateKeepsProducerInputsInTaskAccountUntilFinalRefund(FailurePoint failurePoint) throws Exception {
        Fixture fixture = new Fixture();
        PlayerList players = mock(PlayerList.class);
        when(fixture.player.server.getPlayerList()).thenReturn(players);
        when(players.getPlayer(fixture.player.getUUID())).thenReturn(fixture.player);
        when(fixture.player.getInventory()).thenReturn(new Inventory(fixture.player));
        when(fixture.session.extractExact(eq(fixture.player), any(), anyLong(), eq(false)))
                .thenAnswer(call -> fixture.extract(Ingredient.of(
                        ((StorageItemKey) call.getArgument(1)).displayStack()), call.getArgument(2)));
        GlobalMaterialCoordinator coordinator = new GlobalMaterialCoordinator();
        fixture.chain.enableMaterialAccount(coordinator);
        RuntimeMaterialAccount account = (RuntimeMaterialAccount) field(fixture.chain, "materialAccount");
        assertTrue(account.ensure(Map.of(fixture.goldKey, 2L), List.of(), fixture.player));
        assertTrue(fixture.stock.isEmpty());
        ExtractionLedger privateLedger = account.access.newLedger();
        IBatchDelegate delegate = mock(IBatchDelegate.class);
        when(delegate.machineOperation()).thenReturn(mock(MachineOperation.class));
        MachineOperation machine = delegate.machineOperation();
        when(delegate.machineOperation().start(any())).thenAnswer(call -> {
            assertTrue(fixture.stock.isEmpty(), "图内产物不能短暂进入公共库存供其他任务取走");
            assertEquals(MaterialBroker.ReservationState.SETTLED, fixture.broker.state(fixture.admission.materialToken()));
            if (failurePoint == FailurePoint.BEFORE_RESERVATION) return false;
            assertEquals(5, privateLedger.reserveFromEndpoint(IRON, 5, fixture.endpoint, fixture.player).getCount());
            assertEquals(2, privateLedger.reserveFromEndpoint(GOLD, 2, fixture.endpoint, fixture.player).getCount());
            if (failurePoint == FailurePoint.AFTER_RESERVATION) return false;
            assertTrue(privateLedger.commitToEndpoint(fixture.endpoint, fixture.player));
            return false;
        });
        doAnswer(call -> {
            if (privateLedger.isCommitted()) privateLedger.refundCommittedToEndpoint(fixture.endpoint, fixture.player);
            else privateLedger.rollback(fixture.player);
            return null;
        }).when(machine).recover(isNull(), anyString());
        fixture.dispatchPrivate(delegate, account.access.newLedger());
        fixture.cleanupTwice();
        assertTrue(fixture.stock.isEmpty(), "委托失败的退款也应先回任务账户");
        coordinator.release(fixture.chain.getCraftId());
        assertAmounts(List.of(tagged("first", 2), tagged("second", 3), gold(2)), fixture.stock);
        assertAmounts(List.of(tagged("first", 1)), fixture.broker.drainAvailableProducerAssets());
    }

    @Test
    void missingTaskAccountRejectsDispatchBeforeTouchingMaterials() throws Exception {
        Fixture fixture = new Fixture();
        IBatchDelegate delegate = mock(IBatchDelegate.class);
        fixture.invokeDispatch(delegate, ExtractionLedger.external());
        assertTrue(fixture.runtimes.isEmpty());
        assertEquals(MaterialBroker.ReservationState.RESERVED, fixture.broker.state(fixture.admission.materialToken()));
        assertAmounts(List.of(gold(2)), fixture.stock);
        verifyNoInteractions(delegate);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 5})
    void sharedLedgerAndBrokerRefundOnlyTheirOwnPhysicallyRecoveredFragments(
            int recoveredProducerCount) throws Exception {
        Fixture fixture = new Fixture();
        ExtractionLedger nodeLedger = ExtractionLedger.external();
        assertEquals(2, nodeLedger.reserveFromEndpoint(
                GOLD, 2, fixture.endpoint, fixture.player).getCount());
        assertTrue(nodeLedger.commit(null, fixture.player));
        assertTrue(fixture.stock.isEmpty());
        fixture.admissions.commit(fixture.admission);

        boolean fullyRecovered = recoveredProducerCount == 5;
        List<ItemStack> recovered = new ArrayList<>();
        if (fullyRecovered) recovered.add(tagged("first", 2));
        recovered.add(tagged("second", fullyRecovered ? 3 : 2));
        recovered.add(gold(fullyRecovered ? 2 : 1));
        AbstractBatchDelegate delegate = mock(AbstractBatchDelegate.class);
        when(delegate.machineOperation()).thenReturn(delegate);
        when(delegate.physicalFailureCleanupCompleted()).thenReturn(true);
        when(delegate.failureRecoveredInputs()).thenReturn(recovered);
        OperationExecutionKernel.Session operation = fixture.operationKernel.prepareLogical();
        assertTrue(operation.commit(() -> nodeLedger.commit(null, fixture.player)));
        assertFalse(operation.tryStart(() -> false));
        CraftNodeRuntime runtime = new CraftNodeRuntime(CONSUMER, RECIPE.toString(),
                delegate, nodeLedger, fixture.admission, operation);
        runtime.setChainContext(new ArrayList<>(), fixture.player);
        runtime.markDispatched();
        runtime.markStartFailed("machine rejected start after accepting materials");
        fixture.runtimes.put(CONSUMER, runtime);

        fixture.cleanupTwice();
        nodeLedger.refundCommitted(null, fixture.player);

        assertEquals(ExtractionLedger.State.ROLLED_BACK, nodeLedger.state());
        assertEquals(MaterialBroker.ReservationState.SETTLED,
                fixture.broker.state(fixture.admission.materialToken()));
        assertEquals(0, fixture.broker.available(fixture.initialSource, fixture.goldKey));
        assertEquals(0, fixture.broker.heldBy(CONSUMER));
        assertAmounts(List.of(gold(fullyRecovered ? 2 : 1)), fixture.stock);
        List<ItemStack> producerRefund = fixture.broker.drainAvailableProducerAssets();
        List<ItemStack> expectedProducer = new ArrayList<>();
        expectedProducer.add(tagged("first", fullyRecovered ? 3 : 1));
        expectedProducer.add(tagged("second", fullyRecovered ? 3 : 2));
        assertAmounts(expectedProducer, producerRefund);
        assertTrue(fixture.broker.drainAvailableProducerAssets().isEmpty());
        verify(delegate.machineOperation()).recover(isNull(), anyString());
        verify(fixture.session).insert(eq(fixture.player), any(), eq(false));
    }

    private static final class Fixture {
        final StorageBackendId backend = new StorageBackendId("test");
        final List<ItemStack> stock = new ArrayList<>(List.of(gold(2)));
        final StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
        final CraftStorageEndpoint endpoint = () -> session;
        final ServerPlayer player = mock(ServerPlayer.class);
        final MaterialKey goldKey = MaterialKey.of(gold(1));
        final MaterialSource.InitialPool initialSource = new MaterialSource.InitialPool(goldKey);
        final AsyncCraftChain chain;
        final MaterialBroker broker;
        final NodeAdmissionCoordinator admissions;
        final NodeAdmissionCoordinator.Admission admission;
        final Map<NodeId, CraftNodeRuntime> runtimes;
        final OperationExecutionKernel operationKernel;
        int extractionLimit = Integer.MAX_VALUE;

        @SuppressWarnings("unchecked")
        Fixture() throws Exception {
            MinecraftServer server = mock(MinecraftServer.class);
            Field serverField = ServerPlayer.class.getField("server");
            serverField.setAccessible(true);
            serverField.set(player, server);
            when(player.getUUID()).thenReturn(UUID.randomUUID());
            when(session.reference()).thenReturn(new StorageReference(backend, "joint-recovery"));
            when(session.snapshotItems(player)).thenAnswer(call -> StorageSnapshotResult.success(
                    new StorageSnapshot(backend, stock.stream().filter(stack -> !stack.isEmpty())
                            .map(stack -> new StoredItem(StorageItemKey.fromItemStack(backend, stack),
                                    stack.getCount())).toList())));
            doAnswer(call -> {
                ItemStack stack = call.getArgument(1);
                stock.add(stack.copy());
                return StorageOperationResult.inserted(
                        StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
            }).when(session).insert(eq(player), any(), eq(false));
            when(session.extractMatching(eq(player), any(), anyLong(), eq(false)))
                    .thenAnswer(call -> extract(call.getArgument(1), call.getArgument(2)));

            CraftPlanGraph graph = graph();
            chain = new AsyncCraftChain(player.getUUID(), server, endpoint, graph);
            broker = (MaterialBroker) field(chain, "graphMaterials");
            admissions = (NodeAdmissionCoordinator) field(chain, "graphAdmissions");
            runtimes = (Map<NodeId, CraftNodeRuntime>) field(chain, "nodeRuntimes");
            operationKernel = (OperationExecutionKernel) field(chain, "operationKernel");
            for (OutputDeclaration output : graph.nodes().get(0).outputs()) {
                broker.publishActual(new MaterialSource.ProducerOutput(output.id()),
                        output.material(), output.material().toStack(
                                Math.toIntExact(output.quantity())));
            }
            DagScheduler scheduler = (DagScheduler) field(chain, "graphScheduler");
            scheduler.claim(PRODUCER);
            scheduler.succeed(PRODUCER);
            scheduler.claim(CONSUMER);
            admission = admissions.tryAdmitClaimed(new NodeAdmissionCoordinator.Candidate(CONSUMER,
                    graph.allocations().stream().map(allocation -> new MaterialBroker.Request(
                            allocation.source(), allocation.material(),
                            Math.toIntExact(allocation.quantity()))).toList()));
            assertNotNull(admission);
        }

        private StorageOperationResult extract(Ingredient ingredient, long requested) {
            int remaining = (int) Math.min(requested, extractionLimit);
            List<ItemStack> extracted = new ArrayList<>();
            for (ItemStack stack : stock) {
                if (remaining <= 0) break;
                if (stack.isEmpty() || !ingredient.test(stack)) continue;
                int take = Math.min(remaining, stack.getCount());
                extracted.add(stack.copyWithCount(take));
                stack.shrink(take);
                remaining -= take;
            }
            stock.removeIf(ItemStack::isEmpty);
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, requested, extracted);
        }

        CraftNodeRuntime dispatchPrivate(IBatchDelegate delegate, ExtractionLedger nodeLedger)
                throws Exception {
            invokeDispatch(delegate, nodeLedger);
            CraftNodeRuntime runtime = runtimes.get(CONSUMER);
            assertNotNull(runtime);
            return runtime;
        }

        void invokeDispatch(IBatchDelegate delegate, ExtractionLedger nodeLedger) throws Exception {
            // 通过真实派发入口检查交接顺序，不在测试里复制 materialize/settle。
            Class<?> preparedType = Arrays.stream(AsyncCraftChain.class.getDeclaredClasses())
                    .filter(type -> type.getSimpleName().equals("PreparedGraphNode")).findFirst().orElseThrow();
            Constructor<?> constructor = preparedType.getDeclaredConstructor(
                    ResolutionStep.class, IBatchDelegate.class, List.class,
                    int.class, boolean.class);
            constructor.setAccessible(true);
            Object prepared = constructor.newInstance(new ResolutionStep(
                            RECIPE, ModType.CUSTOM_GUI, new ResourceLocation("test", "machine")),
                    delegate, List.of(new BoundMachine(new ResourceLocation("test", "dimension"),
                            BlockPos.ZERO, ModType.CUSTOM_GUI, null)), 1, false);
            Method dispatch = AsyncCraftChain.class.getDeclaredMethod("dispatchPrivateLedgerGraphNode",
                    NodeId.class, preparedType, IBatchDelegate.class, ServerPlayer.class,
                    NodeAdmissionCoordinator.Admission.class, ExtractionLedger.class);
            dispatch.setAccessible(true);
            dispatch.invoke(chain, CONSUMER, prepared, delegate, player, admission, nodeLedger);
        }

        void cleanupTwice() throws Exception {
            Method cleanup = AsyncCraftChain.class.getDeclaredMethod(
                    "cleanupGraphNodes", ServerPlayer.class, String.class);
            cleanup.setAccessible(true);
            cleanup.invoke(chain, player, "joint recovery test");
            cleanup.invoke(chain, player, "repeated cleanup");
            assertTrue(runtimes.isEmpty());
            assertTrue(((List<?>) field(chain, "virtualInventory")).isEmpty());
        }

        private CraftPlanGraph graph() {
            MaterialKey first = MaterialKey.of(tagged("first", 1));
            MaterialKey second = MaterialKey.of(tagged("second", 1));
            MaterialKey diamond = MaterialKey.of(new ItemStack(Items.DIAMOND));
            OutputPortId firstPort = new OutputPortId(PRODUCER, 0);
            OutputPortId secondPort = new OutputPortId(PRODUCER, 1);
            OutputPortId resultPort = new OutputPortId(CONSUMER, 0);
            InputPortId ironInput = new InputPortId(CONSUMER, 0);
            InputPortId goldInput = new InputPortId(CONSUMER, 1);
            CraftNode producer = new CraftNode(PRODUCER, new ResourceLocation("test", "producer"),
                    ModType.GENERIC.id(), null, 1, List.of(), List.of(), false, null, null, List.of(),
                    List.of(OutputDeclaration.item(firstPort, first, 3, OutputKind.PRIMARY),
                            OutputDeclaration.item(secondPort, second, 3, OutputKind.SECONDARY)));
            CraftNode consumer = new CraftNode(CONSUMER, RECIPE, ModType.CUSTOM_GUI.id(),
                    null, 1, List.of(), List.of(), false, null, null,
                    List.of(new InputDemand(ironInput, IRON, 5, DemandRole.CONSUMED, tagged("first", 1)),
                            new InputDemand(goldInput, GOLD, 2, DemandRole.CONSUMED, gold(1))),
                    List.of(OutputDeclaration.item(resultPort, diamond, 1, OutputKind.PRIMARY)));
            return new CraftPlanGraph(1, List.of(producer, consumer), List.of(
                    new MaterialAllocation(new AllocationId(0), ironInput,
                            new MaterialSource.ProducerOutput(firstPort), first, 2),
                    new MaterialAllocation(new AllocationId(1), ironInput,
                            new MaterialSource.ProducerOutput(secondPort), second, 3),
                    new MaterialAllocation(new AllocationId(2), goldInput, initialSource, goldKey, 2)),
                    List.of(new RootDemand(Ingredient.of(Items.DIAMOND), 1, 0,
                            new ItemStack(Items.DIAMOND), List.of(new RootAllocation(
                            new MaterialSource.ProducerOutput(resultPort), diamond, 1)))),
                    List.of(), List.of(PRODUCER, CONSUMER));
        }
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static ItemStack tagged(String variant, int count) {
        ItemStack stack = new ItemStack(Items.IRON_INGOT, count);
        stack.getOrCreateTag().putString("variant", variant);
        return stack;
    }

    private static ItemStack gold(int count) {
        return new ItemStack(Items.GOLD_INGOT, count);
    }

    private static void assertAmounts(List<ItemStack> expected, List<ItemStack> actual) {
        assertEquals(amounts(expected), amounts(actual));
    }

    private static Map<StackKey, Integer> amounts(List<ItemStack> stacks) {
        Map<StackKey, Integer> amounts = new LinkedHashMap<>();
        for (ItemStack stack : stacks) {
            if (!stack.isEmpty()) amounts.merge(StackKey.of(stack, true),
                    stack.getCount(), Integer::sum);
        }
        return amounts;
    }
}
