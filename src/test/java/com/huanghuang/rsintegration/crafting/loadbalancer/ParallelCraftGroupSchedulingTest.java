package com.huanghuang.rsintegration.crafting.loadbalancer;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.RepeatedOperationPlan;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OperationId;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParallelCraftGroupSchedulingTest extends BootstrapTest {
    @BeforeAll
    static void initializeMod() {
        DeepPlanningFixture.initializeMod();
        CommentedConfig server = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(server);
        RSIntegrationConfig.SERVER_SPEC.setConfig(server);
    }

    @AfterAll
    static void resetConfig() {
        RSIntegrationConfig.SERVER_SPEC.setConfig(null);
    }

    @Test
    void compatibilityScanStopsAtNbtBoundaryAndIntegerCapacity() {
        IngredientSpec iron = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
        ItemStack tagged = new ItemStack(Items.IRON_INGOT);
        tagged.getOrCreateTag().putString("variant", "other");
        RepeatedOperationPlan repeated = new RepeatedOperationPlan(MaterialPlan.graphSlots(List.of(iron)), 3, List.of(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.IRON_INGOT), tagged));
        assertEquals(2, ParallelCraftGroup.compatibleBatchSize(repeated, 0, 3));
        IngredientSpec huge = new IngredientSpec(iron.ingredient(), Integer.MAX_VALUE);
        var overflow = new RepeatedOperationPlan(MaterialPlan.graphSlots(List.of(huge)), 2,
                List.of(new ItemStack(Items.IRON_INGOT, Integer.MAX_VALUE), new ItemStack(Items.IRON_INGOT, Integer.MAX_VALUE)));
        assertEquals(1, ParallelCraftGroup.compatibleBatchSize(overflow, 0, 2));
    }


    @Test
    void balancedSharesPreferCeilForEarlierWorkers() {
        assertArrayEquals(new int[]{2, 1}, ParallelCraftGroup.balancedShares(3, 2));
        assertArrayEquals(new int[]{1, 1, 1}, ParallelCraftGroup.balancedShares(3, 3));
        assertArrayEquals(new int[]{2, 1, 1}, ParallelCraftGroup.balancedShares(4, 3));
        assertArrayEquals(new int[]{3, 2}, ParallelCraftGroup.balancedShares(5, 2));
        assertArrayEquals(new int[]{3, 3, 2}, ParallelCraftGroup.balancedShares(8, 3));
        assertArrayEquals(new int[]{16, 16, 16, 16}, ParallelCraftGroup.balancedShares(64, 4));
        assertArrayEquals(new int[0], ParallelCraftGroup.balancedShares(0, 3));
        assertArrayEquals(new int[0], ParallelCraftGroup.balancedShares(3, 0));
    }

    @ParameterizedTest
    @CsvSource({"64, 5, 0, 64, 0", "80, 5, 0, 64, 16", "64, 5, 5, 32, 32", "5, 0, 0, 3, 2", "65, 0, -5, 64, 1"})
    void priorityControlsActualDispatchAndReleasesUnusedMachines(int count, int firstRank, int secondRank,
                                                                 int firstBatch, int secondBatch) {
        var first = furnace(1);
        var second = furnace(2);
        var player = Mockito.mock(ServerPlayer.class);
        var primary = Mockito.spy(new TrackingDelegate());
        var backup = Mockito.spy(new TrackingDelegate());
        var buffer = new InputBufferContract(64, List.of(new InputBufferContract.InputSlot("slot:0", 0,
                new ItemStack(Items.RAW_IRON), 1, 64, InputConsumption.consumed())), List.of());
        for (var child : List.of(primary, backup)) {
            Mockito.doReturn(true).when(child).supportsInputBuffer();
            Mockito.doAnswer(call -> buffer.plan(call.getArgument(0))).when(child).inputBufferPlan(Mockito.anyInt());
            Mockito.doAnswer(call -> {
                int total = call.getArgument(0), workers = call.getArgument(1);
                return Math.min(64, (total + workers - 1) / workers);
            }).when(child).preferredParallelBatchSize(Mockito.anyInt(), Mockito.anyInt());
            Mockito.doReturn(true).when(child).start(Mockito.any());
        }
        var input = new IngredientSpec(Ingredient.of(Items.RAW_IRON), 1);
        try (var bindings = Mockito.mockStatic(AltarBindingRegistry.class)) {
            bindings.when(() -> AltarBindingRegistry.machinePriorities(player))
                    .thenReturn(Map.of(key(first), firstRank, key(second), secondRank));
            var group = new ParallelCraftGroup(List.of(first, second), ModType.CUSTOM_GUI,
                    ResourceLocation.parse("test:smelt"), player, count, false, null, null, 2,
                    null, List.of(primary, backup), MaterialAccess.EXTERNAL, MaterialPlan.graphSlots(List.of(input)));
            assertEquals(secondBatch == 0 ? 1 : 2, group.getChildCount());
            assertEquals(secondBatch == 0 ? 1 : 0, backup.preparationReleases);
            group.setCountedOperationMaterials(group.materialBuilder().add(MaterialPlan.graphSlot(0, input),
                    new Pool().add(Origin.INITIAL, new ItemStack(Items.RAW_IRON), count)).build());
            assertTrue(group.start(OperationStartContext.chainReserved(player, ExtractionLedger.external(),
                    MaterialPlan.none(), List.of(), InputBufferPlan.none())));
            assertEquals(count, group.getRunningOperations());
            Mockito.verify(primary).start(Mockito.argThat(ctx -> ctx.buffered()
                    && ctx.inputSlots().get(0).getCount() == firstBatch));
            if (secondBatch > 0) Mockito.verify(backup).start(Mockito.argThat(ctx -> ctx.buffered()
                    && ctx.inputSlots().get(0).getCount() == secondBatch));
            else Mockito.verify(backup, Mockito.never()).start(Mockito.any());
        }
    }

    @Test
    void priorityRespectsEqualPeersCapacityOtherTypesAndMultipleRounds() {
        var machines = List.of(furnace(1), furnace(2), furnace(3));
        var preferences = Map.of(key(machines.get(0)), 5, key(machines.get(1)), 5);
        var full = Mockito.mock(IBatchDelegate.class);
        Mockito.when(full.preferredParallelBatchSize(Mockito.anyInt(), Mockito.eq(1))).thenReturn(64);
        var small = Mockito.mock(IBatchDelegate.class);
        Mockito.when(small.preferredParallelBatchSize(Mockito.anyInt(), Mockito.eq(1))).thenReturn(8);
        int[] shares = ParallelCraftGroup.balancedShares(65, 3);
        MachineWorkShares.prioritize(shares, preferences, machines::get, i -> full);
        assertArrayEquals(new int[]{33, 32, 0}, shares);
        MachineWorkShares.prioritize(shares, preferences, machines::get, i -> i == 0 ? small : full);
        assertArrayEquals(new int[]{8, 57, 0}, shares);
        shares = ParallelCraftGroup.balancedShares(150, 3);
        MachineWorkShares.prioritize(shares, preferences, machines::get, i -> full);
        assertArrayEquals(new int[]{64, 64, 22}, shares);
        shares = ParallelCraftGroup.balancedShares(200, 3);
        MachineWorkShares.prioritize(shares, preferences, machines::get, i -> full);
        assertArrayEquals(new int[]{68, 68, 64}, shares);
        var other = new BoundMachine(machines.get(1).dim(), BlockPos.ZERO, ModType.CUSTOM_GUI, "other");
        shares = ParallelCraftGroup.balancedShares(60, 3);
        MachineWorkShares.prioritize(shares, preferences, i -> i == 1 ? other : machines.get(i), i -> full);
        assertArrayEquals(new int[]{40, 20, 0}, shares);
    }

    @Test
    void dispatchWindowLimitsOneLoadAndExplicitSelectionKeepsItsPlace() {
        var chosen = furnace(1);
        var high = furnace(2);
        var machines = List.of(chosen, high);
        var priorities = Map.of(key(high), 99);
        var full = Mockito.mock(IBatchDelegate.class);
        Mockito.when(full.preferredParallelBatchSize(Mockito.anyInt(), Mockito.eq(1))).thenReturn(64);
        int previous = RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW.get();
        try {
            RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW.set(16);
            var shares = ParallelCraftGroup.balancedShares(23, 2);
            MachineWorkShares.prioritize(shares, priorities, machines::get, i -> full);
            assertArrayEquals(new int[]{16, 7}, shares);
        } finally {
            RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW.set(previous);
        }
    }

    private static BoundMachine furnace(int x) {
        return new BoundMachine(ResourceLocation.parse("minecraft:overworld"), new BlockPos(x, 64, 0),
                ModType.CUSTOM_GUI, "test:furnace");
    }

    private static MachineFavoriteKey key(BoundMachine machine) {
        return new MachineFavoriteKey(machine.dim(), machine.pos(), machine.blockKey());
    }

    @Test
    void waitingDiagnosticsRequireNoProgressAndAreRateLimited() {
        assertFalse(ParallelCraftGroup.shouldReportWait(99, 0, -1));
        assertTrue(ParallelCraftGroup.shouldReportWait(100, 0, -1));
        assertFalse(ParallelCraftGroup.shouldReportWait(699, 0, 100));
        assertTrue(ParallelCraftGroup.shouldReportWait(700, 0, 100));
        assertFalse(ParallelCraftGroup.shouldReportWait(700, 650, 100));
        assertFalse(ParallelCraftGroup.shouldReportWait(700, -1, -1));
    }

    @Test
    void stalledStartIsAbortedAfterTimeout() {
        assertFalse(ParallelCraftGroup.shouldAbortStalledStart(1199, 0, 2, 0));
        assertTrue(ParallelCraftGroup.shouldAbortStalledStart(1200, 0, 2, 0));
        assertFalse(ParallelCraftGroup.shouldAbortStalledStart(1200, 0, 2, 1));
        assertFalse(ParallelCraftGroup.shouldAbortStalledStart(1200, -1, 2, 0));
        assertFalse(ParallelCraftGroup.shouldAbortStalledStart(1200, 0, 0, 0));
    }

    @Test
    void waitingWorkerUsesBoundedBackoffAndCanResetAfterStarting() {
        ParallelCraftGroup.RetryBackoff retry = new ParallelCraftGroup.RetryBackoff();
        assertTrue(retry.ready(0));
        retry.defer(0);
        assertFalse(retry.ready(1));
        assertTrue(retry.ready(2));
        retry.defer(2);
        assertFalse(retry.ready(5));
        assertTrue(retry.ready(6));
        for (int attempt = 0; attempt < 20; attempt++) retry.defer(100);
        assertFalse(retry.ready(119));
        assertTrue(retry.ready(120));
        retry.reset();
        assertTrue(retry.ready(100));
        retry.defer(100);
        assertTrue(retry.ready(102));
    }

    @Test
    void rejectedEarlierCandidatesDoNotConsumeTheSmallOrderWorkerLimit() {
        int ready = 0;
        int inspected = 0;
        for (boolean valid : List.of(false, false, true, true, true)) {
            if (!ParallelCraftGroup.needsMoreWorkers(ready, 2, 2)) break;
            inspected++;
            if (valid) ready++;
        }
        assertEquals(2, ready);
        assertEquals(4, inspected);
        assertFalse(ParallelCraftGroup.needsMoreWorkers(1, 8, 1));
        assertFalse(ParallelCraftGroup.needsMoreWorkers(0, 0, 100));
    }

    @Test
    void reusableWorkerBatchAggregatesConsumablesButNotCatalyst() {
        MaterialPlan materials = MaterialPlan.graphSlots(
                List.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 1,
                                DemandRole.CATALYST),
                        new IngredientSpec(Ingredient.of(Items.CLAY_BALL), 2)));
        RepeatedOperationPlan repeated = new RepeatedOperationPlan(materials, 3,
                List.of(new ItemStack(Items.DIAMOND), new ItemStack(Items.CLAY_BALL, 2),
                        new ItemStack(Items.DIAMOND), new ItemStack(Items.CLAY_BALL, 2),
                        new ItemStack(Items.DIAMOND), new ItemStack(Items.CLAY_BALL, 2)));

        var aggregated = ParallelCraftGroup.aggregateBatchMaterials(
                repeated, List.of(0, 1, 2));
        assertEquals(1, aggregated.get(0).stack().getCount());
        assertEquals(6, aggregated.get(1).stack().getCount());
        assertEquals(1, repeated.materialAt(2, 0).getCount());
    }

    @Test
    void graphReservationKeepsCatalystPerWorkerAndConsumablesPerOperation() {
        IngredientSpec catalyst = new IngredientSpec(
                Ingredient.of(Items.DIAMOND),
                1,
                DemandRole.CATALYST
        );
        IngredientSpec input = new IngredientSpec(
                Ingredient.of(Items.CLAY_BALL),
                1
        );
        IngredientSpec fuel = new IngredientSpec(
                Ingredient.of(Items.COAL),
                1,
                DemandRole.FUEL
        );

        List<IngredientSpec> reservation = ParallelCraftGroup.graphReservationSpecs(
                List.of(catalyst, input, fuel),
                6,
                3
        );

        assertEquals(15, reservation.size());
        assertEquals(3, Collections.frequency(reservation, catalyst));
        assertEquals(6, Collections.frequency(reservation, input));
        assertEquals(6, Collections.frequency(reservation, fuel));
    }

    @Test
    void oneAlchemyWorkerReusesAspectCatalystsAcrossTwoOperations() {
        IngredientSpec copperAspect = new IngredientSpec(
                Ingredient.of(Items.COPPER_INGOT), 1, DemandRole.CATALYST);
        IngredientSpec ironAspect = new IngredientSpec(
                Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CATALYST);
        IngredientSpec input = new IngredientSpec(Ingredient.of(Items.CLAY_BALL), 1);
        List<IngredientSpec> operationSpecs = List.of(
                copperAspect, copperAspect, ironAspect, ironAspect, input);

        List<IngredientSpec> reservation = ParallelCraftGroup.graphReservationSpecs(
                operationSpecs, 2, 1);

        assertEquals(4, reservation.stream()
                .filter(spec -> spec.role() == DemandRole.CATALYST)
                .mapToInt(IngredientSpec::count).sum());
        assertEquals(2, reservation.stream()
                .filter(spec -> spec.role() == DemandRole.CONSUMED)
                .mapToInt(IngredientSpec::count).sum());
    }

    @Test
    void repeatedSpecsKeepOperationMajorOrderWithoutMaterializingAnArray() {
        IngredientSpec bowl = new IngredientSpec(Ingredient.of(Items.BOWL), 1);
        IngredientSpec sugar = new IngredientSpec(Ingredient.of(Items.SUGAR), 1);

        List<IngredientSpec> repeated = ParallelCraftGroup.repeatSpecs(List.of(bowl, sugar), 3);

        assertEquals(6, repeated.size());
        assertEquals(List.of(bowl, sugar, bowl, sugar, bowl, sugar), repeated);
        assertEquals(List.of(bowl, sugar, bowl), repeated.subList(0, 3));
        assertThrows(UnsupportedOperationException.class, () -> repeated.set(0, sugar));
    }

    @Test
    void repeatedSpecsFailClearlyWhenTheLegacyListContractCannotRepresentTheSize() {
        IngredientSpec bowl = new IngredientSpec(Ingredient.of(Items.BOWL), 1);
        IngredientSpec sugar = new IngredientSpec(Ingredient.of(Items.SUGAR), 1);

        assertThrows(ArithmeticException.class,
                () -> ParallelCraftGroup.repeatSpecs(List.of(bowl, sugar), Integer.MAX_VALUE));
    }

    @Test
    void exclusiveDelegateCanDrainOperationsThroughOneSerialWorker() {
        assertTrue(ParallelCraftGroup.operationGroupAcceptsChild(true, 1));
    }

    @Test
    void parallelWorkerUsesStableGraphOperationIdentity() {
        OperationId operation = new OperationId(
                UUID.fromString("00000000-0000-0000-0000-000000000123"),
                new NodeId(7),
                3
        );

        assertEquals(
                UUID.nameUUIDFromBytes(
                        (operation.craftId()
                                + "|7|3").getBytes(StandardCharsets.UTF_8)),
                ParallelCraftGroup.publicOperationId(operation)
        );
    }

    @Test
    void exclusiveDelegateCannotJoinMultiWorkerGroup() {
        assertFalse(ParallelCraftGroup.operationGroupAcceptsChild(true, 2));
    }

    @Test
    void concurrencySafeDelegateCanJoinMultiWorkerGroup() {
        assertTrue(ParallelCraftGroup.operationGroupAcceptsChild(false, 2));
    }

    @Test
    void privateLedgerCapabilityIsReadFromChildDelegate() {
        IBatchDelegate privateLedger = (IBatchDelegate) Proxy.newProxyInstance(
                IBatchDelegate.class.getClassLoader(),
                new Class<?>[]{IBatchDelegate.class},
                (proxy, method, args) -> method.getName()
                        .equals("requiresPrivateLedgerGraphDispatch"));

        assertTrue(ParallelCraftGroup.requiresPrivateLedgerGraphDispatch(privateLedger));
        assertFalse(ParallelCraftGroup.requiresPrivateLedgerGraphDispatch(null));
    }

    @Test
    void preparedButUnstartedWorkerReleasesOnlyPreparationResources() {
        TrackingDelegate delegate = new TrackingDelegate();

        new OperationLifecycle(delegate).discardOrRecover(false, null, "start rejected");

        assertEquals(1, delegate.preparationReleases);
        assertEquals(0, delegate.failureCleanups);
    }

    @Test
    void startedWorkerUsesFullFailureCleanup() {
        TrackingDelegate delegate = new TrackingDelegate();

        new OperationLifecycle(delegate).discardOrRecover(true, null, "start rejected");

        assertEquals(0, delegate.preparationReleases);
        assertEquals(1, delegate.failureCleanups);
    }

    @Test
    void frozenLayoutSkipsDelegateMaterialPlanningDuringInitializationAndTargetChanges() {
        IBatchDelegate delegate = Mockito.mock(IBatchDelegate.class);
        var machine = new AltarBindingRegistry.BoundMachine(
                new ResourceLocation("minecraft", "overworld"),
                new BlockPos(1, 64, 2), ModType.CUSTOM_GUI, "test");
        MaterialPlan layout = MaterialPlan.graphSlots(
                List.of(new IngredientSpec(Ingredient.of(Items.CLAY_BALL), 6)));
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), ModType.CUSTOM_GUI,
                new ResourceLocation("test", "frozen_layout"), Mockito.mock(ServerPlayer.class),
                1, false, null, null, 1, null, delegate, MaterialAccess.EXTERNAL, layout);

        assertSame(layout, group.materialPlan());
        group.setAtomicBatchOperations(6);
        group.setTargetOutput(new ItemStack(Items.DIAMOND), false);
        group.setTargetResource(IntegrationResourceKey.item(new ItemStack(Items.DIAMOND)));

        assertSame(layout, group.materialPlan());
        assertEquals(1, group.getMaterialOperations());
        Mockito.verify(delegate).prepareGraphBatch(6);
        Mockito.verify(delegate, Mockito.never()).materialPlan();
    }

    @Test
    void legacyConstructorRefreshesDelegateMaterialsAfterTargetChanges() {
        IBatchDelegate delegate = Mockito.mock(IBatchDelegate.class);
        MaterialPlan initial = MaterialPlan.none();
        MaterialPlan updated = MaterialPlan.graphSlots(
                List.of(new IngredientSpec(Ingredient.of(Items.CLAY_BALL), 1)));
        Mockito.when(delegate.materialPlan()).thenReturn(initial, updated);
        var machine = new AltarBindingRegistry.BoundMachine(
                new ResourceLocation("minecraft", "overworld"),
                new BlockPos(1, 64, 2), ModType.CUSTOM_GUI, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), ModType.CUSTOM_GUI,
                new ResourceLocation("test", "legacy_layout"), Mockito.mock(ServerPlayer.class),
                1, false, null, null, 1, null, delegate);

        assertSame(initial, group.materialPlan());
        group.setTargetOutput(new ItemStack(Items.DIAMOND), false);
        assertSame(updated, group.materialPlan());
        Mockito.verify(delegate, Mockito.times(2)).materialPlan();
    }

    @Test
    void initialWorkerStartRejectionPreservesCapturedMachineErrorWithoutDuplicateChat() {
        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        ServerLevel level = Mockito.mock(ServerLevel.class);
        Mockito.when(player.serverLevel()).thenReturn(level);
        Mockito.when(level.getGameTime()).thenReturn(100L);

        IBatchDelegate rejectingChild = new RejectingFuelDelegate();
        AltarBindingRegistry.BoundMachine machine = new AltarBindingRegistry.BoundMachine(
                new ResourceLocation("minecraft", "overworld"),
                new BlockPos(1, 64, 2),
                ModType.CUSTOM_GUI,
                "cooking_pot");
        ParallelCraftGroup group = new ParallelCraftGroup(
                List.of(machine), ModType.CUSTOM_GUI,
                new ResourceLocation("farmersdelight", "cooking/fried_rice"),
                player, 1, false, null, null, 1, ignored -> rejectingChild, rejectingChild);

        // 即使外层也包了 captureErrors 且 ParallelCraftGroup.start() 返回 true 进入收尾，子机器的具体报错仍须保留。
        try (var outer = CraftChatNotifier.captureErrors()) {
            assertTrue(group.start(OperationStartContext.delegateExtracted(player, ExtractionLedger.external())));
        }
        Mockito.verify(player, Mockito.never()).sendSystemMessage(Mockito.any(Component.class));

        MachineOperation.CraftObservation observation = group.observe(level);
        assertEquals(MachineOperation.CraftPhase.FAILED, observation.phase());
        var decoded = CraftFailureUserReason.extract(observation.detail());
        assertTrue(decoded.userReason() != null, observation.detail());
        assertEquals("rsi.ironfurnaces.error.no_fuel",
                ((TranslatableContents) decoded.userReason().getContents()).getKey());
        assertTrue(decoded.rawTechnicalDetail().contains("worker start failed"), decoded.rawTechnicalDetail());
    }

    @Test
    void workerPollFailurePreservesCapturedMachineErrorWithoutDuplicateChat() {
        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        ServerPlayer otherPlayer = Mockito.mock(ServerPlayer.class);
        ServerLevel level = Mockito.mock(ServerLevel.class);
        Mockito.when(player.getUUID()).thenReturn(UUID.randomUUID());
        Mockito.when(otherPlayer.getUUID()).thenReturn(UUID.randomUUID());
        Mockito.when(player.serverLevel()).thenReturn(level);
        Mockito.when(level.getGameTime()).thenReturn(100L);

        IBatchDelegate failingOnPoll = new PollFailingDelegate(player, otherPlayer);
        AltarBindingRegistry.BoundMachine machine = new AltarBindingRegistry.BoundMachine(
                new ResourceLocation("minecraft", "overworld"),
                new BlockPos(3, 64, 4),
                ModType.CUSTOM_GUI,
                "cooking_pot");
        ParallelCraftGroup group = new ParallelCraftGroup(
                List.of(machine), ModType.CUSTOM_GUI,
                new ResourceLocation("farmersdelight", "cooking/fried_rice"),
                player, 1, false, null, null, 1, ignored -> failingOnPoll, failingOnPoll);

        assertTrue(group.start(OperationStartContext.delegateExtracted(player, ExtractionLedger.external())));
        group.outputSource().transferAvailable(level);
        group.advance(level);

        // 任务归属玩家的报错被吸收进失败报告，不直接刷聊天栏；其他玩家的报错不会被误吞。
        Mockito.verify(player, Mockito.never()).sendSystemMessage(Mockito.any(Component.class));
        Mockito.verify(otherPlayer, Mockito.times(1)).sendSystemMessage(Mockito.any(Component.class));

        MachineOperation.CraftObservation observation = group.observe(level);
        assertEquals(MachineOperation.CraftPhase.FAILED, observation.phase());
        var decoded = CraftFailureUserReason.extract(observation.detail());
        assertTrue(decoded.userReason() != null, observation.detail());
        assertEquals("rsi.youkaishomecoming.no_heat",
                ((TranslatableContents) decoded.userReason().getContents()).getKey());
        assertTrue(decoded.rawTechnicalDetail().contains("BlockPos{x=3, y=64, z=4}: machine stalled"),
                decoded.rawTechnicalDetail());
    }

    @Test
    void stalePreparedDelegateRetriesWhenMachineIsBusyInsteadOfAbortingGroup() {
        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        ServerLevel level = Mockito.mock(ServerLevel.class);
        long[] tick = {100L};
        Mockito.when(player.serverLevel()).thenReturn(level);
        Mockito.when(level.getGameTime()).thenAnswer(ignored -> tick[0]);

        boolean[] busy = {true};
        int[] freshPrepares = {0};
        int[] starts = {0};
        int[] staleReleases = {0};
        IBatchDelegate stalePrepared = new StaleBusyDelegate(busy, staleReleases, null, null);
        AltarBindingRegistry.BoundMachine machine = new AltarBindingRegistry.BoundMachine(
                new ResourceLocation("minecraft", "overworld"),
                new BlockPos(92, 165, 223),
                ModType.CUSTOM_GUI,
                "iron_furnace");
        ParallelCraftGroup group = new ParallelCraftGroup(
                List.of(machine), ModType.CUSTOM_GUI,
                new ResourceLocation("refinedstorage", "silicon"),
                player, 1, false, null, null, 1,
                ignored -> new StaleBusyDelegate(busy, null, freshPrepares, starts), stalePrepared);

        // 首次启动时陈旧准备态遇到机器正忙，必须释放陈旧准备态并退避重试，而不是判整个并行组失败。
        assertTrue(group.start(OperationStartContext.delegateExtracted(player, ExtractionLedger.external())));
        assertEquals(1, staleReleases[0]);
        assertEquals(0, starts[0]);
        assertEquals(MachineOperation.CraftPhase.WORKING, group.observe(level).phase());

        // 退避到期但机器仍忙，走新鲜 prepare 返回 RETRY，仍不失败。
        tick[0] += 10L;
        group.outputSource().transferAvailable(level);
        group.advance(level);
        assertEquals(1, freshPrepares[0]);
        assertEquals(0, starts[0]);
        assertEquals(MachineOperation.CraftPhase.WORKING, group.observe(level).phase());

        // 机器空闲后重试成功启动并完成。
        busy[0] = false;
        tick[0] += 20L;
        group.outputSource().transferAvailable(level);
        group.advance(level);
        assertEquals(1, starts[0]);
        group.outputSource().transferAvailable(level);
        group.advance(level);
        assertEquals(MachineOperation.CraftPhase.DONE, group.observe(level).phase());
    }

    private static final class PollFailingDelegate implements IBatchDelegate, MachineOperation {
        private final ServerPlayer owner;
        private final ServerPlayer otherPlayer;

        PollFailingDelegate(ServerPlayer owner, ServerPlayer otherPlayer) {
            this.owner = owner;
            this.otherPlayer = otherPlayer;
        }

        @Override public MachineOperation machineOperation() { return this; }
        @Override public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                                 ResourceLocation dim, BlockPos pos) { return true; }
        @Override public boolean start(OperationStartContext context) { return true; }
        @Override public CraftObservation observe(ServerLevel level) {
            CraftChatNotifier.sendError(otherPlayer, "rsi.error.chunk_unloaded");
            CraftChatNotifier.sendError(owner, "rsi.youkaishomecoming.no_heat");
            return new CraftObservation(CraftPhase.FAILED, "machine stalled");
        }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }
        @Override public void recover(ServerPlayer player, String reason) {}
        @Override public void cleanup(ServerPlayer player) {}
        @Override public BlockPos getMachinePos() { return new BlockPos(3, 64, 4); }
    }

    private static final class RejectingFuelDelegate implements IBatchDelegate, MachineOperation {
        @Override public MachineOperation machineOperation() { return this; }
        @Override public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                                 ResourceLocation dim, BlockPos pos) { return true; }
        @Override public boolean start(OperationStartContext context) {
            CraftChatNotifier.sendError(context.player(), "rsi.ironfurnaces.error.no_fuel");
            return false;
        }
        @Override public CraftObservation observe(ServerLevel level) {
            return new CraftObservation(CraftPhase.WORKING);
        }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }
        @Override public void recover(ServerPlayer player, String reason) {}
        @Override public void cleanup(ServerPlayer player) {}
        @Override public BlockPos getMachinePos() { return new BlockPos(1, 64, 2); }
    }

    private static final class TrackingDelegate implements IBatchDelegate, MachineOperation {
        @Override public MachineOperation machineOperation() { return this; }

        int preparationReleases;
        int failureCleanups;

        @Override
        public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                       ResourceLocation dim, BlockPos pos) {
            return true;
        }

        @Override public boolean start(OperationStartContext context) { return false; }
        @Override public CraftObservation observe(ServerLevel level) { return new CraftObservation(false ? CraftPhase.DONE : CraftPhase.WORKING); }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }
        @Override public void releasePreparationResources() { preparationReleases++; }
        @Override public void recover(ServerPlayer player, String reason) { failureCleanups++; }
        @Override public void cleanup(ServerPlayer player) {}
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }

    private static final class StaleBusyDelegate implements IBatchDelegate, MachineOperation {
        private final boolean[] busy;
        private final int[] releases;
        private final int[] prepares;
        private final int[] starts;

        StaleBusyDelegate(boolean[] busy, int[] releases, int[] prepares, int[] starts) {
            this.busy = busy;
            this.releases = releases;
            this.prepares = prepares;
            this.starts = starts;
        }

        @Override public MachineOperation machineOperation() { return this; }
        @Override public PreparationResult prepare(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) {
            if (prepares != null) prepares[0]++;
            return busy[0] ? PreparationResult.retry("Iron Furnace is actively cooking") : PreparationResult.ready();
        }
        @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) {
            return prepare(p, r, d, pos).state() == PreparationState.READY;
        }
        @Override public boolean validateExecutionContext(ServerPlayer p) { return !busy[0]; }
        @Override public boolean start(OperationStartContext context) {
            if (starts != null) starts[0]++;
            return true;
        }
        @Override public CraftObservation observe(ServerLevel level) { return new CraftObservation(CraftPhase.DONE); }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }
        @Override public void releasePreparationResources() { if (releases != null) releases[0]++; }
        @Override public void recover(ServerPlayer player, String reason) {}
        @Override public void cleanup(ServerPlayer player) {}
        @Override public BlockPos getMachinePos() { return new BlockPos(92, 165, 223); }
    }
}
