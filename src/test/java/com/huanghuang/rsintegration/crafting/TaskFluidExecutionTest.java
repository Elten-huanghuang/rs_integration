package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIIntegrationApi;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.execution.*;
import com.huanghuang.rsintegration.api.machine.*;
import com.huanghuang.rsintegration.api.recipe.*;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.ProductionEvidence;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationBatchDelegate;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.loadbalancer.ParallelCraftGroup;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.RuntimeMaterialAccount;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.*;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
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
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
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
    private Object originalToken;
    private ServerLevel level;
    private BlockEntity machine;
    private FluidTank tank;

    @BeforeAll static void configure() { RsiTestKit.initModConfigs(); }

    @BeforeEach void setup() {
        originalToken = RsiTestKit.getField(ModItems.ALCHEMIST_INK_FLUID, "value");
        RsiTestKit.setField(ModItems.ALCHEMIST_INK_FLUID, "value", InkFluidTestFixtures.tokenItem());
        player = mock(ServerPlayer.class); when(player.getUUID()).thenReturn(UUID.randomUUID());
        session = mock(StorageSession.class);
        when(session.reference()).thenReturn(new StorageReference(new StorageBackendId("test"), "network"));
        endpoint = () -> session; server = mock(MinecraftServer.class);
        account = new RuntimeMaterialAccount(UUID.randomUUID(), player.getUUID(), server, endpoint);
        level = mock(ServerLevel.class); when(server.overworld()).thenReturn(level);
        machine = mock(BlockEntity.class); tank = spy(new FluidTank(Integer.MAX_VALUE));
        when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(machine);
        when(machine.getCapability(eq(ForgeCapabilities.FLUID_HANDLER), isNull())).thenReturn(LazyOptional.of(() -> tank));
        clearInvocations(session);
    }

    @AfterEach void restoreRegistry() { RsiTestKit.setField(ModItems.ALCHEMIST_INK_FLUID, "value", originalToken); }

    private TaskFluidAccess capture() { return account.access.fluids(player, endpoint); }
    private long held() { return account.heldMaterials().values().stream().mapToLong(Long::longValue).sum(); }
    private static FluidStack water(int amt) { return new FluidStack(Fluids.WATER, amt); }
    private static MaterialDisposition disp(long amt, MaterialOutcome out) {
        return new MaterialDisposition(new ReservedMaterial(WATER_INPUT.toString(), IntegrationResourceKey.fluid(water(1)), amt, InputConsumption.consumed()), out);
    }
    private static Object invoke(Object t, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = t.getClass().getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(t, args);
    }

    private ExternalIntegrationBatchDelegate delegate(long amount) throws Exception {
        var ctor = ExternalIntegrationBatchDelegate.class.getDeclaredConstructor(RSIIntegrationApi.class); ctor.setAccessible(true);
        ExternalIntegrationBatchDelegate d = ctor.newInstance((Object) null);
        d.setStorageEndpoint(endpoint); d.setMaterialAccess(account.access);
        RecipeView view = mock(RecipeView.class);
        when(view.materials()).thenReturn(List.of()); when(view.outputs()).thenReturn(List.of());
        when(view.fluids()).thenReturn(List.of(new FluidRequirement(WATER_INPUT, new FluidIngredientView(List.of(IntegrationResourceKey.fluid(water(1))), ResourceMatchMode.EXACT_IDENTITY), amount, InputConsumption.consumed(), "fluid", null, true)));
        RsiTestKit.setField(d, "recipeView", view); RsiTestKit.setField(d, "level", level);
        RsiTestKit.setField(d, "machinePos", BlockPos.ZERO); RsiTestKit.setField(d, "executionKind", RecipeExecutionKind.STANDARD_IO);
        RsiTestKit.setField(d, "descriptor", new MachineDescriptor(id("machine"), 1, Set.of(id("process")), List.of(),
                List.of(new MachineFluidPort("input", 0, null, InputOutputAccess.INPUT, FluidPortAccess.FLUID_HANDLER, "fluid", null, Integer.MAX_VALUE)), List.of(),
                MachineExecutionMode.TICKED_AND_BUSY, false, ConcurrencyCapabilities.machineSlot(), new SupportScope(List.of(), List.of(), false), false));
        return d;
    }

    @Test void snapshotAndExtractionKeepExactNbtAndLongAmounts() {
        FluidStack tagged = water(1); CompoundTag tag = new CompoundTag(); tag.putString("grade", "pure"); tagged.setTag(tag);
        account.add(FluidTokenItem.token(tagged).copyWithCount(Integer.MAX_VALUE));
        account.add(FluidTokenItem.token(tagged).copyWithCount(500)); account.add(FluidTokenItem.token(water(900)));
        TaskFluidAccess acc = capture(); StorageFluidKey key = StorageFluidKey.fromStack(acc.snapshot().backendId(), tagged);
        long total = (long) Integer.MAX_VALUE + 500;
        assertEquals(total, account.heldFluids().get(TaskFluidKey.of(tagged))); assertEquals(total, acc.snapshot().countExact(key));
        assertEquals(total, acc.extract(key, total, true).transferredAmount());
        assertEquals(0, acc.extract(key, total + 1, false).transferredAmount());
        assertEquals(total, acc.extract(key, total, false).transferredAmount());
        assertEquals(900, held()); assertEquals(900L, account.heldFluids().get(TaskFluidKey.of(water(900))));
        verifyNoInteractions(session);
    }

    @Test void nativeAndCompatibilityStockAreOneLotFromPreviewThroughDebitAndRefund() {
        RsiTestKit.setField(player, "server", server); when(player.getInventory()).thenReturn(new Inventory(player));
        PlayerList pl = mock(PlayerList.class); when(server.getPlayerList()).thenReturn(pl); when(pl.getPlayer(player.getUUID())).thenReturn(player);
        StorageBackendId be = session.reference().backendId();
        FluidStack w = water(1); CompoundTag idTag = new CompoundTag(); idTag.putString("grade", "spring"); w.setTag(idTag);
        var tok = FluidTokenItem.token(w); var tk = StorageItemKey.fromItemStack(be, tok); var fk = StorageFluidKey.fromStack(be, w);
        var stored = new AtomicLong(1000L);
        when(session.itemKey(any())).thenAnswer(c -> StorageItemKey.fromItemStack(be, c.getArgument(0)));
        when(session.supports(StorageCapability.FLUID_STORAGE)).thenReturn(true);
        var compat = StorageSnapshotResult.success(new StorageSnapshot(be, List.of(new StoredItem(tk, 1000L))));
        when(session.snapshotItems(player)).thenReturn(compat); when(session.snapshotItems(player, Set.of(tok.getItem()))).thenReturn(compat);
        when(session.snapshotFluids(player)).thenAnswer(c -> StorageFluidSnapshotResult.success(new StorageFluidSnapshot(be, List.of(new StoredFluid(fk, stored.get())))));
        when(session.extractFluidExact(player, fk, 1000L, false)).thenAnswer(c -> {
            stored.addAndGet(-1000L); var d = w.copy(); d.setAmount(1000); return StorageFluidOperationResult.extracted(StorageOperationMode.PERFORM, 1000L, List.of(d));
        });
        when(session.insertFluid(eq(player), any(), eq(false))).thenAnswer(c -> {
            FluidStack ret = c.getArgument(1); assertTrue(w.isFluidEqual(ret)); stored.addAndGet(ret.getAmount());
            return StorageFluidOperationResult.inserted(StorageOperationMode.PERFORM, ret, FluidStack.EMPTY);
        });
        try (var mods = mockStatic(ModList.class)) {
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            var stock = MaterialSources.listAllAvailableFresh(player, endpoint); assertEquals(Map.of(StackKey.of(tok, true), 1000L), stock);
            var res = ImmutableRecipeGraphProjector.material(tok, true); var tgt = ImmutableRecipeGraphProjector.material(new ItemStack(Items.BRICK), true);
            var g = new ImmutableRecipeGraph(Map.of(tgt, List.of(new RecipeNode(id("spring_water"), tgt, 1, List.of(new IngredientRef(List.of(res), 1000).withSlotBinding(MachineSlotBinding.SINGLE_OPERATION))))));
            var fr = ImmutableRecipeGraphProjector.projectAvailability(stock);
            assertFalse(PureRecipePlanner.resolve(g, fr, List.of(new IngredientRef(List.of(tgt), 2)), 10).feasible());
            var p = PureRecipePlanner.resolve(g, fr, List.of(new IngredientRef(List.of(tgt), 1)), 10); assertTrue(p.feasible());
            var sup = InitialMaterialPlan.from(PurePlanGraphAdapter.toOutputGraph(p, stock));
            assertEquals(Map.of(MaterialKey.of(tok), 1000L), sup.materials());
            stored.set(999L); assertEquals(999L, MaterialSources.listAvailableForTypes(player, endpoint, Set.of(tok.getItem())).get(StackKey.of(tok, true)));
            assertFalse(account.ensure(sup.materials(), sup.reusable(), player)); verify(session, never()).extractFluidExact(any(), any(), anyLong(), eq(false));
            stored.set(1000L); assertTrue(account.ensure(sup.materials(), sup.reusable(), player)); assertEquals(0L, stored.get()); assertEquals(1000L, held());
            account.close(); account.close(); assertEquals(1000L, stored.get());
            verify(session).extractFluidExact(player, fk, 1000L, false); verify(session, never()).extractExact(any(), any(), anyLong(), anyBoolean());
        }
    }

    @Test void ordinaryInputUsesOnlyAccountAndRefundsRejectedAmountAcrossScopes() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); tank.setCapacity(400); var d = delegate(1000);
        assertFalse((boolean) invoke(d, "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        assertEquals(600, held()); assertEquals(400, tank.getFluidAmount());
        invoke(d, "clearMachineState", new Class<?>[]{BlockEntity.class, ServerPlayer.class}, machine, null);
        assertEquals(1000, held()); assertEquals(0, tank.getFluidAmount()); verifyNoInteractions(session);
    }

    @Test void pureFluidRecipeStartsWithEmptySharedItemLayout() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); var d = spy(delegate(1000)); doReturn(true).when(d).validateExecutionContext(player);
        assertTrue(d.usesTaskFluidInputs());
        assertTrue(d.machineOperation().start(OperationStartContext.chainReserved(player, ExtractionLedger.external(), MaterialPlan.none(), List.of(), InputBufferPlan.none())));
        assertEquals(1000, tank.getFluidAmount()); assertEquals(0, held()); verifyNoInteractions(session);
    }

    @Test void unknownMachineFillFreezesAccountAndNeverRetriesOrSynthesizesRefund() throws Exception {
        account.add(FluidTokenItem.token(water(2000)));
        doAnswer(c -> { tank.setFluid(water(400)); throw new IllegalStateException("after side effect"); }).when(tank).fill(any(), eq(FluidAction.EXECUTE));
        var d = delegate(1000);
        assertFalse((boolean) invoke(d, "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        assertFalse((boolean) invoke(d, "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        assertTrue(account.uncertain()); assertEquals(1000, held());
        invoke(d, "clearMachineState", new Class<?>[]{BlockEntity.class, ServerPlayer.class}, machine, player);
        assertEquals(400, tank.getFluidAmount()); verify(tank, times(1)).fill(any(), eq(FluidAction.EXECUTE)); verifyNoInteractions(session);
    }

    @Test void missingOrUnauthorizedAccountCannotFallBackToNetwork() throws Exception {
        assertFalse((boolean) invoke(delegate(1000), "insertFluidInputs", new Class<?>[]{ServerPlayer.class}, player));
        account.add(FluidTokenItem.token(water(1000)));
        ServerPlayer other = mock(ServerPlayer.class); when(other.getUUID()).thenReturn(UUID.randomUUID());
        assertFalse((boolean) invoke(delegate(1000), "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, other, new ArrayList<ReservedMaterial>()));
        assertEquals(1000, held()); verifyNoInteractions(session);
    }

    @Test void customSplitConsumedAndRecoveredRefundsOnlyExactPartOnce() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); var d = delegate(1000);
        assertTrue((boolean) invoke(d, "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        assertEquals(0, held());
        var receipts = List.of(disp(600, MaterialOutcome.CONSUMED), disp(400, MaterialOutcome.RECOVERED));
        invoke(d, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class}, receipts, null);
        invoke(d, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class}, receipts, null);
        assertEquals(400, held()); verifyNoInteractions(session);
    }

    @Test void unknownFragmentsOfSameEntryAreDistinctAndCleanupDoesNotRepeatThem() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); var d = delegate(1000);
        assertTrue((boolean) invoke(d, "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        var ledger = new MaterialTransferAuditLedger();
        try (var l = mockStatic(MaterialTransferAuditLedger.class)) {
            l.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(ledger);
            invoke(d, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class},
                    List.of(disp(400, MaterialOutcome.UNCERTAIN), disp(200, MaterialOutcome.CONSUMED), disp(400, MaterialOutcome.UNCERTAIN)), player);
            invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        }
        assertEquals(2, ledger.pendingAttempts().size()); assertTrue(ledger.pendingAttempts().stream().allMatch(e -> e.amount() == 400L));
        assertEquals(0L, held()); verifyNoInteractions(session);
    }

    @Test void unknownEntriesAreAllRecordedEvenWhenFirstEntryFreezesAccount() throws Exception {
        var d = delegate(1000); RsiTestKit.setField(d, "taskFluids", capture());
        Map<String, List<FluidStack>> fl = new LinkedHashMap<>(); fl.put(WATER_INPUT.toString(), List.of(water(1000))); fl.put("test:lava", List.of(new FluidStack(Fluids.LAVA, 500)));
        RsiTestKit.setField(d, "customReservedFluids", fl);
        var ledger = new MaterialTransferAuditLedger();
        var lava = new MaterialDisposition(new ReservedMaterial("test:lava", IntegrationResourceKey.fluid(new FluidStack(Fluids.LAVA, 1)), 500, InputConsumption.consumed()), MaterialOutcome.UNCERTAIN);
        try (var l = mockStatic(MaterialTransferAuditLedger.class)) {
            l.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(ledger);
            invoke(d, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class}, List.of(disp(1000, MaterialOutcome.UNCERTAIN), lava), player);
        }
        assertEquals(2, ledger.pendingAttempts().size());
        assertEquals(List.of(1000L, 500L), ledger.pendingAttempts().stream().map(MaterialTransferAuditLedger.Pending::amount).toList());
    }

    @Test void startExceptionHandsReservationToAuditOnlyOnceAcrossCleanup() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); var d = delegate(1000);
        assertTrue((boolean) invoke(d, "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        RecipeExecutionIntegration exec = mock(RecipeExecutionIntegration.class); when(exec.start(any(), any())).thenThrow(new IllegalStateException("fail"));
        RsiTestKit.setField(d, "executionIntegration", exec); RsiTestKit.setField(d, "executionPlan", mock(ExecutionPlan.class));
        RsiTestKit.setField(d, "operationStartContext", new OperationStartContext(player, ExtractionLedger.external(), OperationStartContext.MaterialOwnership.CHAIN_RESERVED, MaterialPlan.none(), List.of(), InputBufferPlan.none(), null, UUID.randomUUID(), UUID.randomUUID(), 1));
        var ledger = new MaterialTransferAuditLedger();
        try (var l = mockStatic(MaterialTransferAuditLedger.class)) {
            l.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(ledger);
            invoke(d, "startCustomIntegration", new Class<?>[]{ServerPlayer.class}, player);
            invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
            invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        }
        assertEquals(1, ledger.pendingAttempts().size()); assertEquals(1000L, ledger.pendingAttempts().get(0).amount());
        assertEquals(0L, held()); verifyNoInteractions(session);
    }

    @Test void customCancelledBeforeStartReturnsToOriginalAccountOnlyOnce() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); var d = delegate(1000);
        assertTrue((boolean) invoke(d, "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, (Object) null);
        invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, (Object) null);
        assertEquals(1000, held()); verifyNoInteractions(session);
    }

    @Test void unknownCustomTransferDoesNotRefundOriginalReservation() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); var d = delegate(1000);
        assertTrue((boolean) invoke(d, "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, player, new ArrayList<ReservedMaterial>()));
        invoke(d, "settleCustomFluidInputs", new Class<?>[]{List.class, ServerPlayer.class}, List.of(disp(1000, MaterialOutcome.UNCERTAIN)), player);
        invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        assertTrue(account.uncertain()); assertEquals(0, held()); verifyNoInteractions(session);
    }

    @Test void taskFluidOutputStaysInGraphAndIsNotPublishedToPublicStorage() throws Exception {
        var d = delegate(1000); RsiTestKit.setField(d, "taskFluids", capture());
        assertNull(invoke(d, "deliverCustomFluidOutput", new Class<?>[]{ServerPlayer.class, CollectedOutput.class}, player, new CollectedOutput(IntegrationResourceKey.fluid(water(1)), 700, OutputKind.PRIMARY, id("output"))));
        RsiTestKit.setField(d, "customCollectionComplete", true);
        List<?> res = (List<?>) invoke(d, "collectCustomResults", new Class<?>[]{ServerPlayer.class}, player);
        assertEquals(700, FluidTokenItem.fluid((ItemStack) res.get(0)).getAmount());
        assertTrue(ProductionEvidence.from(d).takeDelivered().isEmpty());
        assertTrue(((List<?>) invoke(d, "collectCustomResults", new Class<?>[]{ServerPlayer.class}, player)).isEmpty());
        assertEquals(0, held()); verifyNoInteractions(session);
    }

    @Test void graphHandoffTransfersOnlyProducerFluidAndCannotRefundItTwice() throws Exception {
        var broker = new MaterialBroker(); MaterialKey fl = MaterialKey.of(FluidTokenItem.token(water(1))), it = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        MaterialSource prod = new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0)), init = new MaterialSource.InitialPool(fl);
        broker.publish(prod, fl, 700); broker.publish(init, fl, 300); broker.publish(prod, it, 2); account.add(FluidTokenItem.token(water(300)));
        var tok = broker.reserve(new NodeId(1), List.of(new MaterialBroker.Request(prod, fl, 700), new MaterialBroker.Request(init, fl, 300), new MaterialBroker.Request(prod, it, 2)));
        AsyncCraftChain chain = mock(AsyncCraftChain.class, CALLS_REAL_METHODS);
        RsiTestKit.setField(chain, "graphMaterials", broker); RsiTestKit.setField(chain, "materialAccount", account); RsiTestKit.setField(chain, "virtualInventory", new ArrayList<ItemStack>());
        ParallelCraftGroup grp = mock(ParallelCraftGroup.class);
        when(grp.getChildCount()).thenReturn(1); when(grp.getMaterialOperations()).thenReturn(1); when(grp.usesTaskFluidInputs()).thenReturn(true);
        when(grp.materialBuilder()).thenReturn(new CountedOperationMaterials.Builder(1, 1));
        when(grp.materialPlan()).thenReturn(MaterialPlan.graphSlots(List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2))));
        assertNotNull(invoke(chain, "reserveCountedOperationMaterials", new Class<?>[]{ParallelCraftGroup.class, ServerPlayer.class, ExtractionLedger.class, MaterialBroker.ReservationToken.class}, grp, player, ExtractionLedger.external(), tok));
        assertEquals(0, broker.available(prod, fl)); assertEquals(3, broker.checkout(tok).fragments().size());
        broker.commit(tok);
        TaskFluidAccess.admitNode(account, broker.transferCommitted(tok, FluidTokenItem::isToken), List.of());
        TaskFluidAccess.admitNode(account, broker.transferCommitted(tok, FluidTokenItem::isToken), List.of());
        assertEquals(1000, held()); broker.refund(tok);
        assertEquals(0, broker.available(prod, fl)); assertEquals(0, broker.available(init, fl)); assertEquals(2, broker.available(prod, it));
        verifyNoInteractions(session);
    }

    @Test void frozenNodeCannotBorrowAnotherNodesFluidVariantOrQuantity() {
        var own = water(1000); var other = water(1000); other.setTag(new CompoundTag()); other.getTag().putString("grade", "reserved_for_other_node");
        account.addFluid(own); account.addFluid(other);
        var tok = FluidTokenItem.token(own); var k = MaterialKey.of(tok);
        var in = new InputDemand(new InputPortId(new NodeId(1), 0), Ingredient.of(tok), 600, com.huanghuang.rsintegration.crafting.consumption.InputConsumption.consumed(), tok, MachineSlotBinding.SINGLE_OPERATION);
        var scope = TaskFluidAccess.admitNode(account, new MaterialBroker.Checkout(List.of(new MaterialBroker.Fragment(new MaterialSource.InitialPool(k), k, tok.copyWithCount(600)))), List.of(in));
        var sk = scope.portKey(0); assertNotNull(sk); assertEquals(600L, scope.snapshot().countExact(sk));
        assertEquals(0L, scope.extract(StorageFluidKey.fromStack(sk.backendId(), other), 1, false).transferredAmount());
        assertEquals(0L, scope.extract(sk, 601, false).transferredAmount());
        var frag = scope.extract(sk, 600, false); assertEquals(600, frag.transferredAmount()); assertEquals(1400L, held());
        scope.refund(frag.transferredFluids()); assertThrows(IllegalStateException.class, () -> scope.refund(frag.transferredFluids()));
        assertEquals(2000L, held());
    }

    @Test void ordinaryFluidOutputIsCollectedAsAnOwnedToken() throws Exception {
        var d = delegate(1000); RsiTestKit.setField(d, "taskFluids", capture());
        RecipeView view = mock(RecipeView.class); com.huanghuang.rsintegration.api.recipe.OutputDeclaration out = mock(com.huanghuang.rsintegration.api.recipe.OutputDeclaration.class);
        when(out.resource()).thenReturn(IntegrationResourceKey.fluid(water(1))); when(out.amount()).thenReturn(new OutputAmount(700, 700));
        when(out.guaranteedMinimum()).thenReturn(700L); when(out.outputGroup()).thenReturn("out"); when(view.outputs()).thenReturn(List.of(out));
        RsiTestKit.setField(d, "recipeView", view);
        RsiTestKit.setField(d, "descriptor", new MachineDescriptor(id("machine"), 1, Set.of(id("process")), List.of(),
                List.of(new MachineFluidPort("output", 0, null, InputOutputAccess.OUTPUT, FluidPortAccess.FLUID_HANDLER, null, "out", 1000)), List.of(),
                MachineExecutionMode.TICKED_AND_BUSY, false, ConcurrencyCapabilities.machineSlot(), new SupportScope(List.of(), List.of(), false), false));
        tank.setFluid(water(700)); List<ItemStack> res = d.outputSource().collectFinal(player).stacks();
        assertEquals(1, res.size()); assertEquals(700, FluidTokenItem.fluid(res.get(0)).getAmount()); assertEquals(0, tank.getFluidAmount());
        assertTrue(ProductionEvidence.from(d).takeDelivered().isEmpty()); assertTrue(d.outputSource().collectFinal(player).stacks().isEmpty());
        verifyNoInteractions(session);
    }

    @Test void failedOperationReturnsAlreadyCollectedFluidOnlyOnce() throws Exception {
        var d = delegate(1000); RsiTestKit.setField(d, "taskFluids", capture());
        invoke(d, "deliverCustomFluidOutput", new Class<?>[]{ServerPlayer.class, CollectedOutput.class}, player, new CollectedOutput(IntegrationResourceKey.fluid(water(1)), 700, OutputKind.PRIMARY, id("output")));
        invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        assertEquals(700, held()); verifyNoInteractions(session);
    }

    @Test void sameNetworkTasksCannotUseOrRefundEachOthersFluids() {
        account.add(FluidTokenItem.token(water(1000))); var f = capture(); var key = f.snapshot().fluids().get(0).key();
        var acc2 = new RuntimeMaterialAccount(UUID.randomUUID(), player.getUUID(), mock(MinecraftServer.class), endpoint);
        acc2.add(FluidTokenItem.token(water(500))); var s = acc2.access.fluids(player, endpoint);
        assertEquals(0, s.extract(key, 1000, false).transferredAmount());
        var ext = f.extract(key, 1000, false); assertEquals(1000, ext.transferredAmount()); f.refund(ext.transferredFluids());
        assertEquals(500, s.snapshot().countExact(key)); assertEquals(1000, f.snapshot().countExact(key)); verifyNoInteractions(session);
    }

    @Test void startRejectedBeforeBaselineDoesNotDrainExistingMachineFluid() throws Exception {
        var d = spy(delegate(1000)); doReturn(true).when(d).validateExecutionContext(player);
        tank.setFluid(water(400)); account.markTransferUncertain();
        var item = mock(MaterialRequirement.class); when(item.entryId()).thenReturn(id("iron"));
        var view = mock(RecipeView.class); when(view.fluids()).thenReturn(List.of(mock(FluidRequirement.class))); when(view.materials()).thenReturn(List.of(item));
        RsiTestKit.setField(d, "recipeView", view);
        var plan = new MaterialPlan(List.of(new MaterialPlan.Entry(id("iron").toString(), new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1), MaterialPlan.Allocation.GRAPH, 0)));
        assertFalse(d.machineOperation().start(OperationStartContext.chainReserved(player, ExtractionLedger.external(), plan, List.of(new OperationStartContext.ReservedMaterial(id("iron").toString(), new ItemStack(Items.IRON_INGOT))), null)));
        invoke(d, "clearMachineState", new Class<?>[]{BlockEntity.class, ServerPlayer.class}, machine, player);
        assertEquals(400, tank.getFluidAmount()); assertEquals(0, held()); assertEquals(1, d.failureRecoveredInputs().get(0).getCount());
    }

    @Test void customCancellationUsesVerifiedPartialRecoveryReceipt() throws Exception {
        account.add(FluidTokenItem.token(water(1000))); var d = delegate(1000); List<ReservedMaterial> res = new ArrayList<>();
        assertTrue((boolean) invoke(d, "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, player, res));
        ReservedMaterialView mats = mock(ReservedMaterialView.class); when(mats.materials()).thenReturn(res); when(mats.find(WATER_INPUT.toString())).thenReturn(Optional.of(res.get(0)));
        RsiTestKit.setField(d, "customMaterials", mats);
        RunningOperation op = mock(RunningOperation.class);
        when(op.onCancel(any(), any())).thenReturn(new OperationCleanupResult(true, List.of(disp(400, MaterialOutcome.RECOVERED), disp(600, MaterialOutcome.CONSUMED)), List.of(), List.of()));
        RsiTestKit.setField(d, "runningOperation", op);
        RsiTestKit.setField(d, "operationStartContext", OperationStartContext.chainReserved(player, ExtractionLedger.external(), MaterialPlan.none(), List.of(), InputBufferPlan.none()).withOperationIdentity(UUID.randomUUID(), UUID.randomUUID(), 1));
        d.prepareCancellation(player, CancelReason.PLAYER_REQUEST);
        invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        invoke(d, "clearCustomOperation", new Class<?>[]{ServerPlayer.class}, player);
        assertEquals(400, held()); verify(op, times(1)).onCancel(any(), any()); verifyNoInteractions(session);
    }

    @Test void publicFluidMatchingSelectsAccountNbtRatherThanNetworkCandidates() throws Exception {
        for (ResourceMatchMode mode : ResourceMatchMode.values()) {
            FluidStack act = water(1000); CompoundTag ft = new CompoundTag(); ft.putString("grade", "pure"); ft.putInt("batch", 7); act.setTag(ft);
            FluidStack tpl = act.copy();
            if (mode == ResourceMatchMode.PARTIAL_IDENTITY) tpl.getTag().remove("batch");
            if (mode == ResourceMatchMode.ANY_IDENTITY) tpl.setTag(null);
            account.add(FluidTokenItem.token(act)); var d = delegate(1000);
            RecipeView view = mock(RecipeView.class);
            when(view.fluids()).thenReturn(List.of(new FluidRequirement(WATER_INPUT, new FluidIngredientView(List.of(IntegrationResourceKey.fluid(tpl)), mode), 1000, InputConsumption.consumed(), "fluid", null, true)));
            RsiTestKit.setField(d, "recipeView", view);
            List<ReservedMaterial> res = new ArrayList<>();
            assertTrue((boolean) invoke(d, "reserveCustomFluids", new Class<?>[]{ServerPlayer.class, List.class}, player, res), mode.name());
            assertEquals(ft, res.get(0).resource().identity()); assertEquals(0, held());
        }
        verifyNoInteractions(session);
    }
}
