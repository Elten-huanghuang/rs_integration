package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.api.DefaultRSIIntegrationApi;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RegistrationOptions;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.execution.*;
import com.huanghuang.rsintegration.api.execution.OperationCollection;
import com.huanghuang.rsintegration.api.machine.*;
import com.huanghuang.rsintegration.api.recipe.*;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.*;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageFluidOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ExternalIntegrationBatchDelegateTest extends BootstrapTest {
    private static DefaultRSIIntegrationApi registerApi(RecipeView v, MachineIntegration m) {
        var api = new DefaultRSIIntegrationApi(); api.beginRegistration();
        api.registerRecipe(new StubRecipeIntegration(v), new RegistrationOptions(10, Map.of()));
        api.registerMachine(m, new RegistrationOptions(10, Map.of()));
        api.freezeRegistration(); return api;
    }

    private static Recipe<?> bindRecipe(RsiTestKit.MockEnv env, ResourceLocation rid, BlockPos pos, BlockEntity be) {
        env.withBlockEntity(pos, be); when(env.level().getGameTime()).thenReturn(10L);
        Recipe<?> r = mock(Recipe.class); when(r.getId()).thenReturn(rid);
        doReturn(Optional.of(r)).when(env.recipes()).byKey(rid); return r;
    }

    private static BlockEntity containerEntity(AtomicReference<ItemStack> inSlot, AtomicReference<ItemStack> outSlot) {
        BlockEntity be = mock(BlockEntity.class, withSettings().extraInterfaces(Container.class)); Container c = (Container) be;
        when(c.getItem(anyInt())).thenAnswer(i -> i.<Integer>getArgument(0) == 0 ? inSlot.get().copy() : outSlot.get().copy());
        doAnswer(i -> { if (i.<Integer>getArgument(0) == 0) inSlot.set(((ItemStack) i.getArgument(1)).copy()); else outSlot.set(((ItemStack) i.getArgument(1)).copy()); return null; }).when(c).setItem(anyInt(), any());
        when(c.getMaxStackSize()).thenReturn(64); when(c.getContainerSize()).thenReturn(3); return be;
    }

    private static OperationStartContext customStart(ServerPlayer p, UUID craftId, UUID opId) {
        return new OperationStartContext(p, ExtractionLedger.external(), OperationStartContext.MaterialOwnership.CHAIN_RESERVED, MaterialPlan.none(), List.of(), null, null, craftId, opId, 1);
    }

    private static ReservedMaterial diamondReserved(RecipeView v) {
        var in = v.materials().get(0);
        return new ReservedMaterial(in.entryId().toString(), IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)), 2L, in.consumption());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void standardMachinePublishesPartialCollectionsAndWaitsForMachineCompletion(boolean selectBonus) {
        ResourceLocation rid = id("received_recipe"), pid = id("received_process"); RecipeView base = recipeView(rid, pid);
        var out = new OutputDeclaration(id("output"), "output", IntegrationResourceKey.item(new ItemStack(Items.STICK)), OutputAmount.exactly(8), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null);
        ItemStack bonusStack = new ItemStack(Items.APPLE); bonusStack.getOrCreateTag().putString("source", "independent_port");
        var bonus = new OutputDeclaration(id("bonus"), "output", IntegrationResourceKey.item(bonusStack), OutputAmount.exactly(8), OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
        var view = new RecipeView(rid, pid, base.materials(), List.of(), selectBonus ? List.of(out, bonus) : List.of(out), new RecipeFlags(true, selectBonus, true, false, false, true, true));
        var inv = new ItemStackHandler(3); var machine = new StubMachineIntegration(pid).withInternalItemHandler(inv);
        var state = new AtomicReference<>(new MachineState(true, true, false, 0, 0, null, null, 1, null));
        machine.stateProvider = (ctx, be) -> state.get();
        var env = mockEnv(); var diamonds = new ItemStack(Items.DIAMOND, 2); diamonds.getOrCreateTag().putString("source", "carried_input");
        env.inventory().setItem(0, diamonds);
        Recipe<?> recipe = bindRecipe(env, rid, BlockPos.ZERO, mock(BlockEntity.class));
        var del = new ExternalIntegrationBatchDelegate(registerApi(view, machine));
        assertEquals(IBatchDelegate.PreparationState.READY, del.prepare(env.player(), rid, null, BlockPos.ZERO).state());
        var selected = selectBonus ? bonus : out;
        var targetRef = ExternalRecipeProjection.pureMaterial(selected.resource(), false);
        var node = ExternalRecipeProjection.pureRecipeNodes(recipe, view, ModType.EXTERNAL_INTEGRATION.id(), false).stream().filter(c -> c.output().equals(targetRef)).findFirst().orElseThrow();
        var stock = Map.of(StackKey.of(diamonds, true), 2L);
        var planned = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(targetRef, List.of(node))), ImmutableRecipeGraphProjector.projectAvailability(stock), List.of(new ImmutableRecipeGraph.IngredientRef(List.of(targetRef), 8)), 20);
        assertTrue(planned.feasible(), planned.toString());
        var graph = PurePlanGraphAdapter.toOutputGraph(planned, stock); var alloc = graph.allocations().get(0);
        assertEquals(2L, alloc.quantity()); var expIn = alloc.material().toStack((int) alloc.quantity());
        assertEquals(diamonds.getTag(), expIn.getTag());
        assertEquals(selected.resource(), IntegrationResourceKey.item(graph.rootDemands().get(0).allocations().get(0).material().toStack(1)));
        try (var sess = TaskOutputReception.open(); var ledger = ExtractionLedger.external()) {
            del.bindProduction(sess.writer());
            var res = ledger.reserveExactToEndpoint(expIn, expIn.getCount(), null, env.player(), Level.OVERWORLD, BlockPos.ZERO);
            assertTrue(ItemStack.isSameItemSameTags(expIn, res)); assertTrue(ledger.commitToEndpoint(null, env.player()));
            assertTrue(env.inventory().getItem(0).isEmpty());
            assertTrue(del.machineOperation().start(OperationStartContext.chainReserved(env.player(), ledger, del.materialPlan(),
                    List.of(new OperationStartContext.ReservedMaterial(view.materials().get(0).entryId().toString(), res)), null)));
            assertTrue(ItemStack.isSameItemSameTags(expIn, inv.getStackInSlot(0))); ledger.settleAllCommitted();
            var batch = sess.current(); var tpl = selectBonus ? bonusStack : new ItemStack(Items.STICK);
            state.set(new MachineState(true, true, true, 1, 10, rid, pid, 2, null));
            if (selectBonus) {
                inv.setStackInSlot(1, new ItemStack(Items.STICK, 8)); del.outputSource().transferAvailable(env.level());
                assertEquals(8, sess.drainStacks().get(0).getCount()); assertFalse(batch.complete());
            }
            inv.setStackInSlot(1, tpl.copyWithCount(5));
            assertEquals(MachineOperation.CraftPhase.WORKING, del.machineOperation().observe(env.level()).phase());
            assertEquals(5, inv.getStackInSlot(1).getCount()); assertTrue(sess.drainStacks().isEmpty());
            del.outputSource().transferAvailable(env.level());
            var first = sess.drainStacks(); assertEquals(5, first.stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(ItemStack.isSameItemSameTags(tpl, first.get(0))); assertFalse(batch.complete());
            inv.setStackInSlot(1, tpl.copyWithCount(3)); del.outputSource().transferAvailable(env.level());
            assertEquals(MachineOperation.CraftPhase.WORKING, del.machineOperation().observe(env.level()).phase());
            assertEquals(3, sess.drainStacks().stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(batch.complete()); assertTrue(inv.getStackInSlot(1).isEmpty());
            inv.setStackInSlot(0, ItemStack.EMPTY); state.set(new MachineState(true, true, false, 0, 0, null, null, 3, null));
            assertEquals(MachineOperation.CraftPhase.DONE, del.machineOperation().observe(env.level()).phase());
            assertTrue(del.outputSource().collectFinal(env.player()).stacks().isEmpty()); assertTrue(sess.drainStacks().isEmpty());
        }
    }

    @Test void fluidSampleOwnsOnlyActuallyDrainedFluidAcrossPartialCollections() {
        var tank = new FluidTank(1000); tank.setFluid(new FluidStack(Fluids.WATER, 400));
        var del = fluidDelegate(tank); var base = recipeView(id("fluid_reception"), id("fluid_process"));
        var water = IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1));
        var out = new OutputDeclaration(id("water"), "fluids", water, OutputAmount.exactly(1000), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null);
        setField(del, "recipeView", new RecipeView(base.recipeId(), base.processId(), List.of(), List.of(), List.of(out), base.flags()));
        var desc = mock(MachineDescriptor.class);
        when(desc.fluidPorts()).thenReturn(List.of(new MachineFluidPort("water", 0, Direction.NORTH, InputOutputAccess.OUTPUT, FluidPortAccess.FLUID_HANDLER, null, "fluids", 1000)));
        when(desc.executionMode()).thenReturn(MachineExecutionMode.IMMEDIATE_ON_INSERT);
        setField(del, "executionKind", RecipeExecutionKind.STANDARD_IO); setField(del, "descriptor", desc);
        try (var sess = TaskOutputReception.open()) {
            del.bindProduction(sess.writer());
            var batch = sess.prepare(List.of(new TaskOutputReception.Demand("water", water, 1000, 1000))); batch.activate();
            call(del, "collectReceptionOutputs", mock(ServerPlayer.class));
            assertEquals(0, tank.getFluidAmount()); assertEquals(400, sess.drain().get(0).amount()); assertFalse(batch.complete());
            tank.setFluid(new FluidStack(Fluids.WATER, 600)); call(del, "collectReceptionOutputs", mock(ServerPlayer.class));
            assertEquals(0, tank.getFluidAmount()); assertEquals(600, sess.drain().get(0).amount()); assertTrue(batch.complete());
            assertTrue(ProductionEvidence.from(del).takeDelivered().isEmpty());
            assertTrue(del.outputSource().collectFinal(mock(ServerPlayer.class)).stacks().isEmpty()); assertTrue(sess.drain().isEmpty());
        }
    }

    @Test void selectedWaterTankNeverUsesUntypedDrainAndKeepsNbtOnPartialExtraction() {
        IFluidHandler h = mock(IFluidHandler.class); FluidStack exp = new FluidStack(Fluids.WATER, 1000);
        CompoundTag idt = new CompoundTag(); idt.putString("grade", "pure"); exp.setTag(idt);
        when(h.getTanks()).thenReturn(2); when(h.getFluidInTank(0)).thenReturn(new FluidStack(Fluids.LAVA, 1000)); when(h.getFluidInTank(1)).thenReturn(exp);
        when(h.drain(anyInt(), eq(IFluidHandler.FluidAction.EXECUTE))).thenReturn(new FluidStack(Fluids.LAVA, 500));
        when(h.drain(any(FluidStack.class), eq(IFluidHandler.FluidAction.EXECUTE))).thenAnswer(c -> {
            FluidStack req = c.getArgument(0); assertTrue(req.isFluidEqual(exp)); assertEquals(500, req.getAmount());
            FluidStack d = req.copy(); d.setAmount(300); return d;
        });
        var del = fluidDelegate(h); FluidStack ext = extractFluid(del, exp, 500);
        assertEquals(Fluids.WATER, ext.getFluid()); assertEquals(idt, ext.getTag()); assertEquals(300, ext.getAmount());
        verify(h, never()).drain(anyInt(), any()); assertFalse((boolean) getField(del, "fluidTransferUncertain"));
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3, 4})
    void invalidFluidExtractionReceiptsFreezeWithoutPublishingOrRefunding(int failure) {
        IFluidHandler h = mock(IFluidHandler.class); FluidStack exp = new FluidStack(Fluids.WATER, 1000);
        when(h.getTanks()).thenReturn(2); when(h.getFluidInTank(0)).thenReturn(new FluidStack(Fluids.LAVA, 1000)); when(h.getFluidInTank(1)).thenReturn(exp);
        if (failure == 4) when(h.drain(any(FluidStack.class), any())).thenThrow(new IllegalStateException("抽取后异常"));
        else {
            FluidStack rec = switch (failure) { case 0 -> null; case 1 -> new FluidStack(Fluids.LAVA, 500); case 2 -> new FluidStack(Fluids.WATER, 501); default -> new FluidStack(Fluids.WATER, 500); };
            if (failure == 3) { CompoundTag t = new CompoundTag(); t.putString("grade", "different"); rec.setTag(t); }
            when(h.drain(any(FluidStack.class), any())).thenReturn(rec);
        }
        var del = fluidDelegate(h); assertTrue(extractFluid(del, exp, 500).isEmpty());
        assertTrue((boolean) getField(del, "fluidTransferUncertain"));
        verify(h, never()).fill(any(), any()); verify(h, never()).drain(anyInt(), any());
    }

    @Test void sameIdentityInMultipleTanksDoesNotDrainProtectedBaselineFromAnotherTank() {
        IFluidHandler h = mock(IFluidHandler.class); FluidStack exp = new FluidStack(Fluids.WATER, 1000);
        when(h.getTanks()).thenReturn(2); when(h.getFluidInTank(0)).thenReturn(new FluidStack(Fluids.WATER, 800)); when(h.getFluidInTank(1)).thenReturn(exp);
        var del = fluidDelegate(h); assertTrue(extractFluid(del, exp, 500).isEmpty());
        verify(h, never()).drain(any(FluidStack.class), any()); verify(h, never()).drain(anyInt(), any());
        assertFalse((boolean) getField(del, "fluidTransferUncertain"));
    }

    private static ExternalIntegrationBatchDelegate fluidDelegate(IFluidHandler h) {
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        var lvl = mock(ServerLevel.class); var be = mock(BlockEntity.class);
        when(lvl.hasChunkAt(BlockPos.ZERO)).thenReturn(true); when(lvl.getBlockEntity(BlockPos.ZERO)).thenReturn(be);
        when(be.getCapability(ForgeCapabilities.FLUID_HANDLER, Direction.NORTH)).thenReturn(LazyOptional.of(() -> h));
        setField(del, "level", lvl); setField(del, "machinePos", BlockPos.ZERO); return del;
    }

    private static FluidStack extractFluid(ExternalIntegrationBatchDelegate d, FluidStack exp, int amt) {
        return call(d, "extractFluid", new MachineFluidPort("water", 1, Direction.NORTH, InputOutputAccess.OUTPUT, FluidPortAccess.FLUID_HANDLER, null, "fluids", 1000), exp, amt);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void randomZeroOutputWaitsForAnOperationSignalAndThenCompletes(boolean busySignal) {
        ResourceLocation rid = id("random_zero"), pid = id("random_process"); var inv = new ItemStackHandler(3);
        var machine = new StubMachineIntegration(pid).withInternalItemHandler(inv);
        var state = new AtomicReference<>(new MachineState(true, true, false, 0, 0, null, null, 1L, null));
        if (busySignal) machine.stateProvider = (c, be) -> state.get();
        var env = mockEnv(); bindRecipe(env, rid, BlockPos.ZERO, mock(BlockEntity.class));
        var del = new ExternalIntegrationBatchDelegate(registerApi(randomRecipeView(rid, pid), machine));
        if (!busySignal) {
            machine.executionMode = MachineExecutionMode.OUTPUT_DELTA_ONLY;
            assertEquals(IBatchDelegate.PreparationState.FATAL, del.prepare(env.player(), rid, null, BlockPos.ZERO).state());
            assertTrue(inv.getStackInSlot(0).isEmpty()); machine.executionMode = MachineExecutionMode.IMMEDIATE_ON_INSERT;
        }
        assertEquals(IBatchDelegate.PreparationState.READY, del.prepare(env.player(), rid, null, BlockPos.ZERO).state());
        assertTrue(startWithDiamond(del, env.player()));
        assertEquals(MachineOperation.CraftPhase.WORKING, del.machineOperation().observe(env.level()).phase());
        if (busySignal) {
            state.set(new MachineState(true, true, true, 1, 10, rid, pid, 2L, null));
            assertEquals(MachineOperation.CraftPhase.WORKING, del.machineOperation().observe(env.level()).phase());
            state.set(new MachineState(true, true, false, 0, 0, null, null, 3L, null));
        } else {
            when(env.level().getGameTime()).thenReturn(13L);
            assertEquals(MachineOperation.CraftPhase.WORKING, del.machineOperation().observe(env.level()).phase());
            inv.setStackInSlot(0, ItemStack.EMPTY);
        }
        assertEquals(MachineOperation.CraftPhase.DONE, del.machineOperation().observe(env.level()).phase());
        assertTrue(del.outputSource().collectFinal(env.player()).ports().isEmpty());
        assertTrue(OutputAccounting.assess(del.outputContract(), 1, List.of()).complete());
        del.machineOperation().cleanup(env.player());
    }

    @Test void completedCustomRandomCollectionMayContainNoOutput() {
        var view = randomRecipeView(id("custom_zero"), id("random_process")); var res = diamondReserved(view);
        ServerPlayer p = mock(ServerPlayer.class); RunningOperation op = mock(RunningOperation.class);
        when(op.collect(p)).thenReturn(new OperationCollection(1L, List.of(), List.of(new MaterialDisposition(res, MaterialOutcome.CONSUMED)), true, List.of()));
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        setField(del, "runningOperation", op); setField(del, "customMaterials", new StubReservedMaterials(List.of(res)));
        setField(del, "recipeView", view); setField(del, "executionKind", RecipeExecutionKind.CUSTOM);
        setField(del, "executionPlan", customPlan(view, List.of(), List.of(outputPort(view.outputs().get(0)))));
        setField(del, "operationStartContext", customStart(p, UUID.randomUUID(), UUID.randomUUID()));
        assertNull(call(del, "collectCustomStep")); assertEquals(true, getField(del, "customCollectionComplete"));
        assertTrue(del.outputSource().collectFinal(p).stacks().isEmpty());
    }

    private static RecipeView randomRecipeView(ResourceLocation rid, ResourceLocation pid) {
        var base = recipeView(rid, pid); var p = base.outputs().get(0);
        return new RecipeView(rid, pid, base.materials(), base.fluids(),
                List.of(new OutputDeclaration(p.portId(), p.outputGroup(), p.resource(), p.amount(), p.outputKind(), OutputProbability.probabilistic(0.35, 16, "random"), false, false, null)),
                new RecipeFlags(true, false, false, false, false, false, true));
    }

    @Test void oneShotBatchLimitUsesDeclaredInputAndOutputCapacity() {
        var view = recipeView(id("batch_recipe"), id("batch_process"));
        var desc = new MachineDescriptor(id("machine"), 1L, Set.of(view.processId()), List.of(
                new MachineItemPort("input", 0, null, InputOutputAccess.INPUT, ItemPortAccess.CONTAINER, "ingredients", null, 16),
                new MachineItemPort("output", 1, null, InputOutputAccess.OUTPUT, ItemPortAccess.CONTAINER, null, "output", 16)),
                List.of(), List.of(), MachineExecutionMode.OUTPUT_DELTA_ONLY, false, ConcurrencyCapabilities.machineSlot(), new SupportScope(List.of(), List.of(), false), false);
        assertEquals(8, ExternalIntegrationBatchDelegate.batchOperationLimit(view, desc));
    }

    @Test void preparationSeparatesTransientAndPermanentFailures() {
        var api = new DefaultRSIIntegrationApi(); api.beginRegistration(); api.freezeRegistration();
        var env = mockEnv(); BlockPos pos = new BlockPos(1, 64, 1);
        var del = new ExternalIntegrationBatchDelegate(api);
        assertEquals(IBatchDelegate.PreparationState.RETRY, del.prepare(env.player(), id("missing_recipe"), null, pos).state());
        env.withBlockEntity(pos, mock(BlockEntity.class)); when(env.recipes().byKey(id("missing_recipe"))).thenReturn(Optional.empty());
        assertEquals(IBatchDelegate.PreparationState.FATAL, del.prepare(env.player(), id("missing_recipe"), null, pos).state());
    }

    @Test void publicItemMachineMovesRepeatedReservedInputsAndCollectsRealOutputs() {
        ResourceLocation rid = id("recipe"), pid = id("process"); BlockPos pos = new BlockPos(4, 64, 8);
        var mi = new StubMachineIntegration(pid);
        var inSlot = new AtomicReference<>(ItemStack.EMPTY); var outSlot = new AtomicReference<>(ItemStack.EMPTY);
        var env = mockEnv(); bindRecipe(env, rid, pos, containerEntity(inSlot, outSlot));
        var del = new ExternalIntegrationBatchDelegate(registerApi(recipeViewWithRepeatedInputs(rid, pid), mi));
        var prep = del.prepare(env.player(), rid, null, pos);
        assertEquals(IBatchDelegate.PreparationState.READY, prep.state(), () -> prep.detail() + " / " + prep.userMessage());
        mi.stateProvider = (c, i) -> new MachineState(true, true, true, 1, 10, rid, pid, 1L, null);
        assertEquals(IBatchDelegate.PreparationState.RETRY, del.prepare(env.player(), rid, null, pos).state());
        mi.stateProvider = null;
        var cc = del.concurrencyCapabilities();
        assertEquals(BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED, cc.materials());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT, cc.outputOwnership());
        assertEquals(List.of(new BlockPos(1, 0, 0), new BlockPos(0, 1, 0)), cc.supportOffsets());
        del = spy(del); doReturn(false).when(del).acceptsFixedOutput(); del.prepareGraphBatch(2);
        assertTrue(del.machineOperation().start(OperationStartContext.chainReserved(env.player(), ExtractionLedger.external(),
                del.materialPlan(), List.of(reservedDiamond("input/1"), reservedDiamond("input/0")), null)));
        assertEquals(Items.DIAMOND, inSlot.get().getItem()); assertEquals(4, inSlot.get().getCount());
        mi.revision = 2L; var ch = del.machineOperation().observe(env.level());
        assertEquals(MachineOperation.CraftPhase.FAILED, ch.phase()); assertTrue(ch.detail().contains("MACHINE_DESCRIPTOR_CHANGED"));
        mi.revision = 1L;
        setField(del, "stateProvider", (MachineStateProvider) (c, i) -> new MachineState(true, true, true, 7, 10, rid, pid, 2L, null));
        assertEquals(7L, del.machineOperation().observe(env.level()).completedWork()); assertEquals(70, del.monitorCycleProgress().percent());
        setField(del, "stateProvider", (MachineStateProvider) (c, i) -> new MachineState(true, true, true, 7, 10, rid, pid, 3L, null));
        assertEquals(7L, del.machineOperation().observe(env.level()).completedWork()); setField(del, "stateProvider", null);
        outSlot.set(new ItemStack(Items.STICK, 1));
        assertEquals(MachineOperation.CraftPhase.WORKING, del.machineOperation().observe(env.level()).phase());
        assertFalse(del.monitorCycleProgress().known(), "缺少可靠计时后不能沿用上一轮百分比");
        outSlot.set(new ItemStack(Items.STICK, 2));
        assertEquals(MachineOperation.CraftPhase.DONE, del.machineOperation().observe(env.level()).phase());
        var outs = del.outputSource().collectFinal(env.player()).ports();
        assertEquals(1, outs.size()); assertEquals(id("output").toString(), outs.get(0).portId());
        assertEquals(Items.STICK, outs.get(0).stack().getItem()); assertEquals(2, outs.get(0).stack().getCount());
        assertTrue(outSlot.get().isEmpty()); del.machineOperation().cleanup(env.player());
    }

    @Test void outputOnlyItemHandlerCountsAsCapacityWithoutInsertSupport() {
        ResourceLocation rid = id("output_only_recipe"), pid = id("output_only_process"); BlockPos pos = new BlockPos(6, 64, 9);
        var inSlot = new AtomicReference<>(ItemStack.EMPTY); var outSlot = new AtomicReference<>(ItemStack.EMPTY);
        BlockEntity be = containerEntity(inSlot, outSlot); IItemHandler oh = mock(IItemHandler.class);
        when(oh.getSlots()).thenReturn(9); when(oh.getStackInSlot(1)).thenAnswer(i -> outSlot.get().copy()); when(oh.getSlotLimit(1)).thenReturn(64);
        when(oh.insertItem(anyInt(), any(), anyBoolean())).thenThrow(new AssertionError("只读输出 capability 不应通过 insertItem 探测容量"));
        doReturn(LazyOptional.of(() -> oh)).when(be).getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.DOWN);
        var env = mockEnv(); bindRecipe(env, rid, pos, be);
        var del = new ExternalIntegrationBatchDelegate(registerApi(recipeView(rid, pid), new StubMachineIntegration(pid, true)));
        var prep = del.prepare(env.player(), rid, null, pos);
        assertEquals(IBatchDelegate.PreparationState.READY, prep.state(), () -> prep.detail() + " / " + prep.userMessage());
        assertTrue(startWithDiamond(del, env.player())); del.machineOperation().cleanup(env.player());
    }

    @Test void machineInventoryPortsUseTheIntegrationInternalHandler() {
        ResourceLocation rid = id("internal_inventory_recipe"), pid = id("internal_inventory_process"); BlockPos pos = new BlockPos(7, 64, 10);
        var inv = new ItemStackHandler(3); var env = mockEnv(); bindRecipe(env, rid, pos, mock(BlockEntity.class));
        var del = new ExternalIntegrationBatchDelegate(registerApi(recipeView(rid, pid), new StubMachineIntegration(pid).withInternalItemHandler(inv)));
        var prep = del.prepare(env.player(), rid, null, pos);
        assertEquals(IBatchDelegate.PreparationState.READY, prep.state(), () -> prep.detail() + " / " + prep.userMessage());
        assertTrue(startWithDiamond(del, env.player()));
        assertEquals(Items.DIAMOND, inv.getStackInSlot(0).getItem()); assertEquals(2, inv.getStackInSlot(0).getCount());
        del.machineOperation().cleanup(env.player());
    }

    @Test void customPlanRoutesCannotExceedReservedMaterialsOrChangeOutputs() {
        var v = recipeView(id("custom_recipe"), id("custom_process")); var in = v.materials().get(0); var out = v.outputs().get(0);
        var mats = new StubReservedMaterials(List.of(diamondReserved(v)));
        assertNull(ExternalIntegrationBatchDelegate.validateCustomPlanAgainstRecipe(v, mats, customPlan(v, List.of(new InputRoute(in.entryId().toString(), 0, in.inputGroup(), 2L)), List.of(outputPort(out)))));
        assertTrue(ExternalIntegrationBatchDelegate.validateCustomPlanAgainstRecipe(v, mats, customPlan(v, List.of(new InputRoute(in.entryId().toString(), 0, in.inputGroup(), 3L)), List.of(outputPort(out)))).contains("exceeds"));
        assertTrue(ExternalIntegrationBatchDelegate.validateCustomPlanAgainstRecipe(v, mats, customPlan(v, List.of(), List.of())).contains("output port set"));
    }

    @Test void customFluidRoutesMustStayWithinTheConcreteFluidReservation() {
        var base = recipeView(id("custom_fluid_recipe"), id("custom_fluid_process"));
        var water = IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1));
        var req = new FluidRequirement(id("water_input"), new FluidIngredientView(List.of(water), ResourceMatchMode.EXACT_IDENTITY), 500L, InputConsumption.consumed(), "fluids", 0, true);
        var v = new RecipeView(base.recipeId(), base.processId(), List.of(), List.of(req), base.outputs(), base.flags());
        var mats = new StubReservedMaterials(List.of(new ReservedMaterial(req.entryId().toString(), water, 500L, req.consumption())));
        assertNull(ExternalIntegrationBatchDelegate.validateCustomPlanAgainstRecipe(v, mats, customPlan(v, List.of(), List.of(new FluidRoute(req.entryId().toString(), 0, req.inputGroup(), 400L)), List.of(outputPort(v.outputs().get(0))))));
        assertTrue(ExternalIntegrationBatchDelegate.validateCustomPlanAgainstRecipe(v, mats, customPlan(v, List.of(), List.of(new FluidRoute(req.entryId().toString(), 0, req.inputGroup(), 600L)), List.of(outputPort(v.outputs().get(0))))).contains("fluid route exceeds"));
    }

    @Test void customFluidOutputIsInsertedBeforeItIsReportedDelivered() {
        ServerPlayer p = mock(ServerPlayer.class); var ep = mock(CraftStorageEndpoint.class); var sess = mock(StorageSession.class);
        when(ep.session()).thenReturn(sess); when(sess.supports(StorageCapability.FLUID_STORAGE)).thenReturn(true);
        when(sess.insertFluid(eq(p), any(), anyBoolean())).thenAnswer(i -> StorageFluidOperationResult.inserted((boolean) i.getArgument(2) ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM, i.getArgument(1), FluidStack.EMPTY));
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi()); del.setStorageEndpoint(ep);
        setField(del, "operationStartContext", customStart(p, UUID.randomUUID(), UUID.randomUUID()));
        var out = new CollectedOutput(IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1)), 500L, OutputKind.PRIMARY, id("fluid_output"));
        assertNull(call(del, "deliverCustomFluidOutput", p, out));
        var rep = ProductionEvidence.from(del).takeDelivered();
        assertEquals(1, rep.size()); assertEquals(500L, rep.get(0).amount()); assertEquals(IntegrationResourceKey.ResourceKind.FLUID, rep.get(0).resource().kind());
    }

    @Test void transientObservationFailureResumesTheSameCustomOperation() {
        var v = recipeView(id("resume_recipe"), id("resume_process")); var plan = customPlan(v, List.of(), List.of(outputPort(v.outputs().get(0))));
        var snap = new OperationSnapshot(LifecyclePhase.WORKING, 1L, new CompoundTag());
        var resumed = mock(RunningOperation.class); when(resumed.snapshot()).thenReturn(snap);
        var exec = mock(RecipeExecutionIntegration.class); when(exec.resume(any(OperationContext.class), eq(plan), eq(snap))).thenReturn(ExecutionResult.started(resumed));
        var mi = mock(MachineIntegration.class); when(mi.id()).thenReturn(id("resume_machine"));
        var lvl = mock(ServerLevel.class); when(lvl.getGameTime()).thenReturn(40L);
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        setField(del, "executionIntegration", exec); setField(del, "executionPlan", plan);
        setField(del, "operationStartContext", customStart(mock(ServerPlayer.class), UUID.randomUUID(), plan.operationId()));
        setField(del, "customMaterials", new StubReservedMaterials(List.of())); setField(del, "machineIntegration", mi);
        setField(del, "machinePos", BlockPos.ZERO); setField(del, "customSnapshot", snap);
        assertTrue((Boolean) call(del, "resumeCustomOperation", lvl)); assertEquals(resumed, getField(del, "runningOperation"));
    }

    @Test void customCollectedOutputMustMatchDeclaredIdentityAndMaximum() {
        CompoundTag exp = new CompoundTag(); exp.putInt("level", 2);
        var declRes = new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, BuiltInRegistries.ITEM.getKey(Items.STICK), exp);
        var decl = new OutputDeclaration(id("strict_output"), "output", declRes, new OutputAmount(1L, 1L), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null);
        OutputPort port = outputPort(decl);
        CompoundTag wrong = new CompoundTag(); wrong.putInt("level", 1);
        assertTrue(ExternalIntegrationBatchDelegate.validateCollectedOutputAgainstPort(port, new CollectedOutput(new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, BuiltInRegistries.ITEM.getKey(Items.STICK), wrong), 1L, OutputKind.PRIMARY, decl.portId()), 0L).contains("identity"));
        assertTrue(ExternalIntegrationBatchDelegate.validateCollectedOutputAgainstPort(port, new CollectedOutput(declRes, 2L, OutputKind.PRIMARY, decl.portId()), 0L).contains("maximum"));
    }

    @Test void customMaterialDispositionMustPreserveResourceAndReservationLimit() {
        var res = new ReservedMaterial("input", IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)), 2L, InputConsumption.consumed());
        assertTrue(ExternalIntegrationBatchDelegate.validateMaterialDispositionAgainstReservation(res, new MaterialDisposition(new ReservedMaterial("input", IntegrationResourceKey.item(new ItemStack(Items.STICK, 2)), 2L, InputConsumption.consumed()), MaterialOutcome.RECOVERED), 0L).contains("identity"));
        assertTrue(ExternalIntegrationBatchDelegate.validateMaterialDispositionAgainstReservation(res, new MaterialDisposition(new ReservedMaterial("input", res.resource(), 3L, res.consumption()), MaterialOutcome.RECOVERED), 0L).contains("exceeds"));
    }

    @Test void uncertainCustomCleanupDoesNotBecomeRefundable() {
        var del = runCustomCleanup("cleanup", false, MaterialOutcome.UNCERTAIN);
        assertNull(del.failureRecoveredInputs()); assertEquals(false, del.physicalFailureCleanupCompleted());
    }

    @Test
    void customCollectionRejectsOutputOverflowWithoutChangingTotals() {
        var view = recipeView(id("overflow_recipe"), id("overflow_process"));
        var output = view.outputs().get(0);
        var port = new OutputPort(output.portId(), output.outputGroup(), output.resource(),
                new OutputAmount(0L, Long.MAX_VALUE), output.outputKind(), output.probability(),
                false, false, null);
        var plan = customPlan(view, List.of(), List.of(port));
        var materials = new StubReservedMaterials(List.of());
        Map<ResourceLocation, Long> outputTotals = new LinkedHashMap<>();
        Map<String, Long> materialTotals = new LinkedHashMap<>();
        var maximum = new CollectedOutput(port.resource(), Long.MAX_VALUE, port.outputKind(), port.portId());
        assertNull(ExternalIntegrationBatchDelegate.applyCollectionStep(plan, materials,
                new OperationCollection(1L, List.of(maximum), List.of(), false, List.of()),
                outputTotals, materialTotals, List.of(), new ArrayList<>(), new ArrayList<>()));
        assertEquals(Map.of(port.portId(), Long.MAX_VALUE), outputTotals);

        var excess = new CollectedOutput(port.resource(), 1L, port.outputKind(), port.portId());
        String failure = ExternalIntegrationBatchDelegate.applyCollectionStep(plan, materials,
                new OperationCollection(2L, List.of(excess), List.of(), false, List.of()),
                outputTotals, materialTotals, List.of(), new ArrayList<>(), new ArrayList<>());
        assertEquals("custom output total overflowed: " + port.portId(), failure);
        assertEquals(Map.of(port.portId(), Long.MAX_VALUE), outputTotals);
        assertTrue(materialTotals.isEmpty());
    }

    @Test
    void customCollectionRejectsMaterialOverflowWithoutCommittingPartialOutputs() {
        var view = recipeView(id("material_overflow_recipe"), id("material_overflow_process"));
        var output = view.outputs().get(0);
        var plan = customPlan(view, List.of(), List.of(outputPort(output)));
        var reserved = new ReservedMaterial("input", IntegrationResourceKey.item(new ItemStack(Items.DIAMOND)),
                Long.MAX_VALUE, InputConsumption.consumed());
        var materials = new StubReservedMaterials(List.of(reserved));
        Map<ResourceLocation, Long> outputTotals = new LinkedHashMap<>();
        Map<String, Long> materialTotals = new LinkedHashMap<>();
        assertNull(ExternalIntegrationBatchDelegate.applyCollectionStep(plan, materials,
                new OperationCollection(1L, List.of(),
                        List.of(new MaterialDisposition(reserved, MaterialOutcome.CONSUMED)), false, List.of()),
                outputTotals, materialTotals, List.of(), new ArrayList<>(), new ArrayList<>()));
        assertEquals(Map.of(reserved.entryId(), Long.MAX_VALUE), materialTotals);

        var excess = new ReservedMaterial(reserved.entryId(), reserved.resource(), 1L, reserved.consumption());
        String failure = ExternalIntegrationBatchDelegate.applyCollectionStep(plan, materials,
                new OperationCollection(2L,
                        List.of(new CollectedOutput(output.resource(), 1L, output.outputKind(), output.portId())),
                        List.of(new MaterialDisposition(excess, MaterialOutcome.CONSUMED)), false, List.of()),
                outputTotals, materialTotals, List.of(), new ArrayList<>(), new ArrayList<>());
        assertEquals("custom material disposition overflowed: " + reserved.entryId(), failure);
        assertEquals(Map.of(reserved.entryId(), Long.MAX_VALUE), materialTotals);
        assertTrue(outputTotals.isEmpty(), "材料校验失败时不提交本步产物累计");
    }

    @Test
    void customCleanupRejectsMaterialOverflowAndAcceptsExactMaximum() {
        var reserved = new ReservedMaterial("cleanup_input", IntegrationResourceKey.item(new ItemStack(Items.DIAMOND)),
                Long.MAX_VALUE, InputConsumption.consumed());
        var materials = new StubReservedMaterials(List.of(reserved));
        var one = new ReservedMaterial(reserved.entryId(), reserved.resource(), 1L, reserved.consumption());
        var almostAll = new ReservedMaterial(reserved.entryId(), reserved.resource(),
                Long.MAX_VALUE - 1L, reserved.consumption());
        assertNull(ExternalIntegrationBatchDelegate.validateCustomCleanup(new OperationCleanupResult(true,
                List.of(new MaterialDisposition(almostAll, MaterialOutcome.RECOVERED),
                        new MaterialDisposition(one, MaterialOutcome.CONSUMED)), List.of(), List.of()), materials));
        String failure = ExternalIntegrationBatchDelegate.validateCustomCleanup(new OperationCleanupResult(true,
                List.of(new MaterialDisposition(reserved, MaterialOutcome.RECOVERED),
                        new MaterialDisposition(one, MaterialOutcome.CONSUMED)), List.of(), List.of()), materials);
        assertEquals("custom material disposition overflowed: " + reserved.entryId(), failure);
    }

    @Test void completeCustomCleanupRecordsOnlyValidatedRecoveredMaterials() {
        var rec = runCustomCleanup("complete_cleanup", true, MaterialOutcome.RECOVERED).failureRecoveredInputs();
        assertEquals(1, rec.size()); assertEquals(Items.DIAMOND, rec.get(0).getItem()); assertEquals(2, rec.get(0).getCount());
    }

    private static ExternalIntegrationBatchDelegate runCustomCleanup(String prefix, boolean complete, MaterialOutcome outcome) {
        var res = diamondReserved(recipeView(id(prefix + "_recipe"), id(prefix + "_process")));
        var op = mock(RunningOperation.class); when(op.onFailure(any(), any())).thenReturn(new OperationCleanupResult(complete, List.of(new MaterialDisposition(res, outcome)), List.of(), List.of()));
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        setField(del, "runningOperation", op); setField(del, "customMaterials", new StubReservedMaterials(List.of(res)));
        setField(del, "operationStartContext", customStart(mock(ServerPlayer.class), UUID.randomUUID(), UUID.randomUUID()));
        call(del, "clearCustomOperation", (Object) null); return del;
    }

    @Test void customWorkForwardsActualProgressWithoutUsingPollingRevision() {
        ServerLevel lvl = mock(ServerLevel.class); ResourceLocation rid = id("long_work");
        Recipe<?> r = mock(Recipe.class); when(r.getId()).thenReturn(rid);
        var op = mock(RunningOperation.class); when(op.snapshot()).thenReturn(mock(OperationSnapshot.class));
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        setField(del, "runningOperation", op); setField(del, "recipe", r);
        when(op.observe(lvl)).thenReturn(
                new CraftObservation(LifecyclePhase.WORKING, 7, 100, 1L, rid, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 7, 100, 2L, rid, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 8, 100, 3L, rid, List.of()),
                new CraftObservation(LifecyclePhase.WAITING_FOR_MACHINE, 9, 100, 4L, rid, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 10, 100, 5L, null, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 11, 100, 6L, id("another_recipe"), List.of()));
        assertEquals(7L, ((MachineOperation.CraftObservation) call(del, "sampleCustomOperation", lvl)).completedWork());
        assertEquals(7L, ((MachineOperation.CraftObservation) call(del, "sampleCustomOperation", lvl)).completedWork());
        assertEquals(8L, ((MachineOperation.CraftObservation) call(del, "sampleCustomOperation", lvl)).completedWork());
        assertEquals(0L, ((MachineOperation.CraftObservation) call(del, "sampleCustomOperation", lvl)).completedWork());
        assertEquals(0L, ((MachineOperation.CraftObservation) call(del, "sampleCustomOperation", lvl)).completedWork());
        assertEquals(MachineOperation.CraftPhase.FAILED, ((MachineOperation.CraftObservation) call(del, "sampleCustomOperation", lvl)).phase());
    }

    @Test void customCollectionAccumulatesPartialSequencesBeforeCompletion() {
        var v = recipeView(id("partial_recipe"), id("partial_process")); var out = v.outputs().get(0); var res = diamondReserved(v);
        ServerPlayer p = mock(ServerPlayer.class); var op = mock(RunningOperation.class);
        when(op.collect(p)).thenReturn(
                new OperationCollection(1L, List.of(new CollectedOutput(out.resource(), 1L, out.outputKind(), out.portId())), List.of(), false, List.of()),
                new OperationCollection(2L, List.of(), List.of(new MaterialDisposition(res, MaterialOutcome.CONSUMED)), true, List.of()));
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        setField(del, "runningOperation", op); setField(del, "customMaterials", new StubReservedMaterials(List.of(res)));
        setField(del, "recipeView", v); setField(del, "executionKind", RecipeExecutionKind.CUSTOM);
        setField(del, "executionPlan", customPlan(v, List.of(), List.of(outputPort(out))));
        setField(del, "operationStartContext", customStart(p, UUID.randomUUID(), UUID.randomUUID()));
        assertNull(call(del, "collectCustomStep")); assertNull(call(del, "collectCustomStep"));
        assertEquals(true, getField(del, "customCollectionComplete"));
        var results = del.outputSource().collectFinal(p).stacks();
        assertEquals(1, results.size()); assertEquals(Items.STICK, results.get(0).getItem()); assertEquals(1, results.get(0).getCount());
    }

    @Test void successfulCustomSnapshotIsWrittenToTheOperationJournal() {
        var v = recipeView(id("persist_recipe"), id("persist_process")); var res = diamondReserved(v);
        var plan = customPlan(v, List.of(), List.of(outputPort(v.outputs().get(0))));
        var snap = new OperationSnapshot(LifecyclePhase.WORKING, 4L, new CompoundTag());
        var op = mock(RunningOperation.class); when(op.snapshot()).thenReturn(snap);
        var env = mockEnv().withOverworld(); when(env.level().getGameTime()).thenReturn(40L);
        var storage = mock(DimensionDataStorage.class); var journal = new ExternalOperationJournal();
        when(storage.computeIfAbsent(any(), any(), anyString())).thenReturn(journal);
        when(env.level().getDataStorage()).thenReturn(storage);
        Recipe<?> r = mock(Recipe.class); when(r.getId()).thenReturn(v.recipeId());
        var ri = mock(RecipeIntegration.class); when(ri.id()).thenReturn(plan.recipeIntegrationId());
        var mi = mock(MachineIntegration.class); when(mi.id()).thenReturn(plan.machineIntegrationId());
        var ei = mock(RecipeExecutionIntegration.class); when(ei.id()).thenReturn(plan.executionIntegrationId());
        var desc = new MachineDescriptor(plan.machineId(), plan.descriptorRevision(), Set.of(v.processId()), List.of(), List.of(), List.of(), MachineExecutionMode.CUSTOM, false, ConcurrencyCapabilities.unknown(), new SupportScope(List.of(), List.of(), false), false);
        var del = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        setField(del, "level", env.level()); setField(del, "machinePos", BlockPos.ZERO); setField(del, "recipe", r);
        setField(del, "recipeIntegration", ri); setField(del, "machineIntegration", mi); setField(del, "executionIntegration", ei);
        setField(del, "executionKind", RecipeExecutionKind.CUSTOM); setField(del, "executionPlan", plan);
        setField(del, "runningOperation", op); setField(del, "recipeView", v); setField(del, "descriptor", desc);
        setField(del, "customMaterials", new StubReservedMaterials(List.of(res))); setField(del, "customOwnerId", env.playerId());
        del.setMachineDim(Level.OVERWORLD.location()); setField(del, "recipeRevision", plan.recipeRevision());
        setField(del, "operationStartContext", customStart(env.player(), plan.operationId(), plan.operationId()));
        call(del, "captureCustomSnapshot");
        var stored = journal.find(plan.operationId());
        assertNotNull(stored); assertEquals(snap, stored.snapshot()); assertEquals(ExternalOperationJournal.State.ACTIVE, stored.state());
    }

    private static ExecutionPlan customPlan(RecipeView v, List<InputRoute> ins, List<OutputPort> outs) { return customPlan(v, ins, List.of(), outs); }
    private static ExecutionPlan customPlan(RecipeView v, List<InputRoute> ins, List<FluidRoute> fls, List<OutputPort> outs) {
        return new ExecutionPlan(UUID.randomUUID(), v.recipeId(), id("machine"), id("recipe_integration"), id("machine_integration"), id("execution_integration"),
                1L, 1L, v.definitionFingerprint(), "descriptor", ins, fls, List.of(), 20, outs, new SupportScope(List.of(), List.of(), false), ConcurrencyCapabilities.unknown());
    }
    private static OutputPort outputPort(OutputDeclaration o) {
        return new OutputPort(o.portId(), o.outputGroup(), o.resource(), o.amount(), o.outputKind(), o.probability(), o.dynamicIdentity(), o.targetProducing(), o.sourceInputEntryId());
    }
    private record StubReservedMaterials(List<ReservedMaterial> materials) implements ReservedMaterialView {
        @Override public Optional<ReservedMaterial> find(String e) { return materials.stream().filter(m -> m.entryId().equals(e)).findFirst(); }
    }
    private static OperationStartContext.ReservedMaterial reservedDiamond(String n) { return new OperationStartContext.ReservedMaterial(id(n).toString(), new ItemStack(Items.DIAMOND, 2)); }
    private static boolean startWithDiamond(ExternalIntegrationBatchDelegate d, ServerPlayer p) {
        return d.machineOperation().start(OperationStartContext.chainReserved(p, ExtractionLedger.external(), d.materialPlan(), List.of(reservedDiamond("input")), null));
    }

    private static RecipeView recipeView(ResourceLocation rid, ResourceLocation pid) {
        var dia = new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, BuiltInRegistries.ITEM.getKey(Items.DIAMOND), new CompoundTag());
        var stk = new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, BuiltInRegistries.ITEM.getKey(Items.STICK), new CompoundTag());
        return new RecipeView(rid, pid,
                List.of(new MaterialRequirement(id("input"), new ItemIngredientView(List.of(new ItemAlternative(dia)), ResourceMatchMode.ANY_IDENTITY), 2L, InputConsumption.consumed(), "ingredients", 0, true)),
                List.of(),
                List.of(new OutputDeclaration(id("output"), "output", stk, OutputAmount.exactly(1L), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null)),
                new RecipeFlags(true, false, true, false, false, true, true));
    }

    private static RecipeView recipeViewWithRepeatedInputs(ResourceLocation rid, ResourceLocation pid) {
        var b = recipeView(rid, pid); var t = b.materials().get(0);
        return new RecipeView(rid, pid, List.of(
                new MaterialRequirement(id("input/0"), t.ingredient(), 1L, t.consumption(), t.inputGroup(), 0, true),
                new MaterialRequirement(id("input/1"), t.ingredient(), 1L, t.consumption(), t.inputGroup(), 1, true)),
                b.fluids(), b.outputs(), b.flags());
    }

    private record StubRecipeIntegration(RecipeView view) implements RecipeIntegration<Recipe<?>> {
        @Override public ResourceLocation id() { return RsiTestKit.id("recipe_integration"); }
        @Override public boolean supports(Recipe<?> r) { return true; }
        @Override public RecipeInspectionResult inspect(RecipeContext c, Recipe<?> r) { return new RecipeInspectionResult(view, List.of()); }
        @Override public RecipeExecutionKind executionKind() { return RecipeExecutionKind.STANDARD_IO; }
    }

    private static final class StubMachineIntegration implements MachineIntegration {
        private final ResourceLocation pid; private final boolean dirOut;
        private long revision = 1L; private MachineExecutionMode executionMode = MachineExecutionMode.IMMEDIATE_ON_INSERT;
        private MachineStateProvider stateProvider; private IItemHandler internalItemHandler;
        StubMachineIntegration(ResourceLocation pid) { this(pid, false); }
        StubMachineIntegration(ResourceLocation pid, boolean dirOut) { this.pid = pid; this.dirOut = dirOut; }
        StubMachineIntegration withInternalItemHandler(IItemHandler h) { this.internalItemHandler = h; return this; }
        @Override public ResourceLocation id() { return RsiTestKit.id("machine_integration"); }
        @Override public List<MachineBinding> bindings() { return List.of(MachineBinding.blocks(Set.of(pid), true, RsiTestKit.id("machine"))); }
        @Override public boolean supports(BlockEntity be) { return true; }
        @Override public MachineDescriptorResult describe(MachineContext c, BlockEntity be) {
            ItemPortAccess acc = internalItemHandler != null ? ItemPortAccess.MACHINE_INVENTORY : ItemPortAccess.CONTAINER;
            return MachineDescriptorResult.ready(new MachineDescriptor(RsiTestKit.id("machine"), revision, Set.of(pid), List.of(
                    new MachineItemPort("input", 0, null, InputOutputAccess.INPUT, acc, "ingredients", null, 64),
                    new MachineItemPort("output", 1, internalItemHandler != null ? null : dirOut ? Direction.DOWN : null, InputOutputAccess.OUTPUT,
                            internalItemHandler != null ? ItemPortAccess.MACHINE_INVENTORY : dirOut ? ItemPortAccess.ITEM_HANDLER : ItemPortAccess.CONTAINER, null, "output", 64),
                    new MachineItemPort("fallback_input", 2, null, InputOutputAccess.INPUT, acc, null, null, 64)),
                    List.of(), List.of(), executionMode, false, ConcurrencyCapabilities.machineSlot(),
                    new SupportScope(List.of(new BlockPos(1, 0, 0)), List.of(new BlockPos(0, 1, 0)), true), false));
        }
        @Override public Optional<IItemHandler> internalItemHandler(MachineContext c, BlockEntity be) { return Optional.ofNullable(internalItemHandler); }
        @Override public Optional<MachineStateProvider> stateProvider() { return Optional.ofNullable(stateProvider); }
    }
}
