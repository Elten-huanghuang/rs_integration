package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.batch.GraphConcurrencyPolicy;

import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotBatchDelegate;
import com.huanghuang.rsintegration.mods.farmersdelight.CookingPotBatchDelegate;
import com.huanghuang.rsintegration.mods.dungeonsdelight.MonsterPotBatchDelegate;
import com.huanghuang.rsintegration.mods.aetherworks.AetherworksBatchDelegate;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.mods.vanilla.CookingMachineBatchDelegate;
import com.huanghuang.rsintegration.mods.vanilla.brewing.BrewingStandBatchDelegate;
import com.huanghuang.rsintegration.mods.vanilla.VanillaMachineBatchDelegate;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphConcurrencyPolicyTest extends BootstrapTest {

    @Test
    void unknownAndLegacyOnlyDelegatesStayExclusive() {
        assertTrue(GraphConcurrencyPolicy.isExclusive("test", null));
        GraphConcurrencyPolicy.Decision unknown =
                GraphConcurrencyPolicy.decide("test", new FakeDelegate(null));
        assertTrue(unknown.exclusive());
        assertEquals("delegate has no concurrency capability", unknown.reason());
    }

    @Test
    void completeMachineLocalCapabilityCanRunConcurrently() {
        GraphConcurrencyPolicy.Decision decision =
                GraphConcurrencyPolicy.decide("test", new FakeDelegate(safe()));
        assertFalse(decision.exclusive());
    }

    @Test
    void plannedCapabilityAllowsProbeWithoutRuntimeDescriptor() {
        GraphConcurrencyPolicy.Decision decision =
                GraphConcurrencyPolicy.decide(
                        "integration_api",
                        new FakeDelegate(null),
                        safe()
                );

        assertFalse(decision.exclusive());
        assertEquals(
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                decision.capabilities().outputOwnership()
        );
    }

    @Test
    void runtimeSafeOwnershipWinsOverPlanningUpperBound() {
        GraphConcurrencyPolicy.Decision decision =
                GraphConcurrencyPolicy.decide(
                        "integration_api",
                        new FakeDelegate(
                                BatchConcurrencyCapabilities.delegateResult()),
                        safe()
                );

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.DELEGATE_RESULT,
                decision.capabilities().outputOwnership());
    }

    @Test
    void runtimeSupportScopeReplacesPlanningWorstCaseOffsets() {
        BatchConcurrencyCapabilities planned = new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.ADJACENT_MACHINE,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0))
        );
        BatchConcurrencyCapabilities runtime = new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.ADJACENT_MACHINE,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of(new BlockPos(0, 0, 1))
        );

        BatchConcurrencyCapabilities merged =
                GraphConcurrencyPolicy.intersectCapabilities(planned, runtime);

        assertEquals(List.of(new BlockPos(0, 0, 1)), merged.supportOffsets());
    }

    @Test
    void planningSupportScopeIsKeptWhenRuntimeHasNoExplicitPositions() {
        BatchConcurrencyCapabilities planned = new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.OWNED_WORLD_CAPTURE,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.ADJACENT_MACHINE,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0))
        );
        BatchConcurrencyCapabilities runtime = BatchConcurrencyCapabilities.ownedWorldCapture();

        BatchConcurrencyCapabilities merged =
                GraphConcurrencyPolicy.intersectCapabilities(planned, runtime);

        assertEquals(List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0)),
                merged.supportOffsets());
    }

    @Test
    void runtimeMachineSlotOverridesConservativeWorldCaptureBound() {
        BatchConcurrencyCapabilities planned = new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.OWNED_WORLD_CAPTURE,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.ADJACENT_MACHINE,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of()
        );
        BatchConcurrencyCapabilities runtime = BatchConcurrencyCapabilities.machineSlot();

        BatchConcurrencyCapabilities merged =
                GraphConcurrencyPolicy.intersectCapabilities(planned, runtime);
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                "youkaishomecoming_steamer", new FakeDelegate(runtime), planned);

        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                merged.outputOwnership());
        assertFalse(decision.exclusive());
    }

    @Test
    void defaultDelegateInfersWorldCaptureFromExpectedOutput() {
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                "test", new ExpectedOutputDelegate());

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.OWNED_WORLD_CAPTURE,
                decision.capabilities().outputOwnership());
    }

    @Test
    void inferenceRecipesAreDeniedEvenWhenAWorkerContractLooksSafe() {
        BatchConcurrencyCapabilities infer = new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.DELEGATE_RESULT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.INFER,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of());

        GraphConcurrencyPolicy.Decision decision =
                GraphConcurrencyPolicy.decide("embers_alchemy", new FakeDelegate(infer));

        assertTrue(decision.exclusive());
        assertEquals("inference recipes are stateful and must run sequentially",
                decision.reason());
    }

    @Test
    void localWorldRemaindersRemainConcurrencySafe() {
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                "test", new FakeDelegate(BatchConcurrencyCapabilities.machineSlotWithLocalWorldItems()));

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.SideEffects.LOCAL_WORLD_ITEMS,
                decision.capabilities().sideEffects());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                decision.capabilities().outputOwnership());
    }

    @Test
    void realCookingDelegatesKeepOnlyProvenConcurrencyContracts() {
        GraphConcurrencyPolicy.Decision farmersDelight = GraphConcurrencyPolicy.decide(
                "farmersdelight_cooking_pot", new CookingPotBatchDelegate());
        GraphConcurrencyPolicy.Decision crockPot = GraphConcurrencyPolicy.decide(
                "crockpot", new CrockPotBatchDelegate());

        assertFalse(farmersDelight.exclusive());
        assertEquals(BatchConcurrencyCapabilities.SideEffects.LOCAL_WORLD_ITEMS,
                farmersDelight.capabilities().sideEffects());
        assertFalse(crockPot.exclusive());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                crockPot.capabilities().outputOwnership());
    }

    @Test
    void monsterPotsCanRunConcurrentlyWithOwnedSlotsAndSharedReservations() {
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                ModIds.ID_DD_MONSTER_POT, new MonsterPotBatchDelegate());

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                decision.capabilities().materials());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                decision.capabilities().outputOwnership());
        assertEquals(BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                decision.capabilities().cleanup());
    }

    @Test
    void vanillaBrewingStandCanUseIndependentMachineSlotsConcurrently() {
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                null, new BrewingStandBatchDelegate());

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                decision.capabilities().outputOwnership());
        assertEquals(BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                decision.capabilities().sideEffects());
    }

    @Test
    void vanillaMachineDelegateHasStructuredConcurrencyContract() {
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                "vanilla_stonecutter", new VanillaMachineBatchDelegate());

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                decision.capabilities().outputOwnership());
    }

    @Test
    void aetherworksAnvilCanUseIndependentMachineSlotsConcurrently() {
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                ModIds.ID_AETHERWORKS_ANVIL, new AetherworksBatchDelegate());

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                decision.capabilities().outputOwnership());
        assertEquals(BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                decision.capabilities().sideEffects());
    }

    @Test
    void cookingWrapperCanBeProbedBeforeSelectingTheBoundFurnace() {
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                "vanilla_furnace", new CookingMachineBatchDelegate());

        assertFalse(decision.exclusive());
        assertEquals(BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                decision.capabilities().outputOwnership());
    }

    @Test
    void unsafeCapabilityDimensionsRemainExclusive() {
        BatchConcurrencyCapabilities unsafe = new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.SELF_EXTRACTING,
                BatchConcurrencyCapabilities.OutputOwnership.OWNED_WORLD_CAPTURE,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.WORLD_GLOBAL,
                BatchConcurrencyCapabilities.PreparationContract.RELIABLE,
                List.of());
        GraphConcurrencyPolicy.Decision decision = GraphConcurrencyPolicy.decide(
                "test", new FakeDelegate(unsafe));
        assertTrue(decision.exclusive());
        assertEquals("materials are not fully chain-reserved", decision.reason());
    }

    private static BatchConcurrencyCapabilities safe() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    private static final class FakeDelegate implements IBatchDelegate, MachineOperation {
        @Override public MachineOperation machineOperation() { return this; }

        private final BatchConcurrencyCapabilities capabilities;

        private FakeDelegate(BatchConcurrencyCapabilities capabilities) {
            this.capabilities = capabilities;
        }

        @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return capabilities; }
        @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) { return false; }
        @Override public boolean start(OperationStartContext context) { return false; }
        @Override public CraftObservation observe(ServerLevel level) { return new CraftObservation(false ? CraftPhase.DONE : CraftPhase.WORKING); }
        @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> { return ItemStack.EMPTY; }, outputContract()); }
        @Override public void recover(ServerPlayer p, String reason) { }
        @Override public void cleanup(ServerPlayer p) { }
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }

    /** 不覆盖 concurrencyCapabilities，用来验证默认推断。 */
    private static final class ExpectedOutputDelegate implements IBatchDelegate, MachineOperation {
        @Override public MachineOperation machineOperation() { return this; }

        @Override public ItemStack getExpectedOutput() { return new ItemStack(Items.STONE); }
        @Override public AABB getOutputCaptureRegion() { return new AABB(BlockPos.ZERO); }
        @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) { return false; }
        @Override public boolean start(OperationStartContext context) { return false; }
        @Override public CraftObservation observe(ServerLevel level) { return new CraftObservation(false ? CraftPhase.DONE : CraftPhase.WORKING); }
        @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> { return ItemStack.EMPTY; }, outputContract()); }
        @Override public void recover(ServerPlayer p, String reason) { }
        @Override public void cleanup(ServerPlayer p) { }
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }
}
