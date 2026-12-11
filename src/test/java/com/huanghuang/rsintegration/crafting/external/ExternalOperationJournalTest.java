package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.DefaultRSIIntegrationApi;
import com.huanghuang.rsintegration.api.RSIIntegrationApi;
import com.huanghuang.rsintegration.api.RegistrationOptions;
import com.huanghuang.rsintegration.api.execution.CraftObservation;
import com.huanghuang.rsintegration.api.execution.ExecutionResult;
import com.huanghuang.rsintegration.api.execution.OperationCleanupResult;
import com.huanghuang.rsintegration.api.execution.OperationCollection;
import com.huanghuang.rsintegration.api.execution.RecipeExecutionIntegration;
import com.huanghuang.rsintegration.api.execution.RunningOperation;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.execution.EnergyRoute;
import com.huanghuang.rsintegration.api.execution.ExecutionPlan;
import com.huanghuang.rsintegration.api.execution.FluidRoute;
import com.huanghuang.rsintegration.api.execution.InputRoute;
import com.huanghuang.rsintegration.api.execution.LifecyclePhase;
import com.huanghuang.rsintegration.api.execution.MaterialDisposition;
import com.huanghuang.rsintegration.api.execution.MaterialOutcome;
import com.huanghuang.rsintegration.api.execution.OperationSnapshot;
import com.huanghuang.rsintegration.api.execution.OutputPort;
import com.huanghuang.rsintegration.api.execution.ReservedMaterial;
import com.huanghuang.rsintegration.api.machine.ConcurrencyCapabilities;
import com.huanghuang.rsintegration.api.machine.MachineDescriptor;
import com.huanghuang.rsintegration.api.machine.MachineDescriptorResult;
import com.huanghuang.rsintegration.api.machine.MachineExecutionMode;
import com.huanghuang.rsintegration.api.machine.MachineIntegration;
import com.huanghuang.rsintegration.api.machine.MachineBinding;
import com.huanghuang.rsintegration.api.machine.SupportScope;
import com.huanghuang.rsintegration.api.recipe.InputConsumption;
import com.huanghuang.rsintegration.api.recipe.OutputAmount;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.api.recipe.OutputDeclaration;
import com.huanghuang.rsintegration.api.recipe.OutputProbability;
import com.huanghuang.rsintegration.api.recipe.RecipeExecutionKind;
import com.huanghuang.rsintegration.api.recipe.RecipeFlags;
import com.huanghuang.rsintegration.api.recipe.RecipeInspectionResult;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.eq;

class ExternalOperationJournalTest extends BootstrapTest {
    @Test
    void journalRoundTripsPlanSnapshotOutputsAndDispositions() {
        UUID owner = UUID.randomUUID();
        UUID transaction = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        ResourceLocation recipeId = resource("recipe");
        ResourceLocation machineId = resource("machine");
        ResourceLocation recipeIntegrationId =
                resource("recipe_integration");
        ResourceLocation machineIntegrationId =
                resource("machine_integration");
        ResourceLocation executionIntegrationId =
                resource("execution_integration");
        OutputPort output = new OutputPort(
                resource("output"),
                "outputs",
                IntegrationResourceKey.item(
                        new ItemStack(Items.STICK, 1)),
                new OutputAmount(1L, 2L),
                OutputKind.PRIMARY,
                OutputProbability.probabilistic(
                        0.5D, 2, "roll"),
                false,
                false,
                null
        );
        ExecutionPlan plan = new ExecutionPlan(
                operationId,
                recipeId,
                machineId,
                recipeIntegrationId,
                machineIntegrationId,
                executionIntegrationId,
                7L,
                9L,
                "v1:recipe",
                "v1:descriptor",
                List.of(new InputRoute(
                        "item", 2, "items", 4L)),
                List.of(new FluidRoute(
                        "fluid", 1, "fluids", 500L)),
                List.of(new EnergyRoute("forge:energy", 400L)),
                20,
                List.of(output),
                new SupportScope(
                        List.of(new BlockPos(1, 0, 0)),
                        List.of(new BlockPos(0, 1, 0)),
                        false
                ),
                new ConcurrencyCapabilities(
                        ConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                        ConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                        ConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                        ConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                        ConcurrencyCapabilities.PreparationContract.RETRY_SAFE
                )
        );
        IntegrationResourceKey diamond = IntegrationResourceKey.item(
                new ItemStack(Items.DIAMOND, 1));
        IntegrationResourceKey water = IntegrationResourceKey.fluid(
                new FluidStack(Fluids.WATER, 1));
        ReservedMaterial itemReservation = new ReservedMaterial(
                "item",
                diamond,
                4L,
                InputConsumption.durability(3)
        );
        ReservedMaterial fluidReservation = new ReservedMaterial(
                "fluid",
                water,
                500L,
                InputConsumption.fuelWithReturnedContainer(
                        200L, resource("output"))
        );
        OperationSnapshot snapshot = new OperationSnapshot(
                LifecyclePhase.WORKING,
                3L,
                snapshotState()
        );
        CollectedOutput collected = new CollectedOutput(
                IntegrationResourceKey.item(
                        new ItemStack(Items.STICK, 1)),
                1L,
                OutputKind.PRIMARY,
                output.portId()
        );
        MaterialDisposition disposition = new MaterialDisposition(
                itemReservation,
                MaterialOutcome.CONSUMED
        );
        ExternalOperationJournal.Entry entry =
                new ExternalOperationJournal.Entry(
                        owner,
                        transaction,
                        operationId,
                        2,
                        recipeId,
                        resource("overworld"),
                        new BlockPos(4, 64, -8),
                        recipeIntegrationId,
                        machineIntegrationId,
                        executionIntegrationId,
                        7L,
                        9L,
                        "v1:recipe",
                        "v1:descriptor",
                        plan,
                        List.of(itemReservation, fluidReservation),
                        ExternalOperationJournal.State.ACTIVE,
                        100L,
                        "working",
                        snapshot,
                        List.of(collected),
                        List.of(disposition),
                        false
                );

        ExternalOperationJournal journal =
                new ExternalOperationJournal();
        journal.put(entry);
        CompoundTag saved = journal.save(new CompoundTag());
        ExternalOperationJournal loaded =
                new ExternalOperationJournal(saved);

        assertEquals(entry, loaded.find(operationId));
        assertEquals(1, loaded.recoverableEntries().size());
        assertEquals(snapshot, loaded.find(operationId).snapshot());
    }

    @Test
    void markerOnlyFluidAndMissingIdentityStillRoundTrip() {
        IntegrationResourceKey missingFluid =
                new IntegrationResourceKey(
                        IntegrationResourceKey.ResourceKind.FLUID,
                        new ResourceLocation("missingmod", "not_registered"),
                        new CompoundTag()
                );
        ExternalOperationJournal.Entry entry = minimalEntry(
                missingFluid, ExternalOperationJournal.State.UNCERTAIN);
        ExternalOperationJournal journal =
                new ExternalOperationJournal();
        journal.put(entry);
        CompoundTag saved = journal.save(new CompoundTag());
        ExternalOperationJournal loaded =
                new ExternalOperationJournal(saved);

        ExternalOperationJournal.Entry restored =
                loaded.find(entry.operationId());
        assertEquals(missingFluid,
                restored.reservedMaterials().get(0).resource());
        assertEquals(ExternalOperationJournal.State.UNCERTAIN,
                restored.state());
        assertTrue(loaded.recoverableEntries().isEmpty());
    }

    @Test
    void recoveryLifecycleAcceptsAnEmptyJournal() {
        MinecraftServer server = mock(MinecraftServer.class);
        ServerLevel level = mock(ServerLevel.class);
        DimensionDataStorage storage =
                mock(DimensionDataStorage.class);
        ExternalOperationJournal journal =
                new ExternalOperationJournal();
        when(server.overworld()).thenReturn(level);
        when(level.getDataStorage()).thenReturn(storage);
        when(storage.computeIfAbsent(
                any(), any(), anyString())).thenReturn(journal);

        ExternalOperationRecoveryService.serverStarted(server);
        ExternalOperationRecoveryService.tick(server);
        ExternalOperationRecoveryService.serverStopping(server);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resumedOperationPersistsDeliveryBeforeSettlementAndFinishesOnce(boolean failed) {
        var fixture = recoveryFixture();
        var events = new ArrayList<String>();
        var operation = fixture.operation();
        var plan = fixture.entry().plan();
        var output = plan.outputPorts().get(0);
        var collected = new CollectedOutput(output.resource(), 1L, output.outputKind(), output.portId());
        when(operation.observe(fixture.env().level())).thenReturn(new CraftObservation(
                failed ? LifecyclePhase.FAILED : LifecyclePhase.READY_TO_COLLECT,
                1, 1, 1L, plan.recipeId(), List.of()));
        when(operation.collect(fixture.env().player())).thenAnswer(call -> {
            assertEquals(ExternalOperationJournal.State.ACTIVE, fixture.current().state());
            events.add("collect");
            return new OperationCollection(1L, List.of(collected), List.of(), true, List.of());
        });
        when(operation.onFailure(any(), eq(fixture.env().player()))).thenAnswer(call -> {
            assertEquals(ExternalOperationJournal.State.ACTIVE, fixture.current().state());
            events.add("cleanup");
            return new OperationCleanupResult(true, List.of(), List.of(collected), List.of());
        });
        doAnswer(call -> {
            assertEquals(ExternalOperationJournal.State.DELIVERING, fixture.current().state());
            assertEquals(!failed, fixture.current().collectionComplete());
            assertEquals(failed ? 0 : 1, fixture.current().collectedOutputs().size());
            assertEquals(1, fixture.env().inventory().countItem(Items.STICK),
                    "结算回调前应已交付实物");
            events.add("settled");
            return null;
        }).when(operation).onSettled(fixture.env().player());

        try (var api = mockStatic(RSIIntegrationApi.class)) {
            api.when(RSIIntegrationApi::get).thenReturn(Optional.of(fixture.api()));
            try {
                ExternalOperationRecoveryService.serverStarted(fixture.env().server());
                ExternalOperationRecoveryService.tick(fixture.env().server());
                assertEquals(ExternalOperationJournal.State.ACTIVE, fixture.current().state());
                ExternalOperationRecoveryService.tick(fixture.env().server());
                assertEquals(failed ? ExternalOperationJournal.State.FAILED : ExternalOperationJournal.State.COMPLETED,
                        fixture.current().state());
                assertEquals(List.of(failed ? "cleanup" : "collect", "settled"), events);
                for (int i = 0; i < 3; i++) ExternalOperationRecoveryService.tick(fixture.env().server());
                verify(operation, times(1)).onSettled(fixture.env().player());
                assertEquals(1, fixture.env().inventory().countItem(Items.STICK));
            } finally {
                ExternalOperationRecoveryService.serverStopping(fixture.env().server());
            }
        }
    }

    @Test
    void settlementExceptionMarksUncertainAndDoesNotRedeliver() {
        var fixture = recoveryFixture();
        when(fixture.operation().observe(fixture.env().level())).thenReturn(new CraftObservation(
                LifecyclePhase.FAILED, 0, 1, 1L, fixture.entry().recipeId(), List.of()));
        var port = fixture.entry().plan().outputPorts().get(0);
        when(fixture.operation().onFailure(any(), any())).thenReturn(new OperationCleanupResult(
                true, List.of(), List.of(new CollectedOutput(port.resource(), 1L,
                port.outputKind(), port.portId())), List.of()));
        doAnswer(call -> { throw new IllegalStateException("结算失败"); })
                .when(fixture.operation()).onSettled(fixture.env().player());
        try (var api = mockStatic(RSIIntegrationApi.class)) {
            api.when(RSIIntegrationApi::get).thenReturn(Optional.of(fixture.api()));
            try {
                ExternalOperationRecoveryService.serverStarted(fixture.env().server());
                for (int i = 0; i < 5; i++) ExternalOperationRecoveryService.tick(fixture.env().server());
                assertEquals(ExternalOperationJournal.State.UNCERTAIN, fixture.current().state());
                assertEquals(1, fixture.env().inventory().countItem(Items.STICK));
                verify(fixture.operation(), times(1)).onSettled(fixture.env().player());
            } finally {
                ExternalOperationRecoveryService.serverStopping(fixture.env().server());
            }
        }
    }

    @Test
    void partialCollectionPersistsBeforeDeliveryAndIgnoresRepeatedSequence() {
        var fixture = recoveryFixture();
        var operation = fixture.operation();
        var port = fixture.entry().plan().outputPorts().get(0);
        var first = new OperationCollection(1L, List.of(new CollectedOutput(
                port.resource(), 1L, port.outputKind(), port.portId())), List.of(), false, List.of());
        when(operation.observe(fixture.env().level())).thenReturn(new CraftObservation(
                LifecyclePhase.READY_TO_COLLECT, 1, 1, 1L, fixture.entry().recipeId(), List.of()));
        when(operation.collect(fixture.env().player())).thenReturn(first, first,
                new OperationCollection(2L, List.of(), List.of(), true, List.of()));
        when(operation.snapshot()).thenReturn(fixture.entry().snapshot(),
                new OperationSnapshot(LifecyclePhase.COLLECTING, 1L, new CompoundTag()),
                new OperationSnapshot(LifecyclePhase.SUCCEEDED, 2L, new CompoundTag()));
        try (var api = mockStatic(RSIIntegrationApi.class)) {
            api.when(RSIIntegrationApi::get).thenReturn(Optional.of(fixture.api()));
            try {
                ExternalOperationRecoveryService.serverStarted(fixture.env().server());
                ExternalOperationRecoveryService.tick(fixture.env().server());
                ExternalOperationRecoveryService.tick(fixture.env().server());
                assertEquals(1L, fixture.current().snapshot().collectionSequence());
                assertEquals(1, fixture.current().collectedOutputs().size());
                assertEquals(0, fixture.env().inventory().countItem(Items.STICK));
                ExternalOperationRecoveryService.tick(fixture.env().server());
                assertEquals(1, fixture.current().collectedOutputs().size(), "重复序列不能重复累加产出");
                ExternalOperationRecoveryService.tick(fixture.env().server());
                assertEquals(ExternalOperationJournal.State.COMPLETED, fixture.current().state());
                assertEquals(2L, fixture.current().snapshot().collectionSequence());
                assertEquals(1, fixture.env().inventory().countItem(Items.STICK));
                verify(operation, times(1)).onSettled(fixture.env().player());
            } finally {
                ExternalOperationRecoveryService.serverStopping(fixture.env().server());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static RecoveryFixture recoveryFixture() {
        var env = RsiTestKit.mockEnv().withOverworld().withBlockEntity(BlockPos.ZERO, mock(BlockEntity.class));
        var players = mock(PlayerList.class);
        when(env.server().getPlayerList()).thenReturn(players);
        when(players.getPlayer(env.playerId())).thenReturn(env.player());
        var journal = new ExternalOperationJournal();
        var storage = mock(DimensionDataStorage.class);
        when(env.level().getDataStorage()).thenReturn(storage);
        when(storage.computeIfAbsent(any(), any(), anyString())).thenReturn(journal);
        var port = new OutputPort(resource("output"), "outputs",
                IntegrationResourceKey.item(new ItemStack(Items.STICK)), OutputAmount.exactly(1L),
                OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null);
        var view = new RecipeView(resource("recipe"), resource("process"), List.of(), List.of(),
                List.of(new OutputDeclaration(port.portId(),
                        port.outputGroup(), port.resource(), port.amount(), port.outputKind(),
                        port.probability(), false, false, null)),
                new RecipeFlags(true, false, true, false, false, true, true));
        var descriptor = new MachineDescriptor(resource("machine"), 1L, Set.of(view.processId()),
                List.of(), List.of(), List.of(), MachineExecutionMode.CUSTOM, false,
                ConcurrencyCapabilities.unknown(), new SupportScope(List.of(), List.of(), false), false);
        var plan = new ExecutionPlan(UUID.randomUUID(), view.recipeId(), descriptor.machineId(),
                resource("recipe_integration"), resource("machine_integration"), resource("execution_integration"),
                1L, 1L, view.definitionFingerprint(), descriptor.descriptorFingerprint(),
                List.of(), List.of(), List.of(), 1, List.of(port),
                descriptor.supportScope(), descriptor.concurrency());
        var snapshot = new OperationSnapshot(LifecyclePhase.WORKING, 0L, new CompoundTag());
        var entry = new ExternalOperationJournal.Entry(env.playerId(), UUID.randomUUID(), plan.operationId(),
                1, view.recipeId(), Level.OVERWORLD.location(), BlockPos.ZERO, plan.recipeIntegrationId(),
                plan.machineIntegrationId(), plan.executionIntegrationId(), 1L, 1L, plan.recipeFingerprint(),
                plan.descriptorFingerprint(), plan, List.of(), ExternalOperationJournal.State.ACTIVE,
                1L, "", snapshot, List.of(), List.of(), false);
        journal.put(entry);
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());
        when(env.recipes().byKey(view.recipeId())).thenAnswer(call -> Optional.of(recipe));
        RecipeIntegration<Recipe<?>> recipes = mock(RecipeIntegration.class);
        when(recipes.id()).thenReturn(plan.recipeIntegrationId());
        when(recipes.supports(any())).thenReturn(true);
        when(recipes.executionKind()).thenReturn(RecipeExecutionKind.CUSTOM);
        when(recipes.inspect(any(), any())).thenReturn(new RecipeInspectionResult(view, List.of()));
        var machines = mock(MachineIntegration.class);
        when(machines.id()).thenReturn(plan.machineIntegrationId());
        when(machines.bindings()).thenReturn(List.of(
                MachineBinding.blocks(Set.of(view.processId()), false, resource("machine"))));
        when(machines.supports(any())).thenReturn(true);
        when(machines.describe(any(), any())).thenReturn(MachineDescriptorResult.ready(descriptor));
        var operation = mock(RunningOperation.class);
        when(operation.snapshot()).thenReturn(snapshot);
        var executions = mock(RecipeExecutionIntegration.class);
        when(executions.id()).thenReturn(plan.executionIntegrationId());
        when(executions.supports(any(), any())).thenReturn(true);
        when(executions.resume(any(), eq(plan), eq(snapshot))).thenReturn(ExecutionResult.started(operation));
        var api = new DefaultRSIIntegrationApi();
        api.beginRegistration();
        var options = new RegistrationOptions(10, Map.of());
        assertTrue(api.registerRecipe(recipes, options).accepted());
        assertTrue(api.registerMachine(machines, options).accepted());
        assertTrue(api.registerExecution(executions, options).accepted());
        api.freezeRegistration();
        return new RecoveryFixture(env, journal, entry, operation, api);
    }

    private record RecoveryFixture(RsiTestKit.MockEnv env, ExternalOperationJournal journal,
                                   ExternalOperationJournal.Entry entry, RunningOperation operation,
                                   DefaultRSIIntegrationApi api) {
        ExternalOperationJournal.Entry current() { return journal.find(entry.operationId()); }
    }

    private static ExternalOperationJournal.Entry minimalEntry(
            IntegrationResourceKey resource,
            ExternalOperationJournal.State state
    ) {
        UUID owner = UUID.randomUUID();
        UUID transaction = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        ResourceLocation recipeId = resource("recipe");
        ResourceLocation machineId = resource("machine");
        ResourceLocation recipeIntegrationId =
                resource("recipe_integration");
        ResourceLocation machineIntegrationId =
                resource("machine_integration");
        ResourceLocation executionIntegrationId =
                resource("execution_integration");
        ExecutionPlan plan = new ExecutionPlan(
                operationId,
                recipeId,
                machineId,
                recipeIntegrationId,
                machineIntegrationId,
                executionIntegrationId,
                1L,
                1L,
                "v1:recipe",
                "v1:descriptor",
                List.of(),
                List.of(),
                List.of(),
                0,
                List.of(),
                new SupportScope(List.of(), List.of(), false),
                ConcurrencyCapabilities.unknown()
        );
        return new ExternalOperationJournal.Entry(
                owner,
                transaction,
                operationId,
                1,
                recipeId,
                resource("overworld"),
                BlockPos.ZERO,
                recipeIntegrationId,
                machineIntegrationId,
                executionIntegrationId,
                1L,
                1L,
                "v1:recipe",
                "v1:descriptor",
                plan,
                List.of(new ReservedMaterial(
                        "fluid",
                        resource,
                        1_000L,
                        InputConsumption.consumed()
                )),
                state,
                1L,
                "",
                new OperationSnapshot(
                        LifecyclePhase.CANCELLING,
                        1L,
                        new CompoundTag()
                ),
                List.of(),
                List.of(),
                false
        );
    }

    private static CompoundTag snapshotState() {
        CompoundTag state = new CompoundTag();
        CompoundTag nested = new CompoundTag();
        nested.putString("phase", "working");
        state.put("machine", nested);
        return state;
    }

    private static ResourceLocation resource(String path) {
        return new ResourceLocation("test", path);
    }
}
