package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.rekindled.embers.blockentity.MiniBoilerBlockEntity;
import com.rekindled.embers.recipe.BoilingRecipe;
import com.rekindled.embers.recipe.FluidHandlerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Optional;

import static com.huanghuang.rsintegration.mods.embers.EmbersBoilingRecipeHandlerTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class EmbersMiniBoilerBatchDelegateTest extends BootstrapTest {
    private MockedStatic<FluidTokenItem> tokenMock;
    private MockedStatic<ForcedChunkTicketManager> tickets;

    @BeforeEach
    void openMocks() {
        tokenMock = tokens();
        tickets = mockStatic(ForcedChunkTicketManager.class);
    }

    @AfterEach
    void closeMocks() {
        if (tickets != null) tickets.close();
        if (tokenMock != null) tokenMock.close();
    }

    @Test
    void batchUsesTankCapacitiesAndCanExceedTheGenericDispatchLimit() {
        Fixture f = new Fixture(1, 5).ready();
        assertTrue(f.delegate.expandsFlatBatchOperationLimit());
        assertEquals(200, f.delegate.flatBatchOperationLimit(32));
        assertEquals(200, f.delegate.prepareFlatBatch(1000));
        assertEquals(1000, f.delegate.getExpectedProduction().count());
        assertEquals(1, f.delegate.materialPlan().entries().get(0).spec().count());

        // 流体容量不受物品的 64 个堆叠上限限制。
        f.output.setCapacity(10000);
        assertEquals(1000, f.delegate.prepareFlatBatch(2000));
        assertEquals(5000, f.delegate.getExpectedProduction().count());
        assertEquals(0, f.delegate.prepareFlatBatch(0));
        assertThrows(IllegalArgumentException.class, () -> f.delegate.prepareGraphBatch(1001));
    }

    @Test
    void bulkInputWaitsForTheWholeBatchAndCollectsGasOnce() {
        Fixture f = new Fixture(1, 5).ready();
        assertEquals(200, f.delegate.prepareFlatBatch(1000));
        assertTrue(f.start(200));
        assertEquals(200, f.input.getFluidAmount());

        f.process(40);
        assertEquals(160, f.input.getFluidAmount());
        assertEquals(CraftPhase.WORKING, f.phase());
        assertTrue(f.collectFinal().isEmpty());
        f.process(10000);
        assertTrue(f.input.isEmpty());
        assertEquals(CraftPhase.DONE, f.phase());
        assertEquals(1000, f.collectFinal().get(0).getCount());
        assertTrue(f.collectFinal().isEmpty());
        verify(f.machine, never()).boil(anyDouble());
    }

    @Test
    void oneToOneRecipeCanFillTheEntireInputTank() {
        Fixture f = new Fixture(1, 1).ready();
        assertEquals(1000, f.delegate.prepareFlatBatch(10000));
        assertTrue(f.start(1000));
        assertEquals(1000, f.input.getFluidAmount());
        f.process(10000);
        assertEquals(CraftPhase.DONE, f.phase());
        assertEquals(1000, f.collectFinal().get(0).getCount());
    }

    @Test
    void smallerReservationsAndNonUnitRecipesScaleExactlyOnce() {
        Fixture f = new Fixture(100, 500).ready();
        assertEquals(2, f.delegate.prepareFlatBatch(100));
        assertEquals(1000, f.delegate.getExpectedProduction().count());
        assertEquals(1, f.delegate.prepareFlatBatch(1));
        assertEquals(500, f.delegate.getExpectedProduction().count());
        assertTrue(f.start());
        assertEquals(100, f.input.getFluidAmount());
        f.process(10000);
        assertEquals(CraftPhase.DONE, f.phase());
        assertEquals(500, f.collectFinal().get(0).getCount());
    }

    @Test
    void parallelWorkersUseExistingBatchSizingAndAggregatedMaterials() {
        Fixture f = new Fixture(1, 5).ready();
        assertEquals(200, f.delegate.preferredParallelBatchSize(1200, 3));
        int executions = f.delegate.preferredParallelBatchSize(101, 3);
        assertEquals(34, executions);
        f.delegate.prepareGraphBatch(executions);
        assertEquals(170, f.delegate.getExpectedProduction().count());
        assertTrue(f.start(executions));
        assertEquals(34, f.input.getFluidAmount());
        f.process(10000);
        assertEquals(CraftPhase.DONE, f.phase());
        assertEquals(170, f.collectFinal().get(0).getCount());
    }

    @Test
    void reducedTankCapacityRejectsBulkStartAndRefundsEveryUnplacedMillibucket() {
        Fixture f = new Fixture(1, 5).ready();
        assertEquals(200, f.delegate.prepareFlatBatch(1000));
        f.output.setCapacity(500);
        assertFalse(f.start(200));
        f.clear();
        assertEquals(200, f.delegate.failureRecoveredInputs().get(0).getCount());
        assertTrue(f.input.isEmpty());
    }

    @Test
    void partialBatchCancellationRefundsOnlyTheStillUnconsumedInput() {
        Fixture f = new Fixture(1, 5).ready();
        assertEquals(200, f.delegate.prepareFlatBatch(1000));
        assertTrue(f.start(200));
        f.process(40);
        f.clear();
        assertEquals(160, f.delegate.failureRecoveredInputs().get(0).getCount());
        assertTrue(f.input.isEmpty());
        assertEquals(200, f.output.getFluidAmount());
        assertNull(f.machine.cachedRecipe);
    }

    @Test
    void progressingBatchDoesNotHitTheSingleRecipeStallTimer() {
        Fixture f = new Fixture(1, 5).ready();
        assertEquals(200, f.delegate.prepareFlatBatch(1000));
        assertTrue(f.start(200));
        f.process(50);
        when(f.level.getGameTime()).thenReturn(2401L);
        assertEquals(CraftPhase.WORKING, f.phase());
        f.process(50);
        when(f.level.getGameTime()).thenReturn(4800L);
        assertEquals(CraftPhase.WORKING, f.phase());
        when(f.level.getGameTime()).thenReturn(7201L);
        assertEquals(CraftPhase.FAILED, f.phase());
        f.clear();
        assertEquals(100, f.delegate.failureRecoveredInputs().get(0).getCount());
        assertEquals(500, f.output.getFluidAmount());
    }

    @Test
    void fillsColdBoilerAndCollectsOnlyPhysicallyProducedGas() {
        Fixture f = new Fixture(1, 5).ready();
        assertTrue(f.start());
        assertEquals(1, f.input.getFluidAmount());
        assertSame(f.recipe, f.machine.cachedRecipe);
        assertEquals(CraftPhase.WORKING, f.phase());
        assertTrue(f.collectFinal().isEmpty());
        verify(f.machine, never()).boil(anyDouble());

        // 原生余热事件负责触发 process；任务只观察真实的输入消耗和气体产物。
        f.output.setFluid(f.recipe.process(new FluidHandlerContext(f.input), 1000));
        assertEquals(CraftPhase.DONE, f.phase());
        List<ItemStack> collected = f.collectFinal();
        assertEquals(1, collected.size());
        assertEquals(5, FluidTokenItem.fluid(collected.get(0)).getAmount());
        assertTrue(f.output.isEmpty());
        assertTrue(f.collectFinal().isEmpty());
    }

    @Test
    void occupiedTanksAndMissingRsFluidStoragePreventReservation() {
        Fixture f = new Fixture(1, 5);
        f.input.setFluid(new FluidStack(Fluids.WATER, 3));
        assertEquals(PreparationState.RETRY, f.prepare().state());
        assertEquals(3, f.input.getFluidAmount());
        f.input.setFluid(FluidStack.EMPTY);
        f.output.setFluid(new FluidStack(Fluids.LAVA, 2));
        assertEquals(PreparationState.FATAL, f.prepare().state());
        assertEquals(2, f.output.getFluidAmount());
        f.output.setFluid(FluidStack.EMPTY);
        when(f.endpoint.session().reference()).thenReturn(new StorageReference(
                new StorageBackendId("beyonddimensions"), "test"));
        assertEquals(PreparationState.FATAL, f.prepare().state());
        assertTrue(f.input.isEmpty());
    }

    @Test
    void rejectsRecipeAmountsThatExceedEitherTank() {
        assertEquals(PreparationState.FATAL, new Fixture(1001, 5).prepare().state());
        assertEquals(PreparationState.FATAL, new Fixture(1, 1001).prepare().state());
    }

    @Test
    void cancellationRecoversOnlyOwnUnconsumedFluid() {
        Fixture f = new Fixture(100, 500).ready();
        assertTrue(f.start());
        f.input.setFluid(new FluidStack(Fluids.WATER, 120));
        f.clear();
        assertEquals(100, f.delegate.failureRecoveredInputs().get(0).getCount());
        assertEquals(20, f.input.getFluidAmount());
        assertNull(f.machine.cachedRecipe);
    }

    @Test
    void changedMachineBeforePlacementPreservesAllCommittedMaterialsForRefund() {
        Fixture f = new Fixture(100, 500).ready();
        f.input.setFluid(new FluidStack(Fluids.LAVA, 7));
        assertFalse(f.start());
        f.clear();
        assertEquals(100, f.delegate.failureRecoveredInputs().get(0).getCount());
        assertEquals(7, f.input.getFluidAmount());
        assertEquals(Fluids.LAVA, f.input.getFluid().getFluid());
    }

    @Test
    void missingHeatTimesOutWithAnActionableMessageAndRefundsInput() {
        Fixture f = new Fixture(100, 500).ready();
        assertTrue(f.start());
        when(f.level.getGameTime()).thenReturn(2401L);
        var observation = f.delegate.observeMachineCraft(f.level, f.machine);
        assertEquals(CraftPhase.FAILED, observation.phase());
        assertEquals("rsi.embers_machine.error.boiler_stalled",
                ((TranslatableContents) f.delegate.craftFailureMessage(observation).getContents()).getKey());
        assertFalse(f.delegate.failureConsumesInputs(observation));
        f.clear();
        assertEquals(100, f.delegate.failureRecoveredInputs().get(0).getCount());
    }

    @Test
    void externallyRemovedGasIsNotRecreatedOrRefundedAsInput() {
        Fixture f = new Fixture(1, 5).ready();
        assertTrue(f.start());
        f.recipe.process(new FluidHandlerContext(f.input), 1);
        f.output.setFluid(new FluidStack(Fluids.LAVA, 2));
        var observation = f.delegate.observeMachineCraft(f.level, f.machine);
        assertEquals(CraftPhase.FAILED, observation.phase());
        assertTrue(f.delegate.failureConsumesInputs(observation));
        f.clear();
        assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
        assertEquals(2, f.output.getFluidAmount());
    }

    private static final class Fixture {
        final EmbersMiniBoilerBatchDelegate delegate = new EmbersMiniBoilerBatchDelegate();
        final MiniBoilerBlockEntity machine = mock(MiniBoilerBlockEntity.class);
        final BlockPos pos = new BlockPos(0, 64, 0);
        final ServerLevel level;
        final ServerPlayer player;
        final FluidTank input = new FluidTank(1000);
        final FluidTank output = new FluidTank(1000);
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class, RETURNS_DEEP_STUBS);
        final BoilingRecipe recipe;
        final int amount;

        Fixture(int amount, int produced) {
            this.amount = amount;
            recipe = new BoilingRecipe(new ResourceLocation("embers", "boiling/test"),
                    input(amount), new FluidStack(Fluids.LAVA, produced));
            var env = RsiTestKit.mockEnv().withBlockEntity(pos, machine);
            level = env.level();
            player = env.player();
            when(machine.getBlockPos()).thenReturn(pos);
            when(machine.getFluidTank()).thenReturn(input);
            when(machine.getGasTank()).thenReturn(output);
            when(level.hasChunkAt(pos.above())).thenReturn(true);
            doReturn(Optional.of(recipe)).when(env.recipes()).byKey(recipe.getId());
            when(endpoint.session().reference()).thenReturn(new StorageReference(
                    new StorageBackendId("refinedstorage"), "test"));
            StorageOperationResult inserted = mock(StorageOperationResult.class);
            when(inserted.status()).thenReturn(StorageOperationStatus.SUCCESS);
            when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), eq(true))).thenReturn(inserted);
            delegate.setStorageEndpoint(endpoint);
        }

        PreparationResult prepare() {
            try (MockedStatic<ModRecipeHandlers> handlers = mockStatic(ModRecipeHandlers.class)) {
                EmbersBoilingRecipeHandler handler = new EmbersBoilingRecipeHandler();
                handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                return delegate.prepare(player, recipe.getId(), null, pos);
            }
        }

        Fixture ready() { assertEquals(PreparationState.READY, prepare().state()); return this; }
        boolean start() { return start(1); }
        boolean start(int executions) {
            return delegate.startPreparedOperation(player,
                    List.of(token(new FluidStack(Fluids.WATER, amount * executions))), ExtractionLedger.external());
        }
        CraftPhase phase() { return delegate.observeMachineCraft(level, machine).phase(); }
        List<ItemStack> collectFinal() { return delegate.outputSource().collectFinal(player).stacks(); }
        void clear() { delegate.clearMachineState(machine, player); }

        void process(int executions) {
            FluidStack gas = recipe.process(new FluidHandlerContext(input), executions);
            assertEquals(gas.getAmount(), output.fill(gas, IFluidHandler.FluidAction.EXECUTE));
        }
    }
}
