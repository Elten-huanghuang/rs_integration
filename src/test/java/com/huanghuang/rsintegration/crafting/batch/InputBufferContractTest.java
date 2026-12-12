package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class InputBufferContractTest extends BootstrapTest {

    @Test
    void keepsProbabilisticOutputMetadataWhenBuildingDispatchPlan() {
        InputBufferContract contract = new InputBufferContract(16,
                List.of(new InputBufferContract.InputSlot(
                        "input", 0, new ItemStack(Items.IRON_INGOT), 1, 64,
                        InputConsumption.consumed())),
                List.of(new OutputContract.Port(
                        "bonus", 2, new ItemStack(Items.DIAMOND), 0,
                        OutputContract.Kind.SECONDARY,
                        OutputContract.Source.SLOT, 0, 2,
                        OutputProbability.probabilistic(0.25D, 4, "bonus"),
                        false, null)));

        OutputContract.Port output = contract.plan(4).outputs().get(0);

        assertEquals(2, output.maximumPerOperation());
        assertEquals(OutputProbability.Mode.PROBABILISTIC, output.probability().mode());
    }

    @Test
    void contractPlansSlotAndPortIdentities() {
        InputBufferContract contract = new InputBufferContract(64,
                List.of(
                        new InputBufferContract.InputSlot(
                                "ore", 0, new ItemStack(Items.IRON_INGOT), 1, 64,
                                InputConsumption.consumed()),
                        new InputBufferContract.InputSlot(
                                "catalyst", 4, new ItemStack(Items.BUCKET), 1, 1,
                                InputConsumption.catalyst())),
                List.of(
                        new OutputContract.Port(
                                "product", 2, new ItemStack(Items.IRON_NUGGET), 9,
                                OutputContract.Kind.PRIMARY,
                                OutputContract.Source.SLOT, 9, 9,
                                OutputProbability.guaranteed(), false, null),
                        new OutputContract.Port(
                                "byproduct", 6, new ItemStack(Items.FLINT), 1,
                                OutputContract.Kind.SECONDARY,
                                OutputContract.Source.WORLD, 1, 1,
                                OutputProbability.guaranteed(), false, null)));

        InputBufferPlan plan = contract.plan(8);

        assertTrue(contract.enabled());
        assertEquals(8, plan.operations());
        assertEquals("ore", plan.inputs().get(0).entryId());
        assertEquals(8, plan.inputs().get(0).stack().getCount());
        assertEquals(InputConsumption.Kind.CONSUMED,
                plan.inputs().get(0).consumption().kind());
        assertEquals("catalyst", plan.inputs().get(1).entryId());
        assertEquals(1, plan.inputs().get(1).stack().getCount());
        assertEquals(InputConsumption.Kind.CATALYST,
                plan.inputs().get(1).consumption().kind());
        assertEquals("product", plan.outputs().get(0).portId());
        assertEquals(72, plan.outputs().get(0).perOperation() * plan.operations());
        assertEquals(OutputContract.Kind.SECONDARY, plan.outputs().get(1).kind());
        assertEquals(OutputContract.Source.WORLD, plan.outputs().get(1).source());

        OutputContract outputContract = plan.outputContract();
        assertEquals(List.of("product", "byproduct"), outputContract.ports().stream()
                .map(OutputContract.Port::portId).toList());
        assertEquals(OutputContract.Source.WORLD, outputContract.ports().get(1).source());
    }

    @Test
    void noneDoesNotProduceABufferPlan() {
        assertFalse(InputBufferContract.none().enabled());
        assertFalse(InputBufferContract.none().plan(4).enabled());
    }

    @Test
    void rejectsDuplicatePhysicalInputSlots() {
        assertThrows(IllegalArgumentException.class, () -> new InputBufferContract(2,
                List.of(
                        new InputBufferContract.InputSlot(
                                "first", 0, new ItemStack(Items.IRON_INGOT), 1, 64,
                                InputConsumption.consumed()),
                        new InputBufferContract.InputSlot(
                                "second", 0, new ItemStack(Items.COAL), 1, 64,
                                InputConsumption.consumed())),
                List.of()));
    }

    @Test
    void resolvedInputsKeepThePlannedSlotsAndRejectCountMismatch() {
        InputBufferPlan plan = new InputBufferPlan(4,
                List.of(new InputBufferPlan.InputSlot(
                        "ore", 0, new ItemStack(Items.IRON_INGOT, 4), 1,
                        InputConsumption.consumed())),
                List.of());

        InputBufferPlan resolved = plan.withResolvedInputs(
                List.of(new ItemStack(Items.RAW_IRON, 4)));

        assertTrue(resolved.enabled());
        assertEquals(0, resolved.inputs().get(0).slot());
        assertTrue(resolved.inputs().get(0).stack().is(Items.RAW_IRON));
        assertFalse(plan.withResolvedInputs(List.of(new ItemStack(Items.RAW_IRON, 3))).enabled());
    }

    @Test
    void oneReservationBindsBothPhysicalLanesWithoutDuplicatingItems() {
        InputBufferContract contract = new InputBufferContract(64,
                List.of(
                        new InputBufferContract.InputSlot(
                                "slot:0", 3, new ItemStack(Items.IRON_INGOT), 1, 64,
                                InputConsumption.consumed()),
                        new InputBufferContract.InputSlot(
                                "slot:0", 4, new ItemStack(Items.IRON_INGOT), 1, 64,
                                InputConsumption.consumed())), List.of());
        ItemStack reserved = new ItemStack(Items.RAW_IRON, 63);
        reserved.getOrCreateTag().putString("batch", "test");
        MaterialPlan materials = MaterialPlan.graphSlots(List.of(
                new IngredientSpec(Ingredient.of(Items.RAW_IRON), 1)));

        OperationStartContext context = OperationStartContext.chainReserved(
                mock(ServerPlayer.class), ExtractionLedger.external(), materials,
                List.of(new ReservedMaterial("slot:0", reserved)), contract.plan(63));

        assertTrue(context.buffered());
        assertEquals(List.of(32, 31), context.inputBufferPlan().inputs().stream()
                .map(input -> input.stack().getCount()).toList());
        assertTrue(context.inputBufferPlan().inputs().stream()
                .allMatch(input -> input.stack().is(Items.RAW_IRON)
                        && "test".equals(input.stack().getTag().getString("batch"))));
        assertEquals(63, reserved.getCount());
        for (int count : List.of(62, 64)) {
            assertFalse(contract.plan(63).withResolvedMaterials(List.of(
                    new OperationStartContext.ReservedMaterial(
                            "slot:0", reserved.copyWithCount(count)))).enabled());
        }
    }

    @Nested
    class BatchPlanning {
        @Test
        void plansSingleInputBatch() {
            InputBufferPlan plan = InputBufferContract.plan(64, 64,
                    List.of(consumedInput(0, new ItemStack(Items.IRON_INGOT), 1, 64)),
                    List.of(output(0, new ItemStack(Items.IRON_NUGGET), 9)));

            assertEquals(64, plan.operations());
            assertEquals(64, plan.inputs().get(0).stack().getCount());
            assertEquals(576, plan.outputs().get(0).perOperation() * plan.operations());
        }

        @Test
        void multiInputUsesTheTightestSlotCapacity() {
            InputBufferPlan plan = InputBufferContract.plan(64, 64,
                    List.of(
                            consumedInput(0, new ItemStack(Items.IRON_INGOT), 1, 64),
                            consumedInput(1, new ItemStack(Items.COAL), 1, 8)),
                    List.of());

            assertEquals(8, plan.operations());
            assertEquals(8, plan.inputs().get(0).stack().getCount());
            assertEquals(8, plan.inputs().get(1).stack().getCount());
        }

        @Test
        void reusableInputIsInstalledOnce() {
            InputBufferPlan plan = InputBufferContract.plan(32, 32,
                    List.of(reusableInput(2, new ItemStack(Items.BUCKET), 1, 1)),
                    List.of());

            assertEquals(32, plan.operations());
            assertTrue(plan.inputs().get(0).consumption().reusableWithinWorkerBatch());
            assertEquals(1, plan.inputs().get(0).stack().getCount());
        }

        @Test
        void preservesExplicitInputSlotsAndOutputPorts() {
            InputBufferPlan plan = InputBufferContract.plan(4, 4,
                    List.of(
                            consumedInput(3, new ItemStack(Items.WHEAT), 2, 64),
                            reusableInput(7, new ItemStack(Items.WATER_BUCKET), 1, 1)),
                    List.of(
                            output(5, new ItemStack(Items.BREAD), 1),
                            output(9, new ItemStack(Items.WHEAT), 1)));

            assertEquals(List.of(3, 7), plan.inputs().stream()
                    .map(InputBufferPlan.InputSlot::slot).toList());
            assertEquals(List.of(5, 9), plan.outputs().stream()
                    .map(OutputContract.Port::physicalPort).toList());
            assertEquals(8, plan.inputs().get(0).stack().getCount());
            assertEquals(1, plan.inputs().get(1).stack().getCount());
        }

        @Test
        void rejectsDuplicatePhysicalSlots() {
            assertThrows(IllegalArgumentException.class, () -> InputBufferContract.plan(2, 2,
                    List.of(
                            consumedInput(0, new ItemStack(Items.IRON_INGOT), 1, 64),
                            consumedInput(0, new ItemStack(Items.COAL), 1, 64)),
                    List.of()));
        }

        @Test
        void preservesStableMaterialAndOutputIdentities() {
            InputBufferPlan plan = InputBufferContract.plan(3, 3,
                    List.of(new InputBufferContract.InputSlot(
                            "ore", 4, new ItemStack(Items.IRON_INGOT), 2, 64,
                            InputConsumption.consumed())),
                    List.of(
                            new OutputContract.Port(
                                    "product", 1, new ItemStack(Items.IRON_NUGGET), 1,
                                    OutputContract.Kind.PRIMARY,
                                    OutputContract.Source.SLOT, 1, 1,
                                    OutputProbability.guaranteed(), false, null),
                            new OutputContract.Port(
                                    "slag", 2, new ItemStack(Items.FLINT), 1,
                                    OutputContract.Kind.SECONDARY,
                                    OutputContract.Source.SLOT, 1, 1,
                                    OutputProbability.guaranteed(), false, null)));

            InputBufferPlan.InputSlot input = plan.inputs().get(0);
            assertEquals("ore", input.entryId());
            assertEquals(2, input.perOperation());
            assertEquals(6, input.stack().getCount());

            assertEquals("product", plan.outputs().get(0).portId());
            assertEquals(1, plan.outputs().get(0).perOperation());
            assertEquals(OutputContract.Kind.PRIMARY, plan.outputs().get(0).kind());
            assertEquals("slag", plan.outputs().get(1).portId());
            assertEquals(OutputContract.Kind.SECONDARY, plan.outputs().get(1).kind());
        }

        @Test
        void rejectsDuplicateStableInputIdentity() {
            assertThrows(IllegalArgumentException.class, () -> InputBufferContract.plan(2, 2,
                    List.of(
                            new InputBufferContract.InputSlot(
                                    "same", 0, new ItemStack(Items.IRON_INGOT), 1, 64,
                                    InputConsumption.consumed()),
                            new InputBufferContract.InputSlot(
                                    "same", 1, new ItemStack(Items.COAL), 1, 64,
                                    InputConsumption.consumed())),
                    List.of()));
        }

        @Test
        void distributesOneMaterialAcrossIndependentLanes() {
            List<InputBufferContract.InputSlot> lanes = List.of(
                    lane(3, 64), lane(4, 64));

            InputBufferPlan plan = InputBufferContract.plan(63, 128, lanes, List.of());

            assertEquals(63, plan.operations());
            assertEquals(List.of(32, 31), plan.inputs().stream()
                    .map(input -> input.stack().getCount()).toList());
            assertEquals(1, InputBufferContract.plan(1, 128, lanes, List.of()).inputs().size());
            assertEquals(128, InputBufferContract.plan(200, 128, lanes, List.of()).operations());
        }

        @Test
        void distributedMaterialRespectsEachLaneAndOtherMaterialCapacity() {
            List<InputBufferContract.InputSlot> inputs = List.of(
                    lane(3, 2), lane(4, 64),
                    consumedInput(0, new ItemStack(Items.COAL), 1, 40));

            InputBufferPlan plan = InputBufferContract.plan(64, 64, inputs, List.of());

            assertEquals(40, plan.operations());
            assertEquals(List.of(2, 38, 40), plan.inputs().stream()
                    .map(input -> input.stack().getCount()).toList());
            InputBufferPlan reversed = InputBufferContract.plan(64, 64,
                    List.of(lane(3, 64), lane(4, 2)), List.of());
            assertEquals(List.of(62, 2), reversed.inputs().stream()
                    .map(input -> input.stack().getCount()).toList());
        }

        @Test
        void reusableMaterialsCannotBeDuplicatedAcrossLanes() {
            assertThrows(IllegalArgumentException.class, () -> InputBufferContract.plan(2, 2,
                    List.of(
                            new InputBufferContract.InputSlot(
                                    "tool", 3, new ItemStack(Items.BUCKET), 1, 1,
                                    InputConsumption.catalyst()),
                            new InputBufferContract.InputSlot(
                                    "tool", 4, new ItemStack(Items.BUCKET), 1, 1,
                                    InputConsumption.catalyst())), List.of()));
        }

        private static InputBufferContract.InputSlot lane(int slot, int capacity) {
            return new InputBufferContract.InputSlot("ore", slot,
                    new ItemStack(Items.IRON_INGOT), 1, capacity, InputConsumption.consumed());
        }

        private static InputBufferContract.InputSlot consumedInput(
                int slot, ItemStack stack, int perOperation, int capacity) {
            return new InputBufferContract.InputSlot("legacy:input:" + slot, slot,
                    stack, perOperation, capacity, InputConsumption.consumed());
        }

        private static InputBufferContract.InputSlot reusableInput(
                int slot, ItemStack stack, int perOperation, int capacity) {
            return new InputBufferContract.InputSlot("legacy:input:" + slot, slot,
                    stack, perOperation, capacity, InputConsumption.catalyst());
        }

        private static OutputContract.Port output(
                int port, ItemStack stack, int perOperation) {
            return new OutputContract.Port("legacy:output:" + port, port,
                    stack, perOperation, OutputContract.Kind.PRIMARY,
                    OutputContract.Source.SLOT, perOperation, perOperation,
                    OutputProbability.guaranteed(), false, null);
        }
    }
}
