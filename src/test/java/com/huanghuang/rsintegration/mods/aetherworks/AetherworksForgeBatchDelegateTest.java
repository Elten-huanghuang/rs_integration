package com.huanghuang.rsintegration.mods.aetherworks;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.reflection.probes.AetherworksReflection;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit.MockEnv;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/** 以明确的锻炉行为探针核对共享机制；不依赖第三方 jar 私有字段布局或原生配方实现。 */
class AetherworksForgeBatchDelegateTest extends BootstrapTest {
    private Class<?> oldAnvil, oldTool, oldForge, oldCooler, oldAnvilRecipe, oldToolRecipe;
    private static final ResourceLocation RECIPE = new ResourceLocation("test", "forge");

    @BeforeEach void probes() {
        oldAnvil = AetherworksReflection.anvilBEClass;
        oldTool = AetherworksReflection.toolStationBEClass;
        oldForge = AetherworksReflection.forgeBEClass;
        oldCooler = AetherworksReflection.coolerBEClass;
        oldAnvilRecipe = AetherworksReflection.anvilRecipeClass;
        oldToolRecipe = AetherworksReflection.toolStationRecipeClass;
        AetherworksReflection.anvilBEClass = AetherworksReflection.toolStationBEClass = ProbeMachine.class;
        AetherworksReflection.forgeBEClass = ProbeForge.class;
        AetherworksReflection.coolerBEClass = ProbeCooler.class;
        AetherworksReflection.anvilRecipeClass = AetherworksReflection.toolStationRecipeClass = null;
    }

    @AfterEach void restore() {
        AetherworksReflection.anvilBEClass = oldAnvil;
        AetherworksReflection.toolStationBEClass = oldTool;
        AetherworksReflection.forgeBEClass = oldForge;
        AetherworksReflection.coolerBEClass = oldCooler;
        AetherworksReflection.anvilRecipeClass = oldAnvilRecipe;
        AetherworksReflection.toolStationRecipeClass = oldToolRecipe;
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void actualOperationRejectsDetachedForgeAndNeverPlacesMaterial(boolean tool) {
        Fixture f = new Fixture(tool, false);
        f.forge.parts.clear();
        try (var ledger = new ExtractionLedger(null)) {
            assertFalse(f.delegate.machineOperation().start(f.context(ledger)));
            assertTrue(f.machine.inventory.getStackInSlot(0).isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void realStartAndRecoveryKeepMachineSpecificOutputUntouched(boolean tool) {
        Fixture f = new Fixture(tool, false);
        try (var ledger = new ExtractionLedger(null)) {
            assertTrue(f.delegate.machineOperation().start(f.context(ledger)));
            assertTrue(f.machine.inventory.getStackInSlot(0).is(Items.IRON_INGOT));
            int outputSlot = tool ? 5 : 0;
            f.machine.inventory.setStackInSlot(outputSlot, new ItemStack(Items.DIAMOND));
            f.delegate.machineOperation().recover(f.env.player(), "cancel");
            assertTrue(f.machine.inventory.getStackInSlot(outputSlot).is(Items.DIAMOND));
            if (tool) {
                assertTrue(f.machine.inventory.getStackInSlot(0).isEmpty());
                assertEquals(1, f.delegate.failureRecoveredInputs().size());
                assertTrue(f.delegate.failureRecoveredInputs().get(0).is(Items.IRON_INGOT));
            } else assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void removedForgeCannotKeepRunningThroughItsCachedParts(boolean tool) {
        Fixture f = new Fixture(tool, false);
        try (var ledger = new ExtractionLedger(null)) {
            assertTrue(f.delegate.machineOperation().start(f.context(ledger)));
            doReturn(null).when(f.env.level()).getBlockEntity(f.forge.getBlockPos());
            assertFalse(f.delegate.refreshRunningForge(f.env.level(), f.machine));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void collectingAgainCannotTakeAnotherPlayersStack(boolean tool) {
        Fixture f = new Fixture(tool, false);
        try (var ledger = new ExtractionLedger(null)) {
            assertTrue(f.delegate.machineOperation().start(f.context(ledger)));
            int slot = tool ? 5 : 0;
            f.machine.inventory.setStackInSlot(slot, new ItemStack(Items.DIAMOND));
            assertTrue(f.delegate.outputSource().collectFinal(f.env.player()).stacks().get(0).is(Items.DIAMOND));
            f.machine.inventory.setStackInSlot(slot, new ItemStack(Items.GOLD_INGOT));
            assertTrue(f.delegate.outputSource().collectFinal(f.env.player()).stacks().isEmpty());
            assertTrue(f.machine.inventory.getStackInSlot(slot).is(Items.GOLD_INGOT));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void rejectedExtractionAndClearNeverPublishACopy(boolean tool) {
        Fixture f = new Fixture(tool, false);
        try (var ledger = new ExtractionLedger(null)) {
            assertTrue(f.delegate.machineOperation().start(f.context(ledger)));
            int slot = tool ? 5 : 0;
            f.machine.inventory.setStackInSlot(slot, new ItemStack(Items.DIAMOND));
            f.machine.inventory.locked = true;
            assertTrue(f.delegate.outputSource().collectFinal(f.env.player()).stacks().isEmpty());
            assertTrue(f.machine.inventory.getStackInSlot(slot).is(Items.DIAMOND));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void replacementAtSamePositionKeepsItsOwnInputsAndOutputs(boolean tool) {
        Fixture f = new Fixture(tool, false);
        try (var ledger = new ExtractionLedger(null)) {
            assertTrue(f.delegate.machineOperation().start(f.context(ledger)));
            var replacement = new ProbeMachine(BlockPos.ZERO);
            replacement.inventory.setStackInSlot(0, new ItemStack(Items.IRON_INGOT));
            f.env.withBlockEntity(BlockPos.ZERO, replacement);
            assertFalse(f.delegate.refreshRunningForge(f.env.level(), replacement));
            assertTrue(f.delegate.outputSource().collectFinal(f.env.player()).stacks().isEmpty());
            f.delegate.machineOperation().recover(f.env.player(), "replaced");
            assertTrue(replacement.inventory.getStackInSlot(0).is(Items.IRON_INGOT));
            assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
        }
    }

    @Test void sharedHeatPolicyPreservesBothNativeThresholdsAndOperationCounts() {
        // 边界、远离阈值、负值、NaN/Infinity 均与原先两个温控分支逐项对照。
        double[] edges = {Double.NEGATIVE_INFINITY, -1, 0, 949, 950, 969, 970, 999,
                1000, 1001, 1030, 1031, 1050, 1051, Double.POSITIVE_INFINITY, Double.NaN};
        Random random = new Random(207931);
        for (boolean tool : List.of(false, true)) {
            for (boolean withCooler : List.of(false, true)) {
                Fixture f = new Fixture(tool, withCooler);
                for (int i = 0; i < 2_048 + edges.length; i++) {
                    double heat = i < edges.length ? edges[i] : random.nextDouble() * 4000 - 1000;
                    f.forge.heatCapability.heat = heat;
                    f.forge.heatCapability.reads = f.forge.heatCapability.writes = f.forge.transfers = 0;
                    f.forge.storedHeat = 8.0;
                    f.cooler.cooldown = 0;
                    f.delegate.regulateHeat(f.env.level(), 1000, tool ? 1001 : 1000, tool);
                    boolean direct = !withCooler && (tool ? heat < 1001 : Math.abs(heat - 1000) > 30);
                    boolean addHeat = withCooler && heat < 950;
                    assertEquals(1, f.forge.heatCapability.reads);
                    assertEquals(direct ? 1 : 0, f.forge.heatCapability.writes);
                    assertEquals(addHeat ? 1 : 0, f.forge.transfers);
                    assertEquals(direct ? (tool ? 1001.0 : 1000.0) : heat, f.forge.heatCapability.heat);
                    assertEquals(direct ? 0.0 : 8.0, f.forge.storedHeat);
                    assertEquals(withCooler && heat > 1050 ? Math.max(1, 100 - (heat - 1000) / 5) : 0,
                            f.cooler.cooldown);
                }
            }
        }
    }

    @Test void sharedTimeoutThresholdAndNewPlacementResetAreUnchanged() {
        var delegate = new AetherworksBatchDelegate();
        for (int i = 0; i < 300; i++) delegate.recordForgeFailure("probe", "probe", null);
        assertFalse(delegate.craftTimedOut);
        delegate.recordForgeFailure("probe", "probe", null);
        assertTrue(delegate.craftTimedOut);
        delegate.markForgeCyclePlaced();
        assertFalse(delegate.craftTimedOut);
        assertTrue(delegate.materialsPlaced);
        assertTrue(delegate.isFailureRefundSafe());
    }

    private static final class Fixture {
        final AetherworksForgeBatchDelegate delegate;
        final MockEnv env = mockEnv();
        final ProbeMachine machine = new ProbeMachine(BlockPos.ZERO);
        final ProbeForge forge = new ProbeForge(new BlockPos(1, 0, 0), machine);
        final ProbeCooler cooler = new ProbeCooler(new BlockPos(2, 0, 0));
        Fixture(boolean tool, boolean withCooler) {
            env.withBlockEntity(BlockPos.ZERO, machine).withBlockEntity(forge.getBlockPos(), forge);
            if (withCooler) env.withBlockEntity(cooler.getBlockPos(), cooler);
            Recipe<?> recipe = mock(Recipe.class);
            doReturn(Optional.of(recipe)).when(env.recipes()).byKey(RECIPE);
            delegate = tool ? new AetherworksToolStationBatchDelegate() : new AetherworksBatchDelegate();
            delegate.setStorageEndpoint(mock(CraftStorageEndpoint.class));
            assertTrue(delegate.validateAndInit(env.player(), RECIPE, null, BlockPos.ZERO));
        }

        OperationStartContext context(ExtractionLedger ledger) {
            var slot = MaterialPlan.graphSlot(0, new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1));
            return OperationStartContext.chainReserved(env.player(), ledger, new MaterialPlan(List.of(slot)),
                    List.of(new OperationStartContext.ReservedMaterial(slot.id(), new ItemStack(Items.IRON_INGOT))), null);
        }
    }

    public static final class ProbeInventory extends ItemStackHandler {
        boolean locked;
        ProbeInventory() { super(6); }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return locked ? ItemStack.EMPTY : super.extractItem(slot, amount, simulate);
        }
        @Override public void setStackInSlot(int slot, ItemStack stack) {
            if (!locked) super.setStackInSlot(slot, stack);
        }
    }

    public static final class ProbeMachine extends BlockEntity {
        public final ProbeInventory inventory = new ProbeInventory();
        ProbeMachine(BlockPos pos) { super(BlockEntityType.FURNACE, pos, Blocks.FURNACE.defaultBlockState()); }
    }
    public static final class ProbeForge extends BlockEntity {
        public final ProbeHeat heatCapability = new ProbeHeat();
        public final List<BlockEntity> parts = new ArrayList<>();
        public double storedHeat;
        int transfers;
        ProbeForge(BlockPos pos, BlockEntity machine) {
            super(BlockEntityType.FURNACE, pos, Blocks.FURNACE.defaultBlockState());
            parts.add(machine);
        }
        public List<BlockEntity> getParts() { return parts; }
        public void transferHeat(float amount, boolean simulate) {
            assertEquals(5.0f, amount); assertFalse(simulate); transfers++;
        }
    }
    public static final class ProbeCooler extends BlockEntity {
        public double cooldown;
        ProbeCooler(BlockPos pos) { super(BlockEntityType.FURNACE, pos, Blocks.FURNACE.defaultBlockState()); }
    }
    public static final class ProbeHeat {
        double heat;
        int reads, writes;
        public double getHeat() { reads++; return heat; }
        public void setHeat(double value) { writes++; heat = value; }
    }
}
