package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.graph.InitialMaterialPlan;
import com.huanghuang.rsintegration.crafting.graph.TaskFluidAccess;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.RuntimeMaterialAccount;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.batch.ProductionEvidence;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIIntegrationApi;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.execution.MaterialDisposition;
import com.huanghuang.rsintegration.api.execution.MaterialOutcome;
import com.huanghuang.rsintegration.api.execution.CancelReason;
import com.huanghuang.rsintegration.api.execution.OperationCleanupResult;
import com.huanghuang.rsintegration.api.execution.ReservedMaterialView;
import com.huanghuang.rsintegration.api.execution.RunningOperation;
import com.huanghuang.rsintegration.api.execution.RecipeExecutionIntegration;
import com.huanghuang.rsintegration.api.execution.ExecutionPlan;
import com.huanghuang.rsintegration.api.execution.ReservedMaterial;
import com.huanghuang.rsintegration.api.machine.ConcurrencyCapabilities;
import com.huanghuang.rsintegration.api.machine.FluidPortAccess;
import com.huanghuang.rsintegration.api.machine.InputOutputAccess;
import com.huanghuang.rsintegration.api.machine.MachineDescriptor;
import com.huanghuang.rsintegration.api.machine.MachineExecutionMode;
import com.huanghuang.rsintegration.api.machine.MachineFluidPort;
import com.huanghuang.rsintegration.api.machine.SupportScope;
import com.huanghuang.rsintegration.api.recipe.FluidIngredientView;
import com.huanghuang.rsintegration.api.recipe.FluidRequirement;
import com.huanghuang.rsintegration.api.recipe.InputConsumption;
import com.huanghuang.rsintegration.api.recipe.OutputDeclaration;
import com.huanghuang.rsintegration.api.recipe.OutputAmount;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.api.recipe.RecipeExecutionKind;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.api.recipe.MaterialRequirement;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationBatchDelegate;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.loadbalancer.ParallelCraftGroup;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageFluidKey;
import com.huanghuang.rsintegration.storage.StorageFluidOperationResult;
import com.huanghuang.rsintegration.storage.StorageFluidSnapshot;
import com.huanghuang.rsintegration.storage.StorageFluidSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredFluid;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import net.minecraftforge.registries.RegistryObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskFluidExecutionTest extends BootstrapTest {
    private static final ResourceLocation WATER_INPUT = id("water");
    private ServerPlayer player;
    private MinecraftServer server;
    private StorageSession session;
    private CraftStorageEndpoint endpoint;
    private RuntimeMaterialAccount account;
    private Field registryValue;
    private Object originalToken;
    private ServerLevel level;
    private BlockEntity machine;
    private FluidTank tank;

    @BeforeAll static void configure() { RuntimeMaterialAccountTest.configure(); }

    @BeforeEach void setup() throws Exception {
        registryValue = RegistryObject.class.getDeclaredField("value");
        registryValue.setAccessible(true);
        originalToken = registryValue.get(ModItems.ALCHEMIST_INK_FLUID);
        registryValue.set(ModItems.ALCHEMIST_INK_FLUID, InkFluidTestFixtures.tokenItem());
        player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        session = mock(StorageSession.class);
        when(session.reference()).thenReturn(new StorageReference(new StorageBackendId("test"), "network"));
        endpoint = () -> session;
        server = mock(MinecraftServer.class);
        account = new RuntimeMaterialAccount(UUID.randomUUID(), player.getUUID(), server, endpoint);
        level = mock(ServerLevel.class);
        when(server.overworld()).thenReturn(level);
        machine = mock(BlockEntity.class);
        tank = spy(new FluidTank(Integer.MAX_VALUE));
        when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(machine);
        when(machine.getCapability(eq(ForgeCapabilities.FLUID_HANDLER), isNull()))
                .thenReturn(LazyOptional.of(() -> tank));
        clearInvocations(session);
    }

    @AfterEach void restoreRegistry() throws Exception {
        registryValue.set(ModItems.ALCHEMIST_INK_FLUID, originalToken);
    }

    @Test void snapshotAndExtractionKeepExactNbtAndLongAmounts() {
        FluidStack tagged = water(1);
        CompoundTag tag = new CompoundTag();
        tag.putString("grade", "pure");
        tagged.setTag(tag);
        account.add(FluidTokenItem.token(tagged).copyWithCount(Integer.MAX_VALUE));
        account.add(FluidTokenItem.token(tagged).copyWithCount(500));
        account.add(FluidTokenItem.token(water(900)));
        TaskFluidAccess access = capture();
        StorageFluidKey key = StorageFluidKey.fromStack(access.snapshot().backendId(), tagged);
        long total = (long) Integer.MAX_VALUE + 500;
        assertEquals(total, account.heldFluids().get(TaskFluidKey.of(tagged)));
        assertEquals(total, access.snapshot().countExact(key));
        assertEquals(total, access.extract(key, total, true).transferredAmount());
        assertEquals(0, access.extract(key, total + 1, false).transferredAmount());
        assertEquals(total, access.extract(key, total, false).transferredAmount());
        assertEquals(900, held());
        assertEquals(900L, account.heldFluids().get(TaskFluidKey.of(water(900))));
        verifyNoInteractions(session);
    }

    @Test void nativeAndCompatibilityStockAreOneLotFromPreviewThroughDebitAndRefund() throws Exception {
        var field = ServerPlayer.class.getField("server");
        field.setAccessible(true);
        field.set(player, server);
        when(player.getInventory()).thenReturn(new Inventory(player));
        PlayerList players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        when(players.getPlayer(player.getUUID())).thenReturn(player);
        StorageBackendId backend = session.reference().backendId();
        FluidStack water = water(1);
        var identity = new CompoundTag();
        identity.putString("grade", "spring");
        water.setTag(identity);
        var token = FluidTokenItem.token(water);
        var tokenKey = StorageItemKey.fromItemStack(backend, token);
        var fluidKey = StorageFluidKey.fromStack(backend, water);
        var stored = new AtomicLong(1000L);
        when(session.itemKey(any())).thenAnswer(call -> StorageItemKey.fromItemStack(backend, call.getArgument(0)));
        when(session.supports(StorageCapability.FLUID_STORAGE)).thenReturn(true);
        StorageSnapshotResult compatibility = StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(new StoredItem(tokenKey, 1000L))));
        when(session.snapshotItems(player)).thenReturn(compatibility);
        when(session.snapshotItems(player, Set.of(token.getItem()))).thenReturn(compatibility);
        when(session.snapshotFluids(player)).thenAnswer(call -> StorageFluidSnapshotResult.success(
                new StorageFluidSnapshot(backend, List.of(new StoredFluid(fluidKey, stored.get())))));
        when(session.extractFluidExact(player, fluidKey, 1000L, false)).thenAnswer(call -> {
            stored.addAndGet(-1000L);
            var debit = water.copy();
            debit.setAmount(1000);
            return StorageFluidOperationResult.extracted(StorageOperationMode.PERFORM, 1000L, List.of(debit));
        });
        when(session.insertFluid(eq(player), any(), eq(false))).thenAnswer(call -> {
            FluidStack returned = call.getArgument(1);
            assertTrue(water.isFluidEqual(returned));
            stored.addAndGet(returned.getAmount());
            return StorageFluidOperationResult.inserted(StorageOperationMode.PERFORM, returned, FluidStack.EMPTY);
        });
        try (var mods = mockStatic(ModList.class)) {
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            var stock = MaterialSources.listAllAvailableFresh(player, endpoint);
            assertEquals(Map.of(StackKey.of(token, true), 1000L), stock);
            var resource = ImmutableRecipeGraphProjector.material(token, true);
            var target = ImmutableRecipeGraphProjector.material(new ItemStack(Items.BRICK), true);
            var input = new IngredientRef(List.of(resource), 1000).withSlotBinding(MachineSlotBinding.SINGLE_OPERATION);
            var recipe = new RecipeNode(id("spring_water"), target, 1, List.of(input));
            var graph = new ImmutableRecipeGraph(Map.of(target, List.of(recipe)));
            var frozen = ImmutableRecipeGraphProjector.projectAvailability(stock);
            assertFalse(PureRecipePlanner.resolve(graph, frozen, List.of(new IngredientRef(List.of(target), 2)), 10).feasible());
            var planned = PureRecipePlanner.resolve(graph, frozen, List.of(new IngredientRef(List.of(target), 1)), 10);
            assertTrue(planned.feasible());
            var execution = PurePlanGraphAdapter.toOutputGraph(planned, stock);
            var supplies = InitialMaterialPlan.from(execution);
            assertEquals(Map.of(MaterialKey.of(token), 1000L), supplies.materials());
            stored.set(999L);
            assertEquals(999L, MaterialSources.listAvailableForTypes(player, endpoint, Set.of(token.getItem()))
                    .get(StackKey.of(token, true)));
            assertFalse(account.ensure(supplies.materials(), supplies.reusable(), player));
            verify(session, never()).extractFluidExact(any(), any(), anyLong(), eq(false));
            stored.set(1000L);
            assertTrue(account.ensure(supplies.materials(), supplies.reusable(), player));
            assertEquals(0L, stored.get());
            assertEquals(1000L, held());
            account.close();
            account.close();
            assertEquals(1000L, stored.get());
            verify(session).extractFluidExact(player, fluidKey, 1000L, false);
            verify(session, never()).extractExact(any(), any(), anyLong(), anyBoolean());
        }
    }

    @Test void ordinaryInputUsesOnlyAccountAndRefundsRejectedAmountAcrossScopes() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        tank.setCapacity(400);
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        assertFalse((boolean) invoke(delegate, "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        assertEquals(600, held());
        assertEquals(400, tank.getFluidAmount());
        invoke(delegate, "clearMachineState", new Class<?>[]{BlockEntity.class, ServerPlayer.class}, machine, null);
        assertEquals(1000, held());
        assertEquals(0, tank.getFluidAmount());
        verifyNoInteractions(session);
    }

    @Test void pureFluidRecipeStartsWithEmptySharedItemLayout() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        ExternalIntegrationBatchDelegate delegate = spy(delegate(1000));
        doReturn(true).when(delegate).validateExecutionContext(player);
        assertTrue(delegate.usesTaskFluidInputs());
        assertTrue(delegate.machineOperation().start(OperationStartContext.chainReserved(player, ExtractionLedger.external(),
                MaterialPlan.none(), List.of(), InputBufferPlan.none())));
        assertEquals(1000, tank.getFluidAmount());
        assertEquals(0, held());
        verifyNoInteractions(session);
    }

    @Test void unknownMachineFillFreezesAccountAndNeverRetriesOrSynthesizesRefund() throws Exception {
        account.add(FluidTokenItem.token(water(2000)));
        doAnswer(call -> { tank.setFluid(water(400)); throw new IllegalStateException("after side effect"); })
                .when(tank).fill(any(), eq(FluidAction.EXECUTE));
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        assertFalse((boolean) invoke(delegate, "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        assertFalse((boolean) invoke(delegate, "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        assertTrue(account.uncertain());
        assertEquals(1000, held());
        invoke(delegate, "clearMachineState", new Class<?>[]{BlockEntity.class, ServerPlayer.class}, machine, player);
        assertEquals(400, tank.getFluidAmount());
        verify(tank, times(1)).fill(any(), eq(FluidAction.EXECUTE));
        verifyNoInteractions(session);
    }

    @Test void missingOrUnauthorizedAccountCannotFallBackToNetwork() throws Exception {
        ExternalIntegrationBatchDelegate missing = delegate(1000);
        assertFalse((boolean) invoke(missing, "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        account.add(FluidTokenItem.token(water(1000)));
        ServerPlayer other = mock(ServerPlayer.class);
        when(other.getUUID()).thenReturn(UUID.randomUUID());
        assertFalse((boolean) invoke(delegate(1000), "reserveCustomFluids",
                new Class<?>[]{ServerPlayer.class, List.class}, other, new ArrayList<ReservedMaterial>()));
        assertEquals(1000, held());
        verifyNoInteractions(session);
    }

    @Test void customSplitConsumedAndRecoveredRefundsOnlyExactPartOnce() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        List<ReservedMaterial> reserved = new ArrayList<>();
        assertTrue((boolean) invoke(delegate, "reserveCustomFluids",
                new Class<?>[]{ServerPlayer.class, List.class}, player, reserved));
        assertEquals(0, held());
        List<MaterialDisposition> receipts = List.of(disposition(600, MaterialOutcome.CONSUMED),
                disposition(400, MaterialOutcome.RECOVERED));
        invoke(delegate, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class}, receipts, null);
        invoke(delegate, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class}, receipts, null);
        assertEquals(400, held());
        verifyNoInteractions(session);
    }

    @Test void unknownFragmentsOfSameEntryAreDistinctAndCleanupDoesNotRepeatThem() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        assertTrue((boolean) invoke(delegate, "reserveCustomFluids",
                new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        MaterialTransferAuditLedger ledger = new MaterialTransferAuditLedger();
        try (var ledgers = mockStatic(MaterialTransferAuditLedger.class)) {
            ledgers.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(ledger);
            invoke(delegate, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class}, List.of(
                    disposition(400, MaterialOutcome.UNCERTAIN), disposition(200, MaterialOutcome.CONSUMED),
                    disposition(400, MaterialOutcome.UNCERTAIN)), player);
            invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        }
        assertEquals(2, ledger.pendingAttempts().size());
        assertTrue(ledger.pendingAttempts().stream().allMatch(entry -> entry.amount() == 400L));
        assertEquals(0L, held());
        verifyNoInteractions(session);
    }

    @Test void unknownEntriesAreAllRecordedEvenWhenFirstEntryFreezesAccount() throws Exception {
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        set(delegate, "taskFluids", capture());
        Map<String, List<FluidStack>> fluids = new LinkedHashMap<>();
        fluids.put(WATER_INPUT.toString(), List.of(water(1000)));
        fluids.put("test:lava", List.of(new FluidStack(Fluids.LAVA, 500)));
        set(delegate, "customReservedFluids", fluids);
        MaterialTransferAuditLedger ledger = new MaterialTransferAuditLedger();
        MaterialDisposition lava = new MaterialDisposition(new ReservedMaterial("test:lava",
                IntegrationResourceKey.fluid(new FluidStack(Fluids.LAVA, 1)), 500, InputConsumption.consumed()),
                MaterialOutcome.UNCERTAIN);
        try (var ledgers = mockStatic(MaterialTransferAuditLedger.class)) {
            ledgers.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(ledger);
            invoke(delegate, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class},
                    List.of(disposition(1000, MaterialOutcome.UNCERTAIN), lava), player);
        }
        assertEquals(2, ledger.pendingAttempts().size());
        assertEquals(List.of(1000L, 500L), ledger.pendingAttempts().stream()
                .map(MaterialTransferAuditLedger.Pending::amount).toList());
    }

    @Test void startExceptionHandsReservationToAuditOnlyOnceAcrossCleanup() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        assertTrue((boolean) invoke(delegate, "reserveCustomFluids",
                new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        RecipeExecutionIntegration execution = mock(RecipeExecutionIntegration.class);
        when(execution.start(any(), any())).thenThrow(new IllegalStateException("交付后异常"));
        set(delegate, "executionIntegration", execution);
        set(delegate, "executionPlan", mock(ExecutionPlan.class));
        set(delegate, "operationStartContext", new OperationStartContext(player, ExtractionLedger.external(),
                OperationStartContext.MaterialOwnership.CHAIN_RESERVED, MaterialPlan.none(), List.of(),
                InputBufferPlan.none(), null, UUID.randomUUID(), UUID.randomUUID(), 1));
        MaterialTransferAuditLedger ledger = new MaterialTransferAuditLedger();
        try (var ledgers = mockStatic(MaterialTransferAuditLedger.class)) {
            ledgers.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(ledger);
            invoke(delegate, "startCustomIntegration", new Class<?>[]{ServerPlayer.class}, player);
            invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
            invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        }
        assertEquals(1, ledger.pendingAttempts().size());
        assertEquals(1000L, ledger.pendingAttempts().get(0).amount());
        assertEquals(0L, held());
        verifyNoInteractions(session);
    }

    @Test void customCancelledBeforeStartReturnsToOriginalAccountOnlyOnce() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        assertTrue((boolean) invoke(delegate, "reserveCustomFluids",
                new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, (Object) null);
        invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, (Object) null);
        assertEquals(1000, held());
        verifyNoInteractions(session);
    }

    @Test void unknownCustomTransferDoesNotRefundOriginalReservation() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        assertTrue((boolean) invoke(delegate, "reserveCustomFluids",
                new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        invoke(delegate, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class},
                List.of(disposition(1000, MaterialOutcome.UNCERTAIN)), player);
        invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        assertTrue(account.uncertain());
        assertEquals(0, held());
        verifyNoInteractions(session);
    }

    @Test void taskFluidOutputStaysInGraphAndIsNotPublishedToPublicStorage() throws Exception {
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        set(delegate, "taskFluids", capture());
        CollectedOutput output = new CollectedOutput(IntegrationResourceKey.fluid(water(1)), 700,
                OutputKind.PRIMARY, id("output"));
        assertNull(invoke(delegate, "deliverCustomFluidOutput",
                new Class<?>[]{ServerPlayer.class, CollectedOutput.class}, player, output));
        set(delegate, "customCollectionComplete", true);
        List<?> results = (List<?>) invoke(delegate, "collectCustomResults", new Class<?>[]{ServerPlayer.class}, player);
        assertEquals(700, FluidTokenItem.fluid((ItemStack) results.get(0)).getAmount());
        assertTrue(ProductionEvidence.from(delegate).takeDelivered().isEmpty());
        assertTrue(((List<?>) invoke(delegate, "collectCustomResults", new Class<?>[]{ServerPlayer.class}, player)).isEmpty());
        assertEquals(0, held());
        verifyNoInteractions(session);
    }

    @Test void graphHandoffTransfersOnlyProducerFluidAndCannotRefundItTwice() throws Exception {
        MaterialBroker broker = new MaterialBroker();
        MaterialKey fluid = MaterialKey.of(FluidTokenItem.token(water(1)));
        MaterialKey item = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        MaterialSource producer = new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0));
        MaterialSource initial = new MaterialSource.InitialPool(fluid);
        broker.publish(producer, fluid, 700);
        broker.publish(initial, fluid, 300);
        broker.publish(producer, item, 2);
        account.add(FluidTokenItem.token(water(300)));
        var token = broker.reserve(new NodeId(1), List.of(new MaterialBroker.Request(producer, fluid, 700),
                new MaterialBroker.Request(initial, fluid, 300), new MaterialBroker.Request(producer, item, 2)));
        AsyncCraftChain chain = mock(AsyncCraftChain.class, CALLS_REAL_METHODS);
        set(chain, "graphMaterials", broker);
        set(chain, "materialAccount", account);
        set(chain, "virtualInventory", new ArrayList<ItemStack>());
        ParallelCraftGroup group = mock(ParallelCraftGroup.class);
        when(group.getChildCount()).thenReturn(1);
        when(group.getMaterialOperations()).thenReturn(1);
        when(group.usesTaskFluidInputs()).thenReturn(true);
        List<IngredientSpec> specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2));
        when(group.materialPlan()).thenReturn(MaterialPlan.graphSlots(specs));
        assertNotNull(invoke(chain, "reserveCountedOperationMaterials",
                new Class<?>[]{ParallelCraftGroup.class, ServerPlayer.class, ExtractionLedger.class,
                        MaterialBroker.ReservationToken.class}, group, player, ExtractionLedger.external(), token));
        assertEquals(0, broker.available(producer, fluid), "物品预留完成后不能释放图内流体");
        assertEquals(3, broker.checkout(token).fragments().size());
        broker.commit(token);
        TaskFluidAccess.admitNode(account, broker.transferCommitted(token, FluidTokenItem::isToken), List.of());
        TaskFluidAccess.admitNode(account, broker.transferCommitted(token, FluidTokenItem::isToken), List.of());
        assertEquals(1000, held());
        broker.refund(token);
        assertEquals(0, broker.available(producer, fluid));
        assertEquals(0, broker.available(initial, fluid));
        assertEquals(2, broker.available(producer, item));
        verifyNoInteractions(session);
    }

    @Test void frozenNodeCannotBorrowAnotherNodesFluidVariantOrQuantity() {
        var own = water(1000);
        var other = water(1000);
        other.setTag(new CompoundTag());
        other.getTag().putString("grade", "reserved_for_other_node");
        account.addFluid(own);
        account.addFluid(other);
        var token = FluidTokenItem.token(own);
        var key = MaterialKey.of(token);
        var nodeId = new NodeId(1);
        var input = new InputDemand(new InputPortId(nodeId, 0), Ingredient.of(token), 600,
                com.huanghuang.rsintegration.crafting.consumption.InputConsumption.consumed(),
                token, MachineSlotBinding.SINGLE_OPERATION);
        var initial = new MaterialSource.InitialPool(key);
        var scope = TaskFluidAccess.admitNode(account, new MaterialBroker.Checkout(
                List.of(new MaterialBroker.Fragment(initial, key, token.copyWithCount(600)))), List.of(input));
        var storageKey = scope.portKey(0);
        assertNotNull(storageKey);
        assertEquals(600L, scope.snapshot().countExact(storageKey));
        assertEquals(0L, scope.extract(StorageFluidKey.fromStack(storageKey.backendId(), other), 1, false).transferredAmount());
        assertEquals(0L, scope.extract(storageKey, 601, false).transferredAmount());
        var fragment = scope.extract(storageKey, 600, false);
        assertEquals(600, fragment.transferredAmount());
        assertEquals(1400L, held());
        scope.refund(fragment.transferredFluids());
        assertThrows(IllegalStateException.class, () -> scope.refund(fragment.transferredFluids()));
        assertEquals(2000L, held());
    }

    @Test void ordinaryFluidOutputIsCollectedAsAnOwnedToken() throws Exception {
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        set(delegate, "taskFluids", capture());
        RecipeView view = mock(RecipeView.class);
        OutputDeclaration output = mock(OutputDeclaration.class);
        when(output.resource()).thenReturn(IntegrationResourceKey.fluid(water(1)));
        when(output.amount()).thenReturn(new OutputAmount(700, 700));
        when(output.guaranteedMinimum()).thenReturn(700L);
        when(output.outputGroup()).thenReturn("out");
        when(view.outputs()).thenReturn(List.of(output));
        set(delegate, "recipeView", view);
        set(delegate, "descriptor", new MachineDescriptor(id("machine"), 1, Set.of(id("process")), List.of(),
                List.of(new MachineFluidPort("output", 0, null, InputOutputAccess.OUTPUT,
                        FluidPortAccess.FLUID_HANDLER, null, "out", 1000)), List.of(),
                MachineExecutionMode.TICKED_AND_BUSY, false, ConcurrencyCapabilities.machineSlot(),
                new SupportScope(List.of(), List.of(), false), false));
        tank.setFluid(water(700));
        List<ItemStack> results = delegate.outputSource().collectFinal(player).stacks();
        assertEquals(1, results.size());
        assertEquals(700, FluidTokenItem.fluid(results.get(0)).getAmount());
        assertEquals(0, tank.getFluidAmount());
        assertTrue(ProductionEvidence.from(delegate).takeDelivered().isEmpty());
        assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty());
        verifyNoInteractions(session);
    }

    @Test void failedOperationReturnsAlreadyCollectedFluidOnlyOnce() throws Exception {
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        set(delegate, "taskFluids", capture());
        CollectedOutput output = new CollectedOutput(IntegrationResourceKey.fluid(water(1)), 700,
                OutputKind.PRIMARY, id("output"));
        invoke(delegate, "deliverCustomFluidOutput", new Class<?>[]{ServerPlayer.class, CollectedOutput.class}, player, output);
        invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        assertEquals(700, held());
        verifyNoInteractions(session);
    }

    @Test void sameNetworkTasksCannotUseOrRefundEachOthersFluids() {
        account.add(FluidTokenItem.token(water(1000)));
        TaskFluidAccess first = capture();
        var key = first.snapshot().fluids().get(0).key();
        RuntimeMaterialAccount secondAccount = new RuntimeMaterialAccount(UUID.randomUUID(), player.getUUID(),
                mock(MinecraftServer.class), endpoint);
        secondAccount.add(FluidTokenItem.token(water(500)));
        TaskFluidAccess second = secondAccount.access.fluids(player, endpoint);
        assertEquals(0, second.extract(key, 1000, false).transferredAmount());
        var extracted = first.extract(key, 1000, false);
        assertEquals(1000, extracted.transferredAmount());
        first.refund(extracted.transferredFluids());
        assertEquals(500, second.snapshot().countExact(key));
        assertEquals(1000, first.snapshot().countExact(key));
        verifyNoInteractions(session);
    }

    @Test void startRejectedBeforeBaselineDoesNotDrainExistingMachineFluid() throws Exception {
        ExternalIntegrationBatchDelegate delegate = spy(delegate(1000));
        doReturn(true).when(delegate).validateExecutionContext(player);
        tank.setFluid(water(400));
        account.markTransferUncertain();
        var item = mock(MaterialRequirement.class);
        when(item.entryId()).thenReturn(id("iron"));
        var view = mock(RecipeView.class);
        var fluid = mock(FluidRequirement.class);
        when(view.fluids()).thenReturn(List.of(fluid));
        set(delegate, "recipeView", view);
        when(view.materials()).thenReturn(List.of(item));
        MaterialPlan plan = new MaterialPlan(List.of(new MaterialPlan.Entry(id("iron").toString(),
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1), MaterialPlan.Allocation.GRAPH, 0)));
        assertFalse(delegate.machineOperation().start(OperationStartContext.chainReserved(player, ExtractionLedger.external(),
                plan, List.of(new OperationStartContext.ReservedMaterial(id("iron").toString(),
                        new ItemStack(Items.IRON_INGOT))), null)));
        invoke(delegate, "clearMachineState", new Class<?>[]{BlockEntity.class, ServerPlayer.class}, machine, player);
        assertEquals(400, tank.getFluidAmount());
        assertEquals(0, held());
        assertEquals(1, delegate.failureRecoveredInputs().get(0).getCount());
    }

    @Test void customCancellationUsesVerifiedPartialRecoveryReceipt() throws Exception {
        account.add(FluidTokenItem.token(water(1000)));
        ExternalIntegrationBatchDelegate delegate = delegate(1000);
        List<ReservedMaterial> reserved = new ArrayList<>();
        assertTrue((boolean) invoke(delegate, "reserveCustomFluids",
                new Class<?>[]{ServerPlayer.class, List.class}, player, reserved));
        ReservedMaterialView materials = mock(ReservedMaterialView.class);
        when(materials.materials()).thenReturn(reserved);
        when(materials.find(WATER_INPUT.toString())).thenReturn(Optional.of(reserved.get(0)));
        set(delegate, "customMaterials", materials);
        RunningOperation operation = mock(RunningOperation.class);
        when(operation.onCancel(any(), any())).thenReturn(new OperationCleanupResult(true,
                List.of(disposition(400, MaterialOutcome.RECOVERED), disposition(600, MaterialOutcome.CONSUMED)),
                List.of(), List.of()));
        set(delegate, "runningOperation", operation);
        set(delegate, "operationStartContext", OperationStartContext.chainReserved(player, ExtractionLedger.external(),
                MaterialPlan.none(), List.of(), InputBufferPlan.none()).withOperationIdentity(UUID.randomUUID(), UUID.randomUUID(), 1));
        delegate.prepareCancellation(player, CancelReason.PLAYER_REQUEST);
        invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        invoke(delegate, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        assertEquals(400, held());
        verify(operation, times(1)).onCancel(any(), any());
        verifyNoInteractions(session);
    }

    @Test void publicFluidMatchingSelectsAccountNbtRatherThanNetworkCandidates() throws Exception {
        for (ResourceMatchMode mode : ResourceMatchMode.values()) {
            FluidStack actual = water(1000);
            CompoundTag fullTag = new CompoundTag();
            fullTag.putString("grade", "pure");
            fullTag.putInt("batch", 7);
            actual.setTag(fullTag);
            FluidStack template = actual.copy();
            if (mode == ResourceMatchMode.PARTIAL_IDENTITY) template.getTag().remove("batch");
            if (mode == ResourceMatchMode.ANY_IDENTITY) template.setTag(null);
            account.add(FluidTokenItem.token(actual));
            ExternalIntegrationBatchDelegate delegate = delegate(1000);
            RecipeView view = mock(RecipeView.class);
            when(view.fluids()).thenReturn(List.of(new FluidRequirement(WATER_INPUT,
                    new FluidIngredientView(List.of(IntegrationResourceKey.fluid(template)), mode),
                    1000, InputConsumption.consumed(), "fluid", null, true)));
            set(delegate, "recipeView", view);
            List<ReservedMaterial> reserved = new ArrayList<>();
            assertTrue((boolean) invoke(delegate, "reserveCustomFluids",
                    new Class<?>[]{ServerPlayer.class, List.class}, player, reserved), mode.name());
            assertEquals(fullTag, reserved.get(0).resource().identity());
            assertEquals(0, held());
        }
        verifyNoInteractions(session);
    }

    private ExternalIntegrationBatchDelegate delegate(long amount) throws Exception {
        var constructor = ExternalIntegrationBatchDelegate.class.getDeclaredConstructor(RSIIntegrationApi.class);
        constructor.setAccessible(true);
        ExternalIntegrationBatchDelegate delegate = constructor.newInstance((Object) null);
        delegate.setStorageEndpoint(endpoint);
        delegate.setMaterialAccess(account.access);
        RecipeView view = mock(RecipeView.class);
        when(view.materials()).thenReturn(List.of());
        when(view.outputs()).thenReturn(List.of());
        when(view.fluids()).thenReturn(List.of(new FluidRequirement(WATER_INPUT,
                new FluidIngredientView(List.of(IntegrationResourceKey.fluid(water(1))), ResourceMatchMode.EXACT_IDENTITY),
                amount, InputConsumption.consumed(), "fluid", null, true)));
        set(delegate, "recipeView", view);
        set(delegate, "level", level);
        set(delegate, "machinePos", BlockPos.ZERO);
        set(delegate, "executionKind", RecipeExecutionKind.STANDARD_IO);
        set(delegate, "descriptor", new MachineDescriptor(id("machine"), 1, Set.of(id("process")), List.of(),
                List.of(new MachineFluidPort("input", 0, null, InputOutputAccess.INPUT,
                        FluidPortAccess.FLUID_HANDLER, "fluid", null, Integer.MAX_VALUE)), List.of(),
                MachineExecutionMode.TICKED_AND_BUSY, false, ConcurrencyCapabilities.machineSlot(),
                new SupportScope(List.of(), List.of(), false), false));
        return delegate;
    }

    private TaskFluidAccess capture() {
        return account.access.fluids(player, endpoint);
    }
    private long held() { return account.heldMaterials().values().stream().mapToLong(Long::longValue).sum(); }
    private static FluidStack water(int amount) { return new FluidStack(Fluids.WATER, amount); }
    private static ResourceLocation id(String path) { return new ResourceLocation("test", path); }
    private static MaterialDisposition disposition(long amount, MaterialOutcome outcome) {
        return new MaterialDisposition(new ReservedMaterial(WATER_INPUT.toString(), IntegrationResourceKey.fluid(water(1)),
                amount, InputConsumption.consumed()), outcome);
    }
    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
