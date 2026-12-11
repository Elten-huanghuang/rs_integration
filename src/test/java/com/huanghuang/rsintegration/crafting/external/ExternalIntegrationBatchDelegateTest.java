package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.batch.ProductionEvidence;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import com.huanghuang.rsintegration.api.DefaultRSIIntegrationApi;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RegistrationOptions;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.machine.ConcurrencyCapabilities;
import com.huanghuang.rsintegration.api.machine.FluidPortAccess;
import com.huanghuang.rsintegration.api.machine.InputOutputAccess;
import com.huanghuang.rsintegration.api.machine.ItemPortAccess;
import com.huanghuang.rsintegration.api.machine.MachineContext;
import com.huanghuang.rsintegration.api.machine.MachineDescriptor;
import com.huanghuang.rsintegration.api.machine.MachineDescriptorResult;
import com.huanghuang.rsintegration.api.machine.MachineExecutionMode;
import com.huanghuang.rsintegration.api.machine.MachineBinding;
import com.huanghuang.rsintegration.api.machine.MachineIntegration;
import com.huanghuang.rsintegration.api.machine.MachineItemPort;
import com.huanghuang.rsintegration.api.machine.MachineFluidPort;
import com.huanghuang.rsintegration.api.machine.MachineState;
import com.huanghuang.rsintegration.api.machine.MachineStateProvider;
import com.huanghuang.rsintegration.api.machine.SupportScope;
import com.huanghuang.rsintegration.api.recipe.InputConsumption;
import com.huanghuang.rsintegration.api.recipe.ItemAlternative;
import com.huanghuang.rsintegration.api.recipe.ItemIngredientView;
import com.huanghuang.rsintegration.api.recipe.FluidIngredientView;
import com.huanghuang.rsintegration.api.recipe.FluidRequirement;
import com.huanghuang.rsintegration.api.recipe.MaterialRequirement;
import com.huanghuang.rsintegration.api.recipe.OutputAmount;
import com.huanghuang.rsintegration.api.recipe.OutputDeclaration;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.api.recipe.OutputProbability;
import com.huanghuang.rsintegration.api.recipe.RecipeContext;
import com.huanghuang.rsintegration.api.recipe.RecipeFlags;
import com.huanghuang.rsintegration.api.recipe.RecipeInspectionResult;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeExecutionKind;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.api.execution.ExecutionPlan;
import com.huanghuang.rsintegration.api.execution.CraftObservation;
import com.huanghuang.rsintegration.api.execution.ExecutionResult;
import com.huanghuang.rsintegration.api.execution.FluidRoute;
import com.huanghuang.rsintegration.api.execution.InputRoute;
import com.huanghuang.rsintegration.api.execution.LifecyclePhase;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.execution.MaterialDisposition;
import com.huanghuang.rsintegration.api.execution.MaterialOutcome;
import com.huanghuang.rsintegration.api.execution.OutputPort;
import com.huanghuang.rsintegration.api.execution.OperationContext;
import com.huanghuang.rsintegration.api.execution.OperationCleanupResult;
import com.huanghuang.rsintegration.api.execution.OperationCollection;
import com.huanghuang.rsintegration.api.execution.OperationSnapshot;
import com.huanghuang.rsintegration.api.execution.RecipeExecutionIntegration;
import com.huanghuang.rsintegration.api.execution.ReservedMaterial;
import com.huanghuang.rsintegration.api.execution.ReservedMaterialView;
import com.huanghuang.rsintegration.api.execution.RunningOperation;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OutputAccounting;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageFluidOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class ExternalIntegrationBatchDelegateTest extends BootstrapTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void standardMachinePublishesPartialCollectionsAndWaitsForMachineCompletion(boolean selectBonus) throws Exception {
        ResourceLocation recipeId = resource("received_recipe");
        ResourceLocation processId = resource("received_process");
        RecipeView base = recipeView(recipeId, processId);
        OutputDeclaration output = new OutputDeclaration(resource("output"), "output",
                IntegrationResourceKey.item(new ItemStack(Items.STICK)), OutputAmount.exactly(8),
                OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null);
        var bonusStack = new ItemStack(Items.APPLE);
        bonusStack.getOrCreateTag().putString("source", "independent_port");
        var bonus = new OutputDeclaration(resource("bonus"), "output", IntegrationResourceKey.item(bonusStack),
                OutputAmount.exactly(8), OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
        RecipeView view = new RecipeView(recipeId, processId, base.materials(), List.of(),
                selectBonus ? List.of(output, bonus) : List.of(output),
                new RecipeFlags(true, selectBonus, true, false, false, true, true));
        DefaultRSIIntegrationApi api = new DefaultRSIIntegrationApi();
        ItemStackHandler inventory = new ItemStackHandler(3);
        StubMachineIntegration machine = new StubMachineIntegration(processId).withInternalItemHandler(inventory);
        AtomicReference<MachineState> state = new AtomicReference<>(
                new MachineState(true, true, false, 0, 0, null, null, 1, null));
        machine.stateProvider = (context, entity) -> state.get();
        api.beginRegistration();
        api.registerRecipe(new StubRecipeIntegration(view), new RegistrationOptions(10, Map.of()));
        api.registerMachine(machine, new RegistrationOptions(10, Map.of()));
        api.freezeRegistration();
        ServerLevel level = mock(ServerLevel.class);
        ServerPlayer player = mock(ServerPlayer.class);
        MinecraftServer server = mock(MinecraftServer.class);
        BlockEntity entity = mock(BlockEntity.class);
        when(level.hasChunkAt(BlockPos.ZERO)).thenReturn(true);
        when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(entity);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(player.level()).thenReturn(level);
        var carried = new Inventory(player);
        var diamonds = new ItemStack(Items.DIAMOND, 2);
        diamonds.getOrCreateTag().putString("source", "carried_input");
        carried.setItem(0, diamonds);
        when(player.getInventory()).thenReturn(carried);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        var menu = mock(InventoryMenu.class);
        var menuField = Player.class.getField("inventoryMenu");
        menuField.setAccessible(true);
        menuField.set(player, menu);
        player.containerMenu = menu;
        setServer(player, server);
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        RecipeManager recipes = mock(RecipeManager.class);
        doReturn(Optional.of(recipe)).when(recipes).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(recipes);
        ExternalIntegrationBatchDelegate delegate = new ExternalIntegrationBatchDelegate(api);
        assertEquals(IBatchDelegate.PreparationState.READY, delegate.prepare(player, recipeId, null, BlockPos.ZERO).state());
        var selected = selectBonus ? bonus : output;
        var projected = ExternalRecipeProjection.pureRecipeNodes(recipe, view, ModType.EXTERNAL_INTEGRATION.id(), false);
        var targetRef = ExternalRecipeProjection.pureMaterial(selected.resource(), false);
        var node = projected.stream().filter(candidate -> candidate.output().equals(targetRef)).findFirst().orElseThrow();
        var stock = Map.of(StackKey.of(diamonds, true), 2L);
        var planned = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(targetRef, List.of(node))),
                ImmutableRecipeGraphProjector.projectAvailability(stock),
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(targetRef), 8)), 20);
        assertTrue(planned.feasible(), planned.toString());
        var graph = PurePlanGraphAdapter.toOutputGraph(planned, stock);
        var allocation = graph.allocations().get(0);
        assertEquals(2L, allocation.quantity());
        var expectedInput = allocation.material().toStack((int) allocation.quantity());
        assertEquals(diamonds.getTag(), expectedInput.getTag());
        assertEquals(selected.resource(), IntegrationResourceKey.item(
                graph.rootDemands().get(0).allocations().get(0).material().toStack(1)));
        try (var session = TaskOutputReception.open(); var ledger = ExtractionLedger.external()) {
            delegate.bindProduction(session.writer());
            var reserved = ledger.reserveExactToEndpoint(expectedInput, expectedInput.getCount(), null, player,
                    Level.OVERWORLD, BlockPos.ZERO);
            assertTrue(ItemStack.isSameItemSameTags(expectedInput, reserved));
            assertTrue(ledger.commitToEndpoint(null, player));
            assertTrue(carried.getItem(0).isEmpty());
            assertTrue(delegate.machineOperation().start(OperationStartContext.chainReserved(player, ledger,
                    delegate.materialPlan(), List.of(new OperationStartContext.ReservedMaterial(
                            view.materials().get(0).entryId().toString(), reserved)), null)));
            assertTrue(ItemStack.isSameItemSameTags(expectedInput, inventory.getStackInSlot(0)));
            ledger.settleAllCommitted();
            var batch = session.current();
            var template = selectBonus ? bonusStack : new ItemStack(Items.STICK);
            state.set(new MachineState(true, true, true, 1, 10, recipeId, processId, 2, null));
            if (selectBonus) {
                inventory.setStackInSlot(1, new ItemStack(Items.STICK, 8));
                delegate.outputSource().transferAvailable(level);
                assertEquals(8, session.drainStacks().get(0).getCount());
                assertFalse(batch.complete());
            }
            inventory.setStackInSlot(1, template.copyWithCount(5));
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.machineOperation().observe(level).phase());
            assertEquals(5, inventory.getStackInSlot(1).getCount());
            assertTrue(session.drainStacks().isEmpty());
            delegate.outputSource().transferAvailable(level);
            var first = session.drainStacks();
            assertEquals(5, first.stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(ItemStack.isSameItemSameTags(template, first.get(0)));
            assertFalse(batch.complete());
            inventory.setStackInSlot(1, template.copyWithCount(3));
            delegate.outputSource().transferAvailable(level);
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.machineOperation().observe(level).phase());
            assertEquals(3, session.drainStacks().stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(batch.complete());
            assertTrue(inventory.getStackInSlot(1).isEmpty());
            inventory.setStackInSlot(0, ItemStack.EMPTY);
            state.set(new MachineState(true, true, false, 0, 0, null, null, 3, null));
            assertEquals(MachineOperation.CraftPhase.DONE, delegate.machineOperation().observe(level).phase());
            assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty());
            assertTrue(session.drainStacks().isEmpty());
        }
    }

    @Test
    void fluidSampleOwnsOnlyActuallyDrainedFluidAcrossPartialCollections() throws Exception {
        FluidTank tank = new FluidTank(1000);
        tank.setFluid(new FluidStack(Fluids.WATER, 400));
        ExternalIntegrationBatchDelegate delegate = fluidDelegate(tank);
        RecipeView base = recipeView(resource("fluid_reception"), resource("fluid_process"));
        var water = IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1));
        OutputDeclaration output = new OutputDeclaration(resource("water"), "fluids", water,
                OutputAmount.exactly(1000), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null);
        setField(delegate, "recipeView", new RecipeView(base.recipeId(), base.processId(), List.of(), List.of(),
                List.of(output), base.flags()));
        MachineDescriptor descriptor = mock(MachineDescriptor.class);
        when(descriptor.fluidPorts()).thenReturn(List.of(new MachineFluidPort("water", 0, Direction.NORTH,
                InputOutputAccess.OUTPUT, FluidPortAccess.FLUID_HANDLER, null, "fluids", 1000)));
        when(descriptor.executionMode()).thenReturn(MachineExecutionMode.IMMEDIATE_ON_INSERT);
        setField(delegate, "executionKind", RecipeExecutionKind.STANDARD_IO);
        setField(delegate, "descriptor", descriptor);
        try (var session = TaskOutputReception.open()) {
            delegate.bindProduction(session.writer());
            var batch = session.prepare(List.of(new TaskOutputReception.Demand("water", water, 1000, 1000)));
            batch.activate();
            Method collect = ExternalIntegrationBatchDelegate.class.getDeclaredMethod(
                    "collectReceptionOutputs", ServerPlayer.class);
            collect.setAccessible(true);
            collect.invoke(delegate, mock(ServerPlayer.class));
            assertEquals(0, tank.getFluidAmount());
            assertEquals(400, session.drain().get(0).amount());
            assertFalse(batch.complete());
            tank.setFluid(new FluidStack(Fluids.WATER, 600));
            collect.invoke(delegate, mock(ServerPlayer.class));
            assertEquals(0, tank.getFluidAmount());
            assertEquals(600, session.drain().get(0).amount());
            assertTrue(batch.complete());
            assertTrue(ProductionEvidence.from(delegate).takeDelivered().isEmpty());
            assertTrue(delegate.outputSource().collectFinal(mock(ServerPlayer.class)).stacks().isEmpty());
            assertTrue(session.drain().isEmpty());
        }
    }

    @Test
    void selectedWaterTankNeverUsesUntypedDrainAndKeepsNbtOnPartialExtraction() throws Exception {
        IFluidHandler handler = mock(IFluidHandler.class);
        FluidStack expected = new FluidStack(Fluids.WATER, 1000);
        CompoundTag identity = new CompoundTag();
        identity.putString("grade", "pure");
        expected.setTag(identity);
        when(handler.getTanks()).thenReturn(2);
        when(handler.getFluidInTank(0)).thenReturn(new FluidStack(Fluids.LAVA, 1000));
        when(handler.getFluidInTank(1)).thenReturn(expected);
        when(handler.drain(anyInt(), eq(IFluidHandler.FluidAction.EXECUTE)))
                .thenReturn(new FluidStack(Fluids.LAVA, 500));
        when(handler.drain(any(FluidStack.class), eq(IFluidHandler.FluidAction.EXECUTE))).thenAnswer(call -> {
            FluidStack request = call.getArgument(0);
            assertTrue(request.isFluidEqual(expected));
            assertEquals(500, request.getAmount());
            FluidStack drained = request.copy();
            drained.setAmount(300);
            return drained;
        });
        ExternalIntegrationBatchDelegate delegate = fluidDelegate(handler);
        FluidStack extracted = extractFluid(delegate, expected, 500);
        assertEquals(Fluids.WATER, extracted.getFluid());
        assertEquals(identity, extracted.getTag());
        assertEquals(300, extracted.getAmount());
        verify(handler, never()).drain(anyInt(), any());
        assertFalse((boolean) getField(delegate, "fluidTransferUncertain"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void invalidFluidExtractionReceiptsFreezeWithoutPublishingOrRefunding(int failure) throws Exception {
        IFluidHandler handler = mock(IFluidHandler.class);
        FluidStack expected = new FluidStack(Fluids.WATER, 1000);
        when(handler.getTanks()).thenReturn(2);
        when(handler.getFluidInTank(0)).thenReturn(new FluidStack(Fluids.LAVA, 1000));
        when(handler.getFluidInTank(1)).thenReturn(expected);
        if (failure == 4) {
            when(handler.drain(any(FluidStack.class), any())).thenThrow(new IllegalStateException("抽取后异常"));
        } else {
            FluidStack receipt = switch (failure) {
                case 0 -> null;
                case 1 -> new FluidStack(Fluids.LAVA, 500);
                case 2 -> new FluidStack(Fluids.WATER, 501);
                default -> new FluidStack(Fluids.WATER, 500);
            };
            if (failure == 3) {
                CompoundTag tag = new CompoundTag();
                tag.putString("grade", "different");
                receipt.setTag(tag);
            }
            when(handler.drain(any(FluidStack.class), any())).thenReturn(receipt);
        }
        ExternalIntegrationBatchDelegate delegate = fluidDelegate(handler);
        assertTrue(extractFluid(delegate, expected, 500).isEmpty());
        assertTrue((boolean) getField(delegate, "fluidTransferUncertain"));
        verify(handler, never()).fill(any(), any());
        verify(handler, never()).drain(anyInt(), any());
    }

    @Test
    void sameIdentityInMultipleTanksDoesNotDrainProtectedBaselineFromAnotherTank() throws Exception {
        IFluidHandler handler = mock(IFluidHandler.class);
        FluidStack expected = new FluidStack(Fluids.WATER, 1000);
        when(handler.getTanks()).thenReturn(2);
        when(handler.getFluidInTank(0)).thenReturn(new FluidStack(Fluids.WATER, 800));
        when(handler.getFluidInTank(1)).thenReturn(expected);
        ExternalIntegrationBatchDelegate delegate = fluidDelegate(handler);
        assertTrue(extractFluid(delegate, expected, 500).isEmpty());
        verify(handler, never()).drain(any(FluidStack.class), any());
        verify(handler, never()).drain(anyInt(), any());
        assertFalse((boolean) getField(delegate, "fluidTransferUncertain"));
    }

    private static ExternalIntegrationBatchDelegate fluidDelegate(IFluidHandler handler) throws Exception {
        ExternalIntegrationBatchDelegate delegate = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        ServerLevel level = mock(ServerLevel.class);
        BlockEntity machine = mock(BlockEntity.class);
        when(level.hasChunkAt(BlockPos.ZERO)).thenReturn(true);
        when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(machine);
        when(machine.getCapability(ForgeCapabilities.FLUID_HANDLER, Direction.NORTH))
                .thenReturn(LazyOptional.of(() -> handler));
        setField(delegate, "level", level);
        setField(delegate, "machinePos", BlockPos.ZERO);
        return delegate;
    }

    private static FluidStack extractFluid(ExternalIntegrationBatchDelegate delegate, FluidStack expected, int amount)
            throws Exception {
        MachineFluidPort port = new MachineFluidPort("water", 1, Direction.NORTH, InputOutputAccess.OUTPUT,
                FluidPortAccess.FLUID_HANDLER, null, "fluids", 1000);
        Method extract = ExternalIntegrationBatchDelegate.class.getDeclaredMethod("extractFluid",
                MachineFluidPort.class, FluidStack.class, int.class);
        extract.setAccessible(true);
        return (FluidStack) extract.invoke(delegate, port, expected, amount);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void randomZeroOutputWaitsForAnOperationSignalAndThenCompletes(boolean busySignal)
            throws ReflectiveOperationException {
        ResourceLocation recipeId = resource("random_zero");
        ResourceLocation processId = resource("random_process");
        RecipeView view = randomRecipeView(recipeId, processId);
        DefaultRSIIntegrationApi api = new DefaultRSIIntegrationApi();
        ItemStackHandler inventory = new ItemStackHandler(3);
        StubMachineIntegration machine = new StubMachineIntegration(processId)
                .withInternalItemHandler(inventory);
        AtomicReference<MachineState> state = new AtomicReference<>(
                new MachineState(true, true, false, 0, 0, null, null, 1L, null));
        if (busySignal) machine.stateProvider = (context, blockEntity) -> state.get();
        api.beginRegistration();
        api.registerRecipe(new StubRecipeIntegration(view), new RegistrationOptions(10, Map.of()));
        api.registerMachine(machine, new RegistrationOptions(10, Map.of()));
        api.freezeRegistration();

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        BlockEntity blockEntity = mock(BlockEntity.class);
        when(level.hasChunkAt(BlockPos.ZERO)).thenReturn(true);
        when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(blockEntity);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getGameTime()).thenReturn(10L);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(player.level()).thenReturn(level);
        setServer(player, server);
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        RecipeManager recipes = mock(RecipeManager.class);
        doReturn(Optional.of(recipe)).when(recipes).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(recipes);
        ExternalIntegrationBatchDelegate delegate = new ExternalIntegrationBatchDelegate(api);
        if (!busySignal) {
            machine.executionMode = MachineExecutionMode.OUTPUT_DELTA_ONLY;
            assertEquals(IBatchDelegate.PreparationState.FATAL,
                    delegate.prepare(player, recipeId, null, BlockPos.ZERO).state());
            assertTrue(inventory.getStackInSlot(0).isEmpty());
            machine.executionMode = MachineExecutionMode.IMMEDIATE_ON_INSERT;
        }
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(player, recipeId, null, BlockPos.ZERO).state());
        assertTrue(startWithDiamond(delegate, player));
        assertEquals(MachineOperation.CraftPhase.WORKING, delegate.machineOperation().observe(level).phase());

        if (busySignal) {
            state.set(new MachineState(true, true, true, 1, 10,
                    recipeId, processId, 2L, null));
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.machineOperation().observe(level).phase());
            state.set(new MachineState(true, true, false, 0, 0, null, null, 3L, null));
        } else {
            when(level.getGameTime()).thenReturn(13L);
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.machineOperation().observe(level).phase());
            inventory.setStackInSlot(0, ItemStack.EMPTY);
        }
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.machineOperation().observe(level).phase());
        assertTrue(delegate.outputSource().collectFinal(player).ports().isEmpty());
        assertTrue(OutputAccounting.assess(delegate.outputContract(), 1, List.of()).complete());
        delegate.machineOperation().cleanup(player);
    }

    @Test
    void completedCustomRandomCollectionMayContainNoOutput()
            throws ReflectiveOperationException {
        RecipeView view = randomRecipeView(resource("custom_zero"), resource("random_process"));
        MaterialRequirement input = view.materials().get(0);
        ReservedMaterial reserved = new ReservedMaterial(input.entryId().toString(),
                IntegrationResourceKey.item(new ItemStack(Items.DIAMOND)), 2L, input.consumption());
        ServerPlayer player = mock(ServerPlayer.class);
        RunningOperation operation = mock(RunningOperation.class);
        when(operation.collect(player)).thenReturn(new OperationCollection(1L, List.of(),
                List.of(new MaterialDisposition(reserved, MaterialOutcome.CONSUMED)), true, List.of()));
        ExternalIntegrationBatchDelegate delegate = new ExternalIntegrationBatchDelegate(
                new DefaultRSIIntegrationApi());
        setField(delegate, "runningOperation", operation);
        setField(delegate, "customMaterials", new StubReservedMaterials(List.of(reserved)));
        setField(delegate, "recipeView", view);
        setField(delegate, "executionKind", RecipeExecutionKind.CUSTOM);
        setField(delegate, "executionPlan", customPlan(view, List.of(),
                List.of(outputPort(view.outputs().get(0)))));
        setField(delegate, "operationStartContext", new OperationStartContext(player,
                ExtractionLedger.external(), OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                MaterialPlan.none(), List.of(), null, null, UUID.randomUUID(), UUID.randomUUID(), 1));
        Method collect = ExternalIntegrationBatchDelegate.class.getDeclaredMethod("collectCustomStep");
        collect.setAccessible(true);

        assertNull(collect.invoke(delegate));
        assertEquals(true, getField(delegate, "customCollectionComplete"));
        assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty());
    }

    private static RecipeView randomRecipeView(ResourceLocation recipeId, ResourceLocation processId) {
        RecipeView base = recipeView(recipeId, processId);
        OutputDeclaration primary = base.outputs().get(0);
        OutputDeclaration random = new OutputDeclaration(primary.portId(), primary.outputGroup(),
                primary.resource(), primary.amount(), primary.outputKind(),
                OutputProbability.probabilistic(0.35, 16, "random"), false, false, null);
        return new RecipeView(recipeId, processId, base.materials(), base.fluids(), List.of(random),
                new RecipeFlags(true, false, false, false, false, false, true));
    }

    @Test
    void oneShotBatchLimitUsesDeclaredInputAndOutputCapacity() {
        RecipeView view = recipeView(
                resource("batch_recipe"),
                resource("batch_process")
        );
        MachineDescriptor descriptor = new MachineDescriptor(
                resource("machine"),
                1L,
                Set.of(view.processId()),
                List.of(
                        new MachineItemPort(
                                "input",
                                0,
                                null,
                                InputOutputAccess.INPUT,
                                ItemPortAccess.CONTAINER,
                                "ingredients",
                                null,
                                16
                        ),
                        new MachineItemPort(
                                "output",
                                1,
                                null,
                                InputOutputAccess.OUTPUT,
                                ItemPortAccess.CONTAINER,
                                null,
                                "output",
                                16
                        )
                ),
                List.of(),
                List.of(),
                MachineExecutionMode.OUTPUT_DELTA_ONLY,
                false,
                ConcurrencyCapabilities.machineSlot(),
                new SupportScope(List.of(), List.of(), false),
                false
        );

        assertEquals(
                8,
                ExternalIntegrationBatchDelegate.batchOperationLimit(
                        view, descriptor)
        );
    }

    @Test
    void preparationSeparatesTransientAndPermanentFailures() {
        DefaultRSIIntegrationApi api =
                new DefaultRSIIntegrationApi();
        api.beginRegistration();
        api.freezeRegistration();
        ServerLevel level = mock(ServerLevel.class);
        ServerPlayer player = mock(ServerPlayer.class);
        MinecraftServer server = mock(MinecraftServer.class);
        BlockPos position = new BlockPos(1, 64, 1);
        when(player.level()).thenReturn(level);
        setServer(player, server);

        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(api);
        var unloaded = delegate.prepare(
                player, resource("missing_recipe"), null, position);
        assertEquals(
                IBatchDelegate.PreparationState.RETRY,
                unloaded.state());

        when(level.hasChunkAt(position)).thenReturn(true);
        when(level.getBlockEntity(position)).thenReturn(
                mock(BlockEntity.class));
        RecipeManager recipeManager = mock(RecipeManager.class);
        when(recipeManager.byKey(resource("missing_recipe")))
                .thenReturn(Optional.empty());
        when(level.getRecipeManager()).thenReturn(recipeManager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);

        var missingRecipe = delegate.prepare(
                player, resource("missing_recipe"), null, position);
        assertEquals(
                IBatchDelegate.PreparationState.FATAL,
                missingRecipe.state());
    }

    @Test
    void publicItemMachineMovesRepeatedReservedInputsAndCollectsRealOutputs() throws ReflectiveOperationException {
        ResourceLocation recipeId = resource("recipe");
        ResourceLocation processId = resource("process");
        BlockPos position = new BlockPos(4, 64, 8);
        DefaultRSIIntegrationApi api = new DefaultRSIIntegrationApi();
        RecipeView view = recipeViewWithRepeatedInputs(
                recipeId, processId);
        api.beginRegistration();
        api.registerRecipe(
                new StubRecipeIntegration(view),
                new RegistrationOptions(10, Map.of())
        );
        StubMachineIntegration machineIntegration =
                new StubMachineIntegration(processId);
        api.registerMachine(
                machineIntegration,
                new RegistrationOptions(10, Map.of())
        );
        api.freezeRegistration();

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        AtomicReference<ItemStack> inputSlot = new AtomicReference<>(ItemStack.EMPTY);
        AtomicReference<ItemStack> outputSlot = new AtomicReference<>(ItemStack.EMPTY);
        BlockEntity blockEntity = mock(
                BlockEntity.class,
                withSettings().extraInterfaces(Container.class)
        );
        Container container = (Container) blockEntity;
        when(container.getItem(anyInt())).thenAnswer(invocation ->
                invocation.<Integer>getArgument(0) == 0
                        ? inputSlot.get().copy()
                        : outputSlot.get().copy());
        doAnswer(invocation -> {
            int slot = invocation.getArgument(0);
            ItemStack stack = invocation.getArgument(1);
            if (slot == 0) inputSlot.set(stack.copy());
            else outputSlot.set(stack.copy());
            return null;
        }).when(container).setItem(anyInt(), any());
        when(container.getMaxStackSize()).thenReturn(64);
        when(container.getContainerSize()).thenReturn(3);

        when(level.hasChunkAt(position)).thenReturn(true);
        when(level.getBlockEntity(position)).thenReturn(blockEntity);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getGameTime()).thenReturn(10L);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(player.level()).thenReturn(level);
        setServer(player, server);

        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        RecipeManager recipeManager = mock(RecipeManager.class);
        doReturn(Optional.of(recipe)).when(recipeManager).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(recipeManager);

        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(api);
        var preparation = delegate.prepare(
                player, recipeId, null, position);
        assertTrue(
                preparation.state()
                        == IBatchDelegate.PreparationState.READY,
                () -> preparation.detail() + " / "
                        + preparation.userMessage()
        );
        machineIntegration.stateProvider =
                (context, ignored) -> new MachineState(
                        true,
                        true,
                        true,
                        1,
                        10,
                        recipeId,
                        processId,
                        1L,
                        null
                );
        var busy = delegate.prepare(player, recipeId, null, position);
        assertEquals(IBatchDelegate.PreparationState.RETRY, busy.state());
        machineIntegration.stateProvider = null;
        BatchConcurrencyCapabilities concurrency =
                delegate.concurrencyCapabilities();
        assertEquals(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                concurrency.materials()
        );
        assertEquals(
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                concurrency.outputOwnership()
        );
        assertEquals(
                List.of(
                        new BlockPos(1, 0, 0),
                        new BlockPos(0, 1, 0)
                ),
                concurrency.supportOffsets()
        );
        // 本例通过库存差值结算；增量接收路径有独立的观察与取出测试。
        delegate = spy(delegate);
        doReturn(false).when(delegate).acceptsFixedOutput();
        delegate.prepareGraphBatch(2);
        assertTrue(delegate.machineOperation().start(OperationStartContext.chainReserved(player, ExtractionLedger.external(),
                delegate.materialPlan(), List.of(reservedDiamond("input/1"), reservedDiamond("input/0")), null)));
        assertEquals(Items.DIAMOND, inputSlot.get().getItem());
        assertEquals(4, inputSlot.get().getCount());

        machineIntegration.revision = 2L;
        var changed = delegate.machineOperation().observe(level);
        assertEquals(MachineOperation.CraftPhase.FAILED, changed.phase());
        assertTrue(changed.detail().contains("MACHINE_DESCRIPTOR_CHANGED"));
        machineIntegration.revision = 1L;

        MachineStateProvider progressing = (context, ignored) -> new MachineState(
                true, true, true, 7, 10, recipeId, processId, 2L, null);
        setField(delegate, "stateProvider", progressing);
        assertEquals(7L, delegate.machineOperation().observe(level).completedWork());
        assertEquals(70, delegate.monitorCycleProgress().percent());
        MachineStateProvider unchanged = (context, ignored) -> new MachineState(
                true, true, true, 7, 10, recipeId, processId, 3L, null);
        setField(delegate, "stateProvider", unchanged);
        assertEquals(7L, delegate.machineOperation().observe(level).completedWork());
        setField(delegate, "stateProvider", null);

        outputSlot.set(new ItemStack(Items.STICK, 1));
        assertEquals(
                MachineOperation.CraftPhase.WORKING,
                delegate.machineOperation().observe(level).phase()
        );
        assertFalse(delegate.monitorCycleProgress().known(), "缺少可靠计时后不能沿用上一轮百分比");
        outputSlot.set(new ItemStack(Items.STICK, 2));
        assertEquals(
                MachineOperation.CraftPhase.DONE,
                delegate.machineOperation().observe(level).phase()
        );
        List<OutputAccounting.CollectedOutput> outputs =
                delegate.outputSource().collectFinal(player).ports();

        assertEquals(1, outputs.size());
        assertEquals(
                resource("output").toString(),
                outputs.get(0).portId());
        assertEquals(Items.STICK, outputs.get(0).stack().getItem());
        assertEquals(2, outputs.get(0).stack().getCount());
        assertTrue(outputSlot.get().isEmpty());
        delegate.machineOperation().cleanup(player);
    }

    @Test
    void outputOnlyItemHandlerCountsAsCapacityWithoutInsertSupport() {
        ResourceLocation recipeId = resource("output_only_recipe");
        ResourceLocation processId = resource("output_only_process");
        BlockPos position = new BlockPos(6, 64, 9);
        DefaultRSIIntegrationApi api = new DefaultRSIIntegrationApi();
        RecipeView view = recipeView(recipeId, processId);
        api.beginRegistration();
        api.registerRecipe(
                new StubRecipeIntegration(view),
                new RegistrationOptions(10, Map.of())
        );
        StubMachineIntegration machineIntegration =
                new StubMachineIntegration(processId, true);
        api.registerMachine(
                machineIntegration,
                new RegistrationOptions(10, Map.of())
        );
        api.freezeRegistration();

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        AtomicReference<ItemStack> inputSlot =
                new AtomicReference<>(ItemStack.EMPTY);
        AtomicReference<ItemStack> outputSlot =
                new AtomicReference<>(ItemStack.EMPTY);
        BlockEntity blockEntity = mock(
                BlockEntity.class,
                withSettings().extraInterfaces(Container.class)
        );
        Container container = (Container) blockEntity;
        when(container.getItem(anyInt())).thenAnswer(invocation ->
                invocation.<Integer>getArgument(0) == 0
                        ? inputSlot.get().copy()
                        : outputSlot.get().copy());
        doAnswer(invocation -> {
            int slot = invocation.getArgument(0);
            ItemStack stack = invocation.getArgument(1);
            if (slot == 0) inputSlot.set(stack.copy());
            else outputSlot.set(stack.copy());
            return null;
        }).when(container).setItem(anyInt(), any());
        when(container.getMaxStackSize()).thenReturn(64);
        when(container.getContainerSize()).thenReturn(3);

        IItemHandler outputHandler = mock(IItemHandler.class);
        when(outputHandler.getSlots()).thenReturn(9);
        when(outputHandler.getStackInSlot(1)).thenAnswer(
                ignored -> outputSlot.get().copy());
        when(outputHandler.getSlotLimit(1)).thenReturn(64);
        when(outputHandler.insertItem(anyInt(), any(), anyBoolean()))
                .thenThrow(new AssertionError(
                        "只读输出 capability 不应通过 insertItem 探测容量"));
        doReturn(LazyOptional.of(() -> outputHandler))
                .when(blockEntity)
                .getCapability(
                        ForgeCapabilities.ITEM_HANDLER,
                        Direction.DOWN
                );

        when(level.hasChunkAt(position)).thenReturn(true);
        when(level.getBlockEntity(position)).thenReturn(blockEntity);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getGameTime()).thenReturn(10L);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(player.level()).thenReturn(level);
        setServer(player, server);

        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        RecipeManager recipeManager = mock(RecipeManager.class);
        doReturn(Optional.of(recipe)).when(recipeManager).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(recipeManager);

        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(api);
        var preparation = delegate.prepare(
                player, recipeId, null, position);
        assertEquals(
                IBatchDelegate.PreparationState.READY,
                preparation.state(),
                () -> preparation.detail() + " / "
                        + preparation.userMessage()
        );
        assertTrue(startWithDiamond(delegate, player));
        delegate.machineOperation().cleanup(player);
    }

    @Test
    void machineInventoryPortsUseTheIntegrationInternalHandler() {
        ResourceLocation recipeId = resource("internal_inventory_recipe");
        ResourceLocation processId = resource("internal_inventory_process");
        BlockPos position = new BlockPos(7, 64, 10);
        DefaultRSIIntegrationApi api = new DefaultRSIIntegrationApi();
        RecipeView view = recipeView(recipeId, processId);
        api.beginRegistration();
        api.registerRecipe(
                new StubRecipeIntegration(view),
                new RegistrationOptions(10, Map.of())
        );
        ItemStackHandler inventory = new ItemStackHandler(3);
        StubMachineIntegration machineIntegration =
                new StubMachineIntegration(processId)
                        .withInternalItemHandler(inventory);
        api.registerMachine(
                machineIntegration,
                new RegistrationOptions(10, Map.of())
        );
        api.freezeRegistration();

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        BlockEntity blockEntity = mock(BlockEntity.class);
        when(level.hasChunkAt(position)).thenReturn(true);
        when(level.getBlockEntity(position)).thenReturn(blockEntity);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getGameTime()).thenReturn(10L);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(player.level()).thenReturn(level);
        setServer(player, server);

        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        RecipeManager recipeManager = mock(RecipeManager.class);
        doReturn(Optional.of(recipe)).when(recipeManager).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(recipeManager);

        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(api);
        var preparation = delegate.prepare(
                player, recipeId, null, position);
        assertEquals(
                IBatchDelegate.PreparationState.READY,
                preparation.state(),
                () -> preparation.detail() + " / "
                        + preparation.userMessage()
        );
        assertTrue(startWithDiamond(delegate, player));
        assertEquals(Items.DIAMOND, inventory.getStackInSlot(0).getItem());
        assertEquals(2, inventory.getStackInSlot(0).getCount());
        delegate.machineOperation().cleanup(player);
    }

    @Test
    void customPlanRoutesCannotExceedReservedMaterialsOrChangeOutputs() {
        ResourceLocation recipeId = resource("custom_recipe");
        RecipeView view = recipeView(recipeId, resource("custom_process"));
        MaterialRequirement input = view.materials().get(0);
        OutputDeclaration output = view.outputs().get(0);
        ReservedMaterial reserved = new ReservedMaterial(
                input.entryId().toString(),
                IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)),
                2L,
                input.consumption()
        );
        ReservedMaterialView materials =
                new StubReservedMaterials(List.of(reserved));

        ExecutionPlan valid = customPlan(
                view,
                List.of(new InputRoute(
                        input.entryId().toString(),
                        0,
                        input.inputGroup(),
                        2L
                )),
                List.of(outputPort(output))
        );
        assertEquals(null, ExternalIntegrationBatchDelegate
                .validateCustomPlanAgainstRecipe(view, materials, valid));

        ExecutionPlan excessive = customPlan(
                view,
                List.of(new InputRoute(
                        input.entryId().toString(),
                        0,
                        input.inputGroup(),
                        3L
                )),
                List.of(outputPort(output))
        );
        assertTrue(ExternalIntegrationBatchDelegate
                .validateCustomPlanAgainstRecipe(view, materials, excessive)
                .contains("exceeds"));

        ExecutionPlan missingOutput = customPlan(
                view,
                List.of(),
                List.of()
        );
        assertTrue(ExternalIntegrationBatchDelegate
                .validateCustomPlanAgainstRecipe(
                        view, materials, missingOutput)
                .contains("output port set"));
    }

    @Test
    void customFluidRoutesMustStayWithinTheConcreteFluidReservation() {
        ResourceLocation recipeId = resource("custom_fluid_recipe");
        RecipeView base = recipeView(
                recipeId, resource("custom_fluid_process"));
        FluidStack template = new FluidStack(Fluids.WATER, 1);
        IntegrationResourceKey water =
                IntegrationResourceKey.fluid(template);
        FluidRequirement requirement = new FluidRequirement(
                resource("water_input"),
                new FluidIngredientView(
                        List.of(water),
                        ResourceMatchMode.EXACT_IDENTITY
                ),
                500L,
                InputConsumption.consumed(),
                "fluids",
                0,
                true
        );
        RecipeView view = new RecipeView(
                base.recipeId(),
                base.processId(),
                List.of(),
                List.of(requirement),
                base.outputs(),
                base.flags()
        );
        ReservedMaterial reserved = new ReservedMaterial(
                requirement.entryId().toString(),
                water,
                500L,
                requirement.consumption()
        );
        ReservedMaterialView materials =
                new StubReservedMaterials(List.of(reserved));

        ExecutionPlan valid = customPlan(
                view,
                List.of(),
                List.of(new FluidRoute(
                        requirement.entryId().toString(),
                        0,
                        requirement.inputGroup(),
                        400L
                )),
                List.of(outputPort(view.outputs().get(0)))
        );
        assertEquals(null, ExternalIntegrationBatchDelegate
                .validateCustomPlanAgainstRecipe(view, materials, valid));

        ExecutionPlan excessive = customPlan(
                view,
                List.of(),
                List.of(new FluidRoute(
                        requirement.entryId().toString(),
                        0,
                        requirement.inputGroup(),
                        600L
                )),
                List.of(outputPort(view.outputs().get(0)))
        );
        assertTrue(ExternalIntegrationBatchDelegate
                .validateCustomPlanAgainstRecipe(
                        view, materials, excessive)
                .contains("fluid route exceeds"));
    }

    @Test
    void customFluidOutputIsInsertedBeforeItIsReportedDelivered()
            throws ReflectiveOperationException {
        ServerPlayer player = mock(ServerPlayer.class);
        CraftStorageEndpoint endpoint =
                mock(CraftStorageEndpoint.class);
        StorageSession session = mock(StorageSession.class);
        when(endpoint.session()).thenReturn(session);
        when(session.supports(StorageCapability.FLUID_STORAGE))
                .thenReturn(true);
        when(session.insertFluid(
                eq(player), any(), anyBoolean())).thenAnswer(invocation -> {
            FluidStack stack = invocation.getArgument(1);
            boolean simulate = invocation.getArgument(2);
            return StorageFluidOperationResult.inserted(
                    simulate ? StorageOperationMode.SIMULATE
                            : StorageOperationMode.PERFORM,
                    stack,
                    FluidStack.EMPTY
            );
        });
        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(
                        new DefaultRSIIntegrationApi());
        delegate.setStorageEndpoint(endpoint);
        setField(delegate, "operationStartContext",
                new OperationStartContext(
                        player,
                        ExtractionLedger.external(),
                        OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                        MaterialPlan.none(),
                        List.of(),
                        null,
                        null,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        1
                ));
        CollectedOutput output = new CollectedOutput(
                IntegrationResourceKey.fluid(
                        new FluidStack(Fluids.WATER, 1)),
                500L,
                OutputKind.PRIMARY,
                resource("fluid_output")
        );

        Method deliver = ExternalIntegrationBatchDelegate.class
                .getDeclaredMethod(
                        "deliverCustomFluidOutput",
                        ServerPlayer.class,
                        CollectedOutput.class
                );
        deliver.setAccessible(true);
        assertNull(deliver.invoke(delegate, player, output));

        List<CollectedOutput> reported =
                ProductionEvidence.from(delegate).takeDelivered();
        assertEquals(1, reported.size());
        assertEquals(500L, reported.get(0).amount());
        assertEquals(IntegrationResourceKey.ResourceKind.FLUID,
                reported.get(0).resource().kind());
    }

    @Test
    void transientObservationFailureResumesTheSameCustomOperation()
            throws ReflectiveOperationException {
        RecipeView view = recipeView(
                resource("resume_recipe"), resource("resume_process"));
        ExecutionPlan plan = customPlan(
                view,
                List.of(),
                List.of(outputPort(view.outputs().get(0)))
        );
        OperationSnapshot snapshot = new OperationSnapshot(
                LifecyclePhase.WORKING, 1L, new CompoundTag());
        RunningOperation resumed = mock(RunningOperation.class);
        when(resumed.snapshot()).thenReturn(snapshot);
        RecipeExecutionIntegration execution =
                mock(RecipeExecutionIntegration.class);
        when(execution.resume(
                any(OperationContext.class),
                eq(plan),
                eq(snapshot)
        )).thenReturn(ExecutionResult.started(resumed));
        MachineIntegration machine = mock(MachineIntegration.class);
        when(machine.id()).thenReturn(resource("resume_machine"));
        ServerLevel level = mock(ServerLevel.class);
        when(level.getGameTime()).thenReturn(40L);
        ServerPlayer player = mock(ServerPlayer.class);
        OperationStartContext start = new OperationStartContext(
                player,
                ExtractionLedger.external(),
                OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                MaterialPlan.none(),
                List.of(),
                null,
                null,
                UUID.randomUUID(),
                plan.operationId(),
                1
        );
        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(
                        new DefaultRSIIntegrationApi());
        setField(delegate, "executionIntegration", execution);
        setField(delegate, "executionPlan", plan);
        setField(delegate, "operationStartContext", start);
        setField(delegate, "customMaterials",
                new StubReservedMaterials(List.of()));
        setField(delegate, "machineIntegration", machine);
        setField(delegate, "machinePos", BlockPos.ZERO);
        setField(delegate, "customSnapshot", snapshot);

        Method resume = ExternalIntegrationBatchDelegate.class
                .getDeclaredMethod(
                        "resumeCustomOperation", ServerLevel.class);
        resume.setAccessible(true);
        assertTrue((Boolean) resume.invoke(delegate, level));
        assertEquals(resumed, getField(delegate, "runningOperation"));
    }

    @Test
    void customCollectedOutputMustMatchDeclaredIdentityAndMaximum() {
        CompoundTag expectedIdentity = new CompoundTag();
        expectedIdentity.putInt("level", 2);
        IntegrationResourceKey declaredResource =
                new IntegrationResourceKey(
                        IntegrationResourceKey.ResourceKind.ITEM,
                        BuiltInRegistries.ITEM.getKey(Items.STICK),
                        expectedIdentity
                );
        OutputDeclaration declaration = new OutputDeclaration(
                resource("strict_output"),
                "output",
                declaredResource,
                new OutputAmount(1L, 1L),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                false,
                null
        );
        OutputPort port = outputPort(declaration);

        CompoundTag wrongIdentity = new CompoundTag();
        wrongIdentity.putInt("level", 1);
        CollectedOutput wrong = new CollectedOutput(
                new IntegrationResourceKey(
                        IntegrationResourceKey.ResourceKind.ITEM,
                        BuiltInRegistries.ITEM.getKey(Items.STICK),
                        wrongIdentity
                ),
                1L,
                OutputKind.PRIMARY,
                declaration.portId()
        );
        assertTrue(ExternalIntegrationBatchDelegate
                .validateCollectedOutputAgainstPort(port, wrong, 0L)
                .contains("identity"));

        CollectedOutput excessive = new CollectedOutput(
                declaredResource,
                2L,
                OutputKind.PRIMARY,
                declaration.portId()
        );
        assertTrue(ExternalIntegrationBatchDelegate
                .validateCollectedOutputAgainstPort(port, excessive, 0L)
                .contains("maximum"));
    }

    @Test
    void customMaterialDispositionMustPreserveResourceAndReservationLimit() {
        ReservedMaterial reserved = new ReservedMaterial(
                "input",
                IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)),
                2L,
                InputConsumption.consumed()
        );
        MaterialDisposition wrongResource = new MaterialDisposition(
                new ReservedMaterial(
                        "input",
                        IntegrationResourceKey.item(new ItemStack(Items.STICK, 2)),
                        2L,
                        InputConsumption.consumed()
                ),
                MaterialOutcome.RECOVERED
        );
        assertTrue(ExternalIntegrationBatchDelegate
                .validateMaterialDispositionAgainstReservation(
                        reserved, wrongResource, 0L)
                .contains("identity"));

        MaterialDisposition excessive = new MaterialDisposition(
                new ReservedMaterial(
                        "input",
                        reserved.resource(),
                        3L,
                        reserved.consumption()
                ),
                MaterialOutcome.RECOVERED
        );
        assertTrue(ExternalIntegrationBatchDelegate
                .validateMaterialDispositionAgainstReservation(
                        reserved, excessive, 0L)
                .contains("exceeds"));
    }

    @Test
    void uncertainCustomCleanupDoesNotBecomeRefundable()
            throws ReflectiveOperationException {
        RecipeView view = recipeView(
                resource("cleanup_recipe"), resource("cleanup_process"));
        MaterialRequirement input = view.materials().get(0);
        ReservedMaterial reserved = new ReservedMaterial(
                input.entryId().toString(),
                IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)),
                2L,
                input.consumption()
        );
        RunningOperation operation = mock(RunningOperation.class);
        when(operation.onFailure(any(), any())).thenReturn(
                new OperationCleanupResult(
                        false,
                        List.of(new MaterialDisposition(
                                reserved, MaterialOutcome.UNCERTAIN)),
                        List.of(),
                        List.of()
                )
        );
        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(
                        new DefaultRSIIntegrationApi());
        setField(delegate, "runningOperation", operation);
        setField(delegate, "customMaterials",
                new StubReservedMaterials(List.of(reserved)));
        setField(delegate, "operationStartContext",
                new OperationStartContext(
                        mock(ServerPlayer.class),
                        ExtractionLedger.external(),
                        OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                        MaterialPlan.none(),
                        List.of(),
                        null,
                        null,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        1
                ));

        Method clear = ExternalIntegrationBatchDelegate.class
                .getDeclaredMethod(
                        "clearCustomOperation", ServerPlayer.class);
        clear.setAccessible(true);
        clear.invoke(delegate, (ServerPlayer) null);

        assertNull(delegate.failureRecoveredInputs());
        assertEquals(false,
                delegate.physicalFailureCleanupCompleted());
    }

    @Test
    void completeCustomCleanupRecordsOnlyValidatedRecoveredMaterials()
            throws ReflectiveOperationException {
        RecipeView view = recipeView(
                resource("complete_cleanup_recipe"),
                resource("complete_cleanup_process"));
        MaterialRequirement input = view.materials().get(0);
        ReservedMaterial reserved = new ReservedMaterial(
                input.entryId().toString(),
                IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)),
                2L,
                input.consumption()
        );
        RunningOperation operation = mock(RunningOperation.class);
        when(operation.onFailure(any(), any())).thenReturn(
                new OperationCleanupResult(
                        true,
                        List.of(new MaterialDisposition(
                                reserved, MaterialOutcome.RECOVERED)),
                        List.of(),
                        List.of()
                )
        );
        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(
                        new DefaultRSIIntegrationApi());
        setField(delegate, "runningOperation", operation);
        setField(delegate, "customMaterials",
                new StubReservedMaterials(List.of(reserved)));
        setField(delegate, "operationStartContext",
                new OperationStartContext(
                        mock(ServerPlayer.class),
                        ExtractionLedger.external(),
                        OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                        MaterialPlan.none(),
                        List.of(),
                        null,
                        null,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        1
                ));

        Method clear = ExternalIntegrationBatchDelegate.class
                .getDeclaredMethod(
                        "clearCustomOperation", ServerPlayer.class);
        clear.setAccessible(true);
        clear.invoke(delegate, (ServerPlayer) null);

        List<ItemStack> recovered = delegate.failureRecoveredInputs();
        assertEquals(1, recovered.size());
        assertEquals(Items.DIAMOND, recovered.get(0).getItem());
        assertEquals(2, recovered.get(0).getCount());
    }

    @Test
    void customWorkForwardsActualProgressWithoutUsingPollingRevision() throws ReflectiveOperationException {
        ServerLevel level = mock(ServerLevel.class);
        ResourceLocation recipeId = resource("long_work");
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        RunningOperation operation = mock(RunningOperation.class);
        when(operation.snapshot()).thenReturn(mock(OperationSnapshot.class));
        ExternalIntegrationBatchDelegate delegate = new ExternalIntegrationBatchDelegate(new DefaultRSIIntegrationApi());
        setField(delegate, "runningOperation", operation);
        setField(delegate, "recipe", recipe);
        Method observe = ExternalIntegrationBatchDelegate.class.getDeclaredMethod("sampleCustomOperation", ServerLevel.class);
        observe.setAccessible(true);

        when(operation.observe(level)).thenReturn(
                new CraftObservation(LifecyclePhase.WORKING, 7, 100, 1L, recipeId, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 7, 100, 2L, recipeId, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 8, 100, 3L, recipeId, List.of()),
                new CraftObservation(LifecyclePhase.WAITING_FOR_MACHINE, 9, 100, 4L, recipeId, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 10, 100, 5L, null, List.of()),
                new CraftObservation(LifecyclePhase.WORKING, 11, 100, 6L, resource("another_recipe"), List.of()));
        assertEquals(7L, ((MachineOperation.CraftObservation) observe.invoke(delegate, level)).completedWork());
        assertEquals(7L, ((MachineOperation.CraftObservation) observe.invoke(delegate, level)).completedWork());
        assertEquals(8L, ((MachineOperation.CraftObservation) observe.invoke(delegate, level)).completedWork());
        assertEquals(0L, ((MachineOperation.CraftObservation) observe.invoke(delegate, level)).completedWork());
        assertEquals(0L, ((MachineOperation.CraftObservation) observe.invoke(delegate, level)).completedWork());
        assertEquals(MachineOperation.CraftPhase.FAILED,
                ((MachineOperation.CraftObservation) observe.invoke(delegate, level)).phase());
    }

    @Test
    void customCollectionAccumulatesPartialSequencesBeforeCompletion()
            throws ReflectiveOperationException {
        RecipeView view = recipeView(
                resource("partial_recipe"), resource("partial_process"));
        MaterialRequirement input = view.materials().get(0);
        OutputDeclaration output = view.outputs().get(0);
        ReservedMaterial reserved = new ReservedMaterial(
                input.entryId().toString(),
                IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)),
                2L,
                input.consumption()
        );
        ServerPlayer player = mock(ServerPlayer.class);
        RunningOperation operation = mock(RunningOperation.class);
        when(operation.collect(player)).thenReturn(
                new OperationCollection(
                        1L,
                        List.of(new CollectedOutput(
                                output.resource(),
                                1L,
                                output.outputKind(),
                                output.portId()
                        )),
                        List.of(),
                        false,
                        List.of()
                ),
                new OperationCollection(
                        2L,
                        List.of(),
                        List.of(new MaterialDisposition(
                                reserved,
                                MaterialOutcome.CONSUMED
                        )),
                        true,
                        List.of()
                )
        );
        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(
                        new DefaultRSIIntegrationApi());
        setField(delegate, "runningOperation", operation);
        setField(delegate, "customMaterials",
                new StubReservedMaterials(List.of(reserved)));
        setField(delegate, "recipeView", view);
        setField(delegate, "executionKind", RecipeExecutionKind.CUSTOM);
        setField(delegate, "executionPlan", customPlan(
                view,
                List.of(),
                List.of(outputPort(output))
        ));
        setField(delegate, "operationStartContext",
                new OperationStartContext(
                        player,
                        ExtractionLedger.external(),
                        OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                        MaterialPlan.none(),
                        List.of(),
                        null,
                        null,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        1
                ));

        Method collectStep = ExternalIntegrationBatchDelegate.class
                .getDeclaredMethod("collectCustomStep");
        collectStep.setAccessible(true);
        assertNull(collectStep.invoke(delegate));
        assertNull(collectStep.invoke(delegate));
        assertEquals(true, getField(
                delegate, "customCollectionComplete"));

        List<ItemStack> results = delegate.outputSource().collectFinal(player).stacks();
        assertEquals(1, results.size());
        assertEquals(Items.STICK, results.get(0).getItem());
        assertEquals(1, results.get(0).getCount());
    }

    @Test
    void successfulCustomSnapshotIsWrittenToTheOperationJournal()
            throws ReflectiveOperationException {
        RecipeView view = recipeView(
                resource("persist_recipe"), resource("persist_process"));
        MaterialRequirement input = view.materials().get(0);
        OutputDeclaration output = view.outputs().get(0);
        ReservedMaterial reserved = new ReservedMaterial(
                input.entryId().toString(),
                IntegrationResourceKey.item(new ItemStack(Items.DIAMOND, 2)),
                2L,
                input.consumption()
        );
        ExecutionPlan plan = customPlan(
                view,
                List.of(),
                List.of(outputPort(output))
        );
        OperationSnapshot snapshot = new OperationSnapshot(
                LifecyclePhase.WORKING,
                4L,
                new CompoundTag()
        );
        RunningOperation operation = mock(RunningOperation.class);
        when(operation.snapshot()).thenReturn(snapshot);
        ServerPlayer player = mock(ServerPlayer.class);
        UUID ownerId = UUID.randomUUID();
        when(player.getUUID()).thenReturn(ownerId);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerLevel level = mock(ServerLevel.class);
        DimensionDataStorage storage =
                mock(DimensionDataStorage.class);
        ExternalOperationJournal journal =
                new ExternalOperationJournal();
        when(level.getServer()).thenReturn(server);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getGameTime()).thenReturn(40L);
        when(server.overworld()).thenReturn(level);
        when(storage.computeIfAbsent(
                any(), any(), anyString())).thenReturn(journal);
        when(level.getDataStorage()).thenReturn(storage);

        Recipe<?> liveRecipe = mock(Recipe.class);
        when(liveRecipe.getId()).thenReturn(view.recipeId());
        RecipeIntegration<?> recipeIntegration =
                mock(RecipeIntegration.class);
        when(recipeIntegration.id()).thenReturn(
                plan.recipeIntegrationId());
        MachineIntegration machineIntegration =
                mock(MachineIntegration.class);
        when(machineIntegration.id()).thenReturn(
                plan.machineIntegrationId());
        RecipeExecutionIntegration executionIntegration =
                mock(RecipeExecutionIntegration.class);
        when(executionIntegration.id()).thenReturn(
                plan.executionIntegrationId());
        MachineDescriptor descriptor = new MachineDescriptor(
                plan.machineId(),
                plan.descriptorRevision(),
                Set.of(view.processId()),
                List.of(),
                List.of(),
                List.of(),
                MachineExecutionMode.CUSTOM,
                false,
                ConcurrencyCapabilities.unknown(),
                new SupportScope(List.of(), List.of(), false),
                false
        );
        ExternalIntegrationBatchDelegate delegate =
                new ExternalIntegrationBatchDelegate(
                        new DefaultRSIIntegrationApi());
        setField(delegate, "level", level);
        setField(delegate, "machinePos", BlockPos.ZERO);
        setField(delegate, "recipe", liveRecipe);
        setField(delegate, "recipeIntegration", recipeIntegration);
        setField(delegate, "machineIntegration", machineIntegration);
        setField(delegate, "executionIntegration", executionIntegration);
        setField(delegate, "executionKind", RecipeExecutionKind.CUSTOM);
        setField(delegate, "executionPlan", plan);
        setField(delegate, "runningOperation", operation);
        setField(delegate, "recipeView", view);
        setField(delegate, "descriptor", descriptor);
        setField(delegate, "customMaterials",
                new StubReservedMaterials(List.of(reserved)));
        setField(delegate, "customOwnerId", ownerId);
        delegate.setMachineDim(Level.OVERWORLD.location());
        setField(delegate, "recipeRevision",
                plan.recipeRevision());
        setField(delegate, "operationStartContext",
                new OperationStartContext(
                        player,
                        ExtractionLedger.external(),
                        OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                        MaterialPlan.none(),
                        List.of(),
                        null,
                        null,
                        plan.operationId(),
                        plan.operationId(),
                        1
                ));

        Method capture = ExternalIntegrationBatchDelegate.class
                .getDeclaredMethod("captureCustomSnapshot");
        capture.setAccessible(true);
        capture.invoke(delegate);

        ExternalOperationJournal.Entry stored =
                journal.find(plan.operationId());
        assertTrue(stored != null);
        assertEquals(snapshot, stored.snapshot());
        assertEquals(
                ExternalOperationJournal.State.ACTIVE,
                stored.state());
    }

    private static ExecutionPlan customPlan(
            RecipeView view,
            List<InputRoute> inputs,
            List<OutputPort> outputs
    ) {
        return customPlan(view, inputs, List.of(), outputs);
    }

    private static ExecutionPlan customPlan(
            RecipeView view,
            List<InputRoute> inputs,
            List<FluidRoute> fluids,
            List<OutputPort> outputs
    ) {
        return new ExecutionPlan(
                UUID.randomUUID(),
                view.recipeId(),
                resource("machine"),
                resource("recipe_integration"),
                resource("machine_integration"),
                resource("execution_integration"),
                1L,
                1L,
                view.definitionFingerprint(),
                "descriptor",
                inputs,
                fluids,
                List.of(),
                20,
                outputs,
                new SupportScope(List.of(), List.of(), false),
                ConcurrencyCapabilities.unknown()
        );
    }

    private static OutputPort outputPort(OutputDeclaration output) {
        return new OutputPort(
                output.portId(),
                output.outputGroup(),
                output.resource(),
                output.amount(),
                output.outputKind(),
                output.probability(),
                output.dynamicIdentity(),
                output.targetProducing(),
                output.sourceInputEntryId()
        );
    }

    private record StubReservedMaterials(
            List<ReservedMaterial> materials
    ) implements ReservedMaterialView {
        @Override
        public Optional<ReservedMaterial> find(String entryId) {
            return materials.stream()
                    .filter(material -> material.entryId().equals(entryId))
                    .findFirst();
        }
    }

    private static void setField(
            Object target,
            String name,
            Object value
    ) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(
            Object target,
            String name
    ) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static OperationStartContext.ReservedMaterial reservedDiamond(String name) {
        return new OperationStartContext.ReservedMaterial(resource(name).toString(), new ItemStack(Items.DIAMOND, 2));
    }

    private static boolean startWithDiamond(ExternalIntegrationBatchDelegate delegate, ServerPlayer player) {
        return delegate.machineOperation().start(OperationStartContext.chainReserved(player, ExtractionLedger.external(),
                delegate.materialPlan(), List.of(reservedDiamond("input")), null));
    }

    private static RecipeView recipeView(
            ResourceLocation recipeId,
            ResourceLocation processId
    ) {
        IntegrationResourceKey diamond = new IntegrationResourceKey(
                IntegrationResourceKey.ResourceKind.ITEM,
                BuiltInRegistries.ITEM.getKey(Items.DIAMOND),
                new CompoundTag()
        );
        MaterialRequirement input = new MaterialRequirement(
                resource("input"),
                new ItemIngredientView(
                        List.of(new ItemAlternative(diamond)),
                        ResourceMatchMode.ANY_IDENTITY
                ),
                2L,
                InputConsumption.consumed(),
                "ingredients",
                0,
                true
        );
        OutputDeclaration output = new OutputDeclaration(
                resource("output"),
                "output",
                new IntegrationResourceKey(
                        IntegrationResourceKey.ResourceKind.ITEM,
                        BuiltInRegistries.ITEM.getKey(Items.STICK),
                        new CompoundTag()
                ),
                OutputAmount.exactly(1L),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                false,
                null
        );
        return new RecipeView(
                recipeId,
                processId,
                List.of(input),
                List.of(),
                List.of(output),
                new RecipeFlags(
                        true, false, true, false,
                        false, true, true)
        );
    }

    private static RecipeView recipeViewWithRepeatedInputs(
            ResourceLocation recipeId,
            ResourceLocation processId
    ) {
        RecipeView base = recipeView(recipeId, processId);
        MaterialRequirement template = base.materials().get(0);
        MaterialRequirement first = new MaterialRequirement(
                resource("input/0"),
                template.ingredient(),
                1L,
                template.consumption(),
                template.inputGroup(),
                0,
                true
        );
        MaterialRequirement second = new MaterialRequirement(
                resource("input/1"),
                template.ingredient(),
                1L,
                template.consumption(),
                template.inputGroup(),
                1,
                true
        );
        return new RecipeView(
                recipeId,
                processId,
                List.of(first, second),
                base.fluids(),
                base.outputs(),
                base.flags()
        );
    }

    private static void setServer(ServerPlayer player, MinecraftServer server) {
        try {
            var field = ServerPlayer.class.getField("server");
            field.setAccessible(true);
            field.set(player, server);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static ResourceLocation resource(String path) {
        return new ResourceLocation("test", path);
    }

    private record StubRecipeIntegration(RecipeView view)
            implements RecipeIntegration<Recipe<?>> {
        @Override
        public ResourceLocation id() {
            return resource("recipe_integration");
        }

        @Override
        public boolean supports(Recipe<?> recipe) {
            return true;
        }

        @Override
        public RecipeInspectionResult inspect(
                RecipeContext context,
                Recipe<?> recipe
        ) {
            return new RecipeInspectionResult(view, List.of());
        }

        @Override
        public RecipeExecutionKind executionKind() {
            return RecipeExecutionKind.STANDARD_IO;
        }
    }

    private static final class StubMachineIntegration
            implements MachineIntegration {
        private final ResourceLocation processId;
        private final boolean directionalOutput;
        private long revision = 1L;
        private MachineExecutionMode executionMode = MachineExecutionMode.IMMEDIATE_ON_INSERT;
        private MachineStateProvider stateProvider;
        private IItemHandler internalItemHandler;

        private StubMachineIntegration(ResourceLocation processId) {
            this(processId, false);
        }

        private StubMachineIntegration(
                ResourceLocation processId,
                boolean directionalOutput
        ) {
            this.processId = processId;
            this.directionalOutput = directionalOutput;
        }

        private StubMachineIntegration withInternalItemHandler(
                IItemHandler handler
        ) {
            this.internalItemHandler = handler;
            return this;
        }

        @Override
        public ResourceLocation id() {
            return resource("machine_integration");
        }

        @Override
        public List<MachineBinding> bindings() {
            return List.of(MachineBinding.blocks(
                    Set.of(processId),
                    true,
                    resource("machine")
            ));
        }

        @Override
        public boolean supports(BlockEntity blockEntity) {
            return true;
        }

        @Override
        public MachineDescriptorResult describe(
                MachineContext context,
                BlockEntity blockEntity
        ) {
            return MachineDescriptorResult.ready(new MachineDescriptor(
                    resource("machine"),
                    revision,
                    Set.of(processId),
                    List.of(
                            new MachineItemPort(
                                    "input",
                                    0,
                                    null,
                                    InputOutputAccess.INPUT,
                                    internalItemHandler != null
                                            ? ItemPortAccess.MACHINE_INVENTORY
                                            : ItemPortAccess.CONTAINER,
                                    "ingredients",
                                    null,
                                    64
                            ),
                            new MachineItemPort(
                                    "output",
                                    1,
                                    internalItemHandler != null
                                            ? null
                                            : directionalOutput
                                            ? Direction.DOWN : null,
                                    InputOutputAccess.OUTPUT,
                                    internalItemHandler != null
                                            ? ItemPortAccess.MACHINE_INVENTORY
                                            : directionalOutput
                                            ? ItemPortAccess.ITEM_HANDLER
                                            : ItemPortAccess.CONTAINER,
                                    null,
                                    "output",
                                    64
                            ),
                            new MachineItemPort(
                                    "fallback_input",
                                    2,
                                    null,
                                    InputOutputAccess.INPUT,
                                    internalItemHandler != null
                                            ? ItemPortAccess.MACHINE_INVENTORY
                                            : ItemPortAccess.CONTAINER,
                                    null,
                                    null,
                                    64
                            )
                    ),
                    List.of(),
                    List.of(),
                    executionMode,
                    false,
                    ConcurrencyCapabilities.machineSlot(),
                    new SupportScope(
                            List.of(new BlockPos(1, 0, 0)),
                            List.of(new BlockPos(0, 1, 0)),
                            true
                    ),
                    false
            ));
        }

        @Override
        public Optional<IItemHandler> internalItemHandler(
                MachineContext context,
                BlockEntity blockEntity
        ) {
            return Optional.ofNullable(internalItemHandler);
        }

        @Override
        public Optional<MachineStateProvider> stateProvider() {
            return Optional.ofNullable(stateProvider);
        }
    }
}
