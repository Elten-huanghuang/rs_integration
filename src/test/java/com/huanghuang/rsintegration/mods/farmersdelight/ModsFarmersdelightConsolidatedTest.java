package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputAccounting;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.withSettings;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
public class ModsFarmersdelightConsolidatedTest {
    @Nested
    class CookingHeatTest extends BootstrapTest {
        @Test
        void interfaceDefaultHeatCheckRejectsColdMachineAndAcceptsHeatedMachine() {
            HeatProbe delegate = new HeatProbe(mock(ServerLevel.class));
            BlockEntity machine = mock(BlockEntity.class, withSettings()
                    .extraInterfaces(Heatable.class).defaultAnswer(CALLS_REAL_METHODS));

            assertFalse(delegate.isHeated(machine));
            doReturn(true).when((Heatable) machine).isHeated(delegate.level(), BlockPos.ZERO);
            assertTrue(delegate.isHeated(machine));
            doReturn(machine).when(delegate.level()).getBlockEntity(BlockPos.ZERO);
            HeatProbe prepared = spy(delegate);
            ResourceLocation recipeId = ResourceLocation.parse("test:heat");
            doReturn(true).when(prepared).validateAndInit(null, recipeId, null, BlockPos.ZERO);
            doReturn(false).when((Heatable) machine).isHeated(delegate.level(), BlockPos.ZERO);
            assertEquals(PreparationState.RETRY,
                    prepared.prepare(null, recipeId, null, BlockPos.ZERO).state());
            doReturn(true).when((Heatable) machine).isHeated(delegate.level(), BlockPos.ZERO);
            assertEquals(PreparationState.READY,
                    prepared.prepare(null, recipeId, null, BlockPos.ZERO).state());
        }

        @Test
        void missingMethodFailedInvocationAndMissingContextRejectMachine() {
            HeatProbe delegate = new HeatProbe(mock(ServerLevel.class));
            assertFalse(delegate.isHeated(mock(BlockEntity.class)));
            assertFalse(delegate.isHeated(null));
            BlockEntity broken = mock(BlockEntity.class, withSettings().extraInterfaces(Heatable.class));
            doThrow(new IllegalStateException("heat unavailable"))
                    .when((Heatable) broken).isHeated(delegate.level(), BlockPos.ZERO);
            assertFalse(delegate.isHeated(broken));
            assertFalse(new HeatProbe(null).isHeated(broken));
        }
    }

    public interface Heatable {
        default boolean isHeated(Level level, BlockPos pos) { return false; }
    }

    private static class HeatProbe extends CookingPotBatchDelegate {
        HeatProbe(ServerLevel level) {
            myLevel = level;
            myPos = BlockPos.ZERO;
        }

        ServerLevel level() { return myLevel; }
    }

    @Nested
    class CookingPotInputBufferTest extends BootstrapTest {

        @Test
        void capacityUsesTheTightestIngredientContainerOrOutputSlot() {
            List<InputBufferContract.InputSlot> inputs = List.of(
                    slot("slot:0", 0, 1, 64),
                    slot("slot:1", 1, 2, 32),
                    slot("slot:2", 7, 1, 12));

            assertEquals(12, CookingPotBatchDelegate.bufferedOperationCapacity(
                    64, inputs, 1, 64));
            assertEquals(7, CookingPotBatchDelegate.bufferedOperationCapacity(
                    64, inputs, 2, 14));
        }

        @Test
        void invalidPerOperationCountsDisableBuffering() {
            List<InputBufferContract.InputSlot> inputs = List.of(
                    slot("slot:0", 0, 0, 64));

            assertEquals(0, CookingPotBatchDelegate.bufferedOperationCapacity(
                    64, inputs, 1, 64));
        }

        @Test
        void copperCupConversionUsesDoubledContainerAndOutputCounts() {
            List<InputBufferContract.InputSlot> inputs = List.of(
                    slot("slot:0", 0, 1, 64),
                    slot("slot:1", 5, 2, 64));

            assertEquals(32, CookingPotBatchDelegate.bufferedOperationCapacity(
                    64, inputs, 2, 64));
            assertEquals(12, CookingPotBatchDelegate.bufferedOperationCapacity(
                    12, inputs, 2, 64));
        }

        @Test
        void structuredSettlementCollectsTheRealOutputForCookingAndCopperPots() {
            for (CookingPotBatchDelegate delegate : List.of(
                    spy(new CookingPotBatchDelegate()), spy(new MinersDelightCopperPotBatchDelegate()))) {
                boolean copperPot = delegate instanceof MinersDelightCopperPotBatchDelegate;
                String portId = copperPot
                        ? "miners_delight:copper_pot:output" : "farmersdelight:cooking_pot:output";
                OutputContract contract = new OutputContract(List.of(new OutputContract.Port(
                        portId, copperPot ? 6 : 8, new ItemStack(Items.APPLE), 1,
                        OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)));
                ServerPlayer player = mock(ServerPlayer.class);
                doReturn(contract).when(delegate).outputContract();
                doReturn(OperationOutputSource.single(p -> new ItemStack(Items.APPLE, 6), delegate.outputContract())).when(delegate).outputSource();

                List<OutputAccounting.CollectedOutput> outputs = delegate.outputSource().collectFinal(player).ports();
                assertEquals(1, outputs.size());
                assertEquals(portId, outputs.get(0).portId());
                assertEquals(6, outputs.get(0).stack().getCount());
                assertTrue(OutputAccounting.assess(contract, 6, outputs).complete());
            }
        }

        private static InputBufferContract.InputSlot slot(String id, int slot,
                                                           int perOperation, int capacity) {
            return new InputBufferContract.InputSlot(id, slot, new ItemStack(Items.APPLE),
                    perOperation, capacity, InputConsumption.consumed());
        }
    }

    @Nested
    class CuttingBoardPlanCheckTest extends BootstrapTest {
        @Test
        void plannedToolOutputDoesNotBlockExecution() {
            PlanStep craftTool = new PlanStep(
                    new ResourceLocation("test", "craft_cutting_tool"),
                    new ItemStack(Items.IRON_SWORD), 1,
                    List.of(new ItemStack(Items.IRON_INGOT)));

            CuttingBoardBatchDelegate.ToolPlanCheck check =
                    CuttingBoardBatchDelegate.missingToolCheck(
                            Ingredient.of(Items.IRON_SWORD), List.of(craftTool));

            assertFalse(check.blocksExecution());
            assertEquals(1, check.warnings().size());
        }

        @Test
        void absentAndUnplannedToolStillBlocksExecution() {
            CuttingBoardBatchDelegate.ToolPlanCheck check =
                    CuttingBoardBatchDelegate.missingToolCheck(
                            Ingredient.of(Items.IRON_SWORD), List.of());

            assertTrue(check.blocksExecution());
            assertEquals(1, check.warnings().size());
        }
    }

    @Nested
    class CuttingBoardStartFailureDetailTest extends BootstrapTest {
        @Test
        void freshDelegateReportsNoStartFailure() {
            assertNull(new CuttingBoardBatchDelegate().lastStartFailureDetail());
        }

        @Test
        void rejectedStartExposesReasonForTheCraftLogAndFailureReport() {
            CuttingBoardBatchDelegate delegate = new CuttingBoardBatchDelegate();

            try (ExtractionLedger ledger = ExtractionLedger.external()) {
                // 未经过 validateAndInit 时配方尚未解析，启动必须被拒绝；
                // 该分支在触碰玩家与方块实体之前返回，因此可以传入 null 玩家。
                boolean started = delegate.startPreparedOperation(null, List.of(), ledger);

                assertFalse(started);
            }
            String detail = delegate.lastStartFailureDetail();
            assertNotNull(detail);
            assertTrue(detail.contains("cutting board"), detail);
            assertTrue(detail.contains("recipe"), detail);
        }
    }

    @Nested
    class FarmersDelightCuttingBoardConsumptionTest extends BootstrapTest {
        @Test
        void toolIsDurabilityStateAndScalesAcrossMultipleTools() {
            List<IngredientSpec> specs = FarmersDelightRecipeHandler.cuttingBoardIngredients(
                    Ingredient.of(Items.CARROT), Ingredient.of(Items.IRON_SWORD));

            IngredientSpec tool = specs.get(1);
            assertEquals(DemandRole.DURABILITY, tool.role());
            assertEquals(2, RecipeConsumption.requiredCount(tool, 300));
        }

        @Test
        void nonDamageableToolIsOnlyRequiredOncePerBatch() {
            List<IngredientSpec> specs = FarmersDelightRecipeHandler.cuttingBoardIngredients(
                    Ingredient.of(Items.CARROT), Ingredient.of(Items.FLINT));

            IngredientSpec tool = specs.get(1);
            assertEquals(DemandRole.DURABILITY, tool.role());
            // 不可损坏的工具运行时可无限次使用，批量时不该要求 N 个。
            assertEquals(1, RecipeConsumption.requiredCount(tool, 64));
        }

        @Test
        void durabilityToolCanBeProducedRecursively() {
            List<IngredientSpec> specs = FarmersDelightRecipeHandler.cuttingBoardIngredients(
                    Ingredient.of(Items.CARROT), Ingredient.of(Items.IRON_SWORD));

            List<IngredientSpec> recursive =
                    FarmersDelightRecipeHandler.cuttingBoardGraphIngredients(specs);

            assertEquals(2, recursive.size());
            assertEquals(DemandRole.CONSUMED, recursive.get(0).role());
            assertEquals(DemandRole.DURABILITY, recursive.get(1).role());
        }
    }

}
