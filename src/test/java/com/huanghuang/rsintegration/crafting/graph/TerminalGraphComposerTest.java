package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;

import com.huanghuang.rsintegration.crafting.model.OutputKind;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalGraphComposerTest extends BootstrapTest {

    @Test
    void embedsProducerAndInitialRootsIntoTerminalNode() {
        NodeId producerId = new NodeId(4);
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        MaterialKey stick = MaterialKey.of(new ItemStack(Items.STICK));
        OutputPortId producerOutput = new OutputPortId(producerId, 0);
        CraftNode producer = node(producerId, "producer", List.of(), List.of(
                OutputDeclaration.item(producerOutput, iron, 2, OutputKind.PRIMARY)));
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(producer), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.IRON_INGOT), 2, 0,
                        new ItemStack(Items.IRON_INGOT), List.of(new RootAllocation(
                        new MaterialSource.ProducerOutput(producerOutput), iron, 2))),
                new RootDemand(Ingredient.of(Items.STICK), 1, 0,
                        new ItemStack(Items.STICK), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(stick), stick, 1)))),
                List.of(), List.of(producerId));

        CraftPlanGraph result = TerminalGraphComposer.compose(base,
                step("terminal", 1), terminalOutput(new ItemStack(Items.IRON_SWORD)));

        NodeId terminalId = new NodeId(5);
        assertEquals(List.of(producerId, terminalId), result.topologicalOrder());
        assertEquals(List.of(producerId), result.dependenciesOf(terminalId).stream().toList());
        assertEquals(2, result.nodesById().get(terminalId).inputs().size());
        assertEquals(1, result.rootDemands().size());
        assertEquals(Items.IRON_SWORD, result.rootDemands().get(0).displayHint().getItem());
        CraftPlanValidator.validate(result);
    }

    @Test
    void consumesOneCatalystForEightInputsAndTwoForNine() {
        var catalyst = MaterialKey.of(new ItemStack(Items.AMETHYST_SHARD));
        var input = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var taggedStack = new ItemStack(Items.IRON_INGOT);
        taggedStack.getOrCreateTag().putInt("source", 3);
        var tagged = MaterialKey.of(taggedStack);
        for (int count : List.of(8, 9)) {
            int catalysts = count == 8 ? 1 : 2;
            CraftPlanGraph base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                    new RootDemand(Ingredient.of(Items.AMETHYST_SHARD), catalysts, 0,
                            catalyst.toStack(1), List.of(new RootAllocation(
                            new MaterialSource.InitialPool(catalyst), catalyst, catalysts))),
                    new RootDemand(Ingredient.of(Items.IRON_INGOT), count, 0, input.toStack(1), List.of(
                            new RootAllocation(new MaterialSource.InitialPool(input), input, 6),
                            new RootAllocation(new MaterialSource.InitialPool(tagged), tagged, count - 6)))),
                    List.of(), List.of());

            var graph = BatchedTerminalGraphComposer.compose(base, step("smoker", count),
                    terminalOutput(new ItemStack(Items.GOLD_INGOT)), 8, 10,
                    operations -> new long[]{1, operations});

            assertEquals(count == 8 ? List.of(8) : List.of(8, 1),
                    graph.nodes().stream().map(CraftNode::executions).toList());
            assertEquals(1L, graph.nodes().get(0).inputs().get(0).quantity());
            assertEquals(DemandRole.CONSUMED, graph.nodes().get(0).inputs().get(0).role());
            assertEquals(2L, graph.nodes().get(0).inputs().get(2).quantity());
            assertEquals(tagged, MaterialKey.of(graph.nodes().get(0).inputs().get(2).displayHint()));
            assertEquals(count, graph.rootDemands().stream().mapToLong(RootDemand::quantity).sum());
            assertEquals(catalysts, graph.allocations().stream().filter(it -> it.material().equals(catalyst))
                    .mapToLong(MaterialAllocation::quantity).sum());
        }
    }

    @Test
    void dispatchesFrozenRunsInMachineOrderWithoutInventingInventory() {
        var stock = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.IRON_INGOT), 3, 0, stock.toStack(1), List.of(
                        new RootAllocation(new MaterialSource.InitialPool(stock), stock, 3)))),
                List.of(), List.of());
        record Nutrients(int before) implements CraftNode.MachineState {}
        var dimension = new ResourceLocation("minecraft:overworld");
        var firstTarget = new CraftNode.MachineTarget(dimension, BlockPos.ZERO, new Nutrients(8));
        var nextTarget = new CraftNode.MachineTarget(dimension, BlockPos.ZERO, new Nutrients(4));
        var otherTarget = new CraftNode.MachineTarget(dimension, BlockPos.ZERO.east(), new Nutrients(4));
        var graph = BatchedTerminalGraphComposer.compose(base, step("frozen_machine", 3),
                terminalOutput(new ItemStack(Items.GOLD_INGOT)), List.of(
                        new BatchedTerminalGraphComposer.Batch(1, new long[]{1}, firstTarget),
                        new BatchedTerminalGraphComposer.Batch(1, new long[]{1}, nextTarget),
                        new BatchedTerminalGraphComposer.Batch(1, new long[]{1}, otherTarget)), 3);
        graph = SupplementalGraph.relocate(CraftPlanGraphCompactor.compact(graph, ignored -> true), 6);
        var first = new NodeId(6);
        var second = new NodeId(7);
        var other = new NodeId(8);
        assertEquals(new CraftNode.PhysicalRun(nextTarget, first), graph.nodesById().get(second).physicalRun());
        assertEquals(3, graph.allocations().size());
        assertTrue(graph.allocations().stream().allMatch(allocation -> allocation.material().equals(stock)
                && allocation.source() instanceof MaterialSource.InitialPool));
        var scheduler = new DagScheduler(graph);
        assertEquals(List.of(first, other), scheduler.claimReady(3));
        scheduler.succeed(other);
        assertTrue(scheduler.claimReady(3).isEmpty());
        scheduler.succeed(first);
        assertEquals(List.of(second), scheduler.claimReady(3));
    }

    @Test
    void frozenRunWindowsKeepEachPortSourceFuelAndMachinePredecessor() {
        record Fingerprint(int tick) implements CraftNode.MachineState {}
        var random = new Random(8725291L);
        var targets = new NodeId[2];
        var dimension = new ResourceLocation("minecraft:overworld");
        var upstream = new NodeId(17);
        var upstreamPort = new OutputPortId(upstream, 0);
        var iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var recipe = node(upstream, "upstream", List.of(), List.of(OutputDeclaration.item(
                upstreamPort, iron, 1, OutputKind.PRIMARY)));
        var external = new ResourceLocation("test:alternate_source");
        var demands = new ArrayList<RootDemand>();
        var roots = new ArrayList<IngredientRef>();
        var runs = new ArrayList<FrozenTerminalPlan.Run>();
        var expected = new ArrayList<MaterialAllocation>();
        var physical = new ArrayList<CraftNode.PhysicalRun>();
        for (int i = 0; i < 128; i++) {
            int machine = random.nextInt(2);
            var target = new CraftNode.MachineTarget(dimension, BlockPos.ZERO.east(machine), new Fingerprint(i));
            physical.add(new CraftNode.PhysicalRun(target, targets[machine]));
            var id = new NodeId(18 + i);
            targets[machine] = id;
            int ports = 1 + random.nextInt(3);
            for (int p = 0; p < ports; p++) {
                var stack = new ItemStack(Items.IRON_INGOT);
                if (i != 0 || p != 0) stack.getOrCreateTag().putInt("grade", random.nextInt(5));
                var key = MaterialKey.of(stack);
                long quantity = i == 127 ? (long) Integer.MAX_VALUE + 31 : 2 + random.nextInt(64);
                roots.add(new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(stack, true)), quantity));
                var first = i == 0 && p == 0 ? new MaterialSource.ProducerOutput(upstreamPort)
                        : new MaterialSource.InitialPool(key);
                var supply = List.of(new RootAllocation(first, key, 1),
                        new RootAllocation(new MaterialSource.InitialPool(key, external), key, quantity - 1));
                demands.add(new RootDemand(Ingredient.of(stack), quantity, 0, stack, supply));
                for (var lot : supply) {
                    expected.add(new MaterialAllocation(new AllocationId(expected.size()), new InputPortId(id, p),
                            lot.source(), lot.material(), lot.quantity()));
                }
            }
            var fuel = new ArrayList<FrozenTerminalPlan.Fuel>();
            for (int f = 0, n = random.nextInt(3); f < n; f++) {
                var stack = new ItemStack(Items.CHARCOAL);
                stack.getOrCreateTag().putInt("grade", i + f);
                var key = MaterialKey.of(stack);
                fuel.add(new FrozenTerminalPlan.Fuel(StackKey.of(stack, true), 1 + f));
                expected.add(new MaterialAllocation(new AllocationId(expected.size()), new InputPortId(id, ports + f),
                        new MaterialSource.InitialPool(key), key, 1 + f));
            }
            runs.add(new FrozenTerminalPlan.Run(1, ports, fuel, target));
        }

        var prefix = new CraftPlanGraph(1, List.of(recipe), List.of(), demands, List.of(), List.of(upstream));
        var graph = new FrozenTerminalPlan(roots, runs).compose(prefix, step("machine", runs.size()),
                terminalOutput(new ItemStack(Items.GOLD_INGOT)), runs.size() + 1);
        assertEquals(expected, graph.allocations());
        assertEquals(physical, graph.nodes().subList(1, graph.nodes().size()).stream().map(CraftNode::physicalRun).toList());
        for (int i = 0; i < runs.size(); i++) {
            var node = graph.nodes().get(i + 1);
            assertEquals(node.id(), graph.topologicalOrder().get(i + 1));
            assertEquals(runs.get(i).slots() + runs.get(i).fuel().size(), node.inputs().size());
            assertTrue(node.inputs().stream().allMatch(p -> p.slotBinding() == MachineSlotBinding.WHOLE_BATCH));
            assertEquals(List.of(new RootAllocation(new MaterialSource.ProducerOutput(new OutputPortId(node.id(), 0)),
                    MaterialKey.of(new ItemStack(Items.GOLD_INGOT)), 1)), graph.rootDemands().get(i).allocations());
        }
    }

    @Test
    void batchPortsRejectInvalidIndicesAndDoNotExposeTheirArrays() {
        assertThrows(IllegalArgumentException.class, () -> new BatchedTerminalGraphComposer.Batch(
                1, Integer.MAX_VALUE, new int[]{Integer.MAX_VALUE}, new long[]{1}, null));
        assertThrows(IllegalArgumentException.class, () -> new BatchedTerminalGraphComposer.Batch(
                1, 4, new int[]{-1}, new long[]{1}, null));
        assertThrows(IllegalArgumentException.class, () -> new BatchedTerminalGraphComposer.Batch(
                1, 4, new int[]{2, 2}, new long[]{1, 1}, null));
        var amounts = new long[]{17};
        var slots = new int[]{2};
        var batch = new BatchedTerminalGraphComposer.Batch(1, 4, slots, amounts, null);
        slots[0] = 3;
        batch.sourceSlots()[0] = 0;
        assertEquals(2, batch.sourceSlots()[0]);
        amounts[0] = 99;
        batch.inputs()[0] = 0;
        assertEquals(17L, batch.inputs()[0]);
    }

    @Test
    void frozenRunStillRejectsShortOrUnspentPrefixSupply() {
        record Fingerprint() implements CraftNode.MachineState {}
        var stack = new ItemStack(Items.IRON_INGOT);
        var key = MaterialKey.of(stack);
        var root = new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(stack, true)), 2);
        var target = new CraftNode.MachineTarget(new ResourceLocation("minecraft:overworld"), BlockPos.ZERO, new Fingerprint());
        var frozen = new FrozenTerminalPlan(List.of(root), List.of(new FrozenTerminalPlan.Run(1, 1, List.of(), target)));
        for (int supplied : List.of(1, 3)) {
            var demand = new RootDemand(Ingredient.of(stack), supplied, 0, stack,
                    List.of(new RootAllocation(new MaterialSource.InitialPool(key), key, supplied)));
            var prefix = new CraftPlanGraph(1, List.of(), List.of(), List.of(demand), List.of(), List.of());
            var failure = assertThrows(IllegalArgumentException.class, () -> frozen.compose(prefix, step("frozen", 1),
                    terminalOutput(new ItemStack(Items.GOLD_INGOT)), 1));
            assertEquals(supplied == 1 ? "物理批次材料不足" : "物理批次未分配所有计划材料", failure.getMessage());
        }
        var taggedStack = stack.copy();
        taggedStack.getOrCreateTag().putInt("grade", 1);
        var tagged = MaterialKey.of(taggedStack);
        var mixed = new RootDemand(Ingredient.of(Items.IRON_INGOT), 2, 0, stack, List.of(
                new RootAllocation(new MaterialSource.InitialPool(key), key, 1),
                new RootAllocation(new MaterialSource.InitialPool(tagged), tagged, 1)));
        var prefix = new CraftPlanGraph(1, List.of(), List.of(), List.of(mixed), List.of(), List.of());
        var failure = assertThrows(IllegalArgumentException.class, () -> frozen.compose(prefix, step("frozen", 1),
                terminalOutput(new ItemStack(Items.GOLD_INGOT)), 1));
        assertEquals("冻结机器槽位含不同材料变体", failure.getMessage());
    }

    @Test
    void preservesCatalystRoleOnTerminalInputs() {
        MaterialKey catalyst = MaterialKey.of(new ItemStack(Items.BUCKET));
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.BUCKET), 1, 0,
                        new ItemStack(Items.BUCKET), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(catalyst), catalyst, 1)),
                        DemandRole.CATALYST)), List.of(), List.of());

        CraftPlanGraph result = TerminalGraphComposer.compose(base,
                step("catalyst_terminal", 1), terminalOutput(new ItemStack(Items.CAKE)));

        CraftNode terminal = result.nodes().get(0);
        assertEquals(DemandRole.CATALYST, terminal.inputs().get(0).role());
    }

    @Test
    void scalesTerminalOutputByExecutionsAndUsesNonCollidingAllocationIds() {
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        NodeId existingId = new NodeId(2);
        InputPortId existingInput = new InputPortId(existingId, 0);
        CraftNode existing = node(existingId, "existing", List.of(new InputDemand(existingInput,
                Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED,
                new ItemStack(Items.IRON_INGOT))), List.of());
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(existing), List.of(
                new MaterialAllocation(new AllocationId(8), existingInput,
                        new MaterialSource.InitialPool(iron), iron, 1)), List.of(
                new RootDemand(Ingredient.of(Items.IRON_INGOT), 3, 0,
                        new ItemStack(Items.IRON_INGOT), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(iron), iron, 3)))), List.of(), List.of(existingId));

        CraftPlanGraph result = TerminalGraphComposer.compose(base,
                step("terminal", 3), terminalOutput(new ItemStack(Items.DIAMOND, 2)));

        CraftNode terminal = result.nodesById().get(new NodeId(3));
        assertEquals(3, terminal.executions());
        assertEquals(6, terminal.outputs().get(0).quantity());
        assertEquals(9, result.allocations().get(1).id().value());
    }

    @Test
    void preservesExactNbtIdentityForTerminalOutput() {
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.IRON_INGOT), 1, 0,
                        new ItemStack(Items.IRON_INGOT), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(iron), iron, 1)))), List.of(), List.of());
        ItemStack target = new ItemStack(Items.DIAMOND_SWORD);
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("variant", "requested");
        target.setTag(tag);

        CraftPlanGraph result = TerminalGraphComposer.compose(
                base, step("terminal", 1), terminalOutput(target));

        OutputDeclaration output = result.nodes().get(0).outputs().get(0);
        assertEquals("requested", output.material().toStack(1).getTag().getString("variant"));
        assertEquals(output.material(), result.rootDemands().get(0).allocations().get(0).material());
    }

    @Test
    void composesKnownTerminalOutputAsPrimary() {
        MaterialKey geode = MaterialKey.of(new ItemStack(Items.PRISMARINE));
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.PRISMARINE), 1, 0,
                        new ItemStack(Items.PRISMARINE), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(geode), geode, 1)))), List.of(), List.of());

        CraftPlanGraph result = TerminalGraphComposer.compose(base, step("known", 1),
                terminalOutput(new ItemStack(Items.SNIFFER_EGG)));

        assertEquals(OutputKind.PRIMARY, result.nodes().get(0).outputs().get(0).kind());
        CraftPlanValidator.validate(result);
    }

    @Test
    void preservesSecondaryTerminalOutputsInTheExecutionGraph() {
        MaterialKey geode = MaterialKey.of(new ItemStack(Items.PRISMARINE));
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.PRISMARINE), 1, 0,
                        new ItemStack(Items.PRISMARINE), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(geode), geode, 1)))), List.of(), List.of());

        CraftPlanGraph result = TerminalGraphComposer.compose(base, step("known", 2),
                List.of(
                        TerminalGraphComposer.TerminalOutput.item(
                                MaterialKey.of(new ItemStack(Items.DIAMOND)), 2, OutputKind.PRIMARY),
                        TerminalGraphComposer.TerminalOutput.item(
                                MaterialKey.of(new ItemStack(Items.EXPERIENCE_BOTTLE)),
                                1, OutputKind.SECONDARY)));

        CraftNode terminal = result.nodes().get(0);
        assertEquals(2, terminal.outputs().size());
        assertEquals(OutputKind.SECONDARY, terminal.outputs().get(1).kind());
        assertEquals(2, terminal.outputs().get(1).quantity());
        MaterialSource rootSource = result.rootDemands().get(0).allocations().get(0).source();
        assertTrue(rootSource instanceof MaterialSource.ProducerOutput);
        assertEquals(terminal.outputs().get(0).id(),
                ((MaterialSource.ProducerOutput) rootSource).outputPort());
        CraftPlanValidator.validate(result);
    }

    @Test
    void preservesFluidResourceIdentityOnTerminalOutput() {
        MaterialKey input = MaterialKey.of(
                new ItemStack(Items.PRISMARINE));
        CraftPlanGraph base = new CraftPlanGraph(
                1,
                List.of(),
                List.of(),
                List.of(new RootDemand(
                        Ingredient.of(Items.PRISMARINE),
                        1,
                        0,
                        new ItemStack(Items.PRISMARINE),
                        List.of(new RootAllocation(
                                new MaterialSource.InitialPool(input),
                                input,
                                1))
                )),
                List.of(),
                List.of()
        );
        IntegrationResourceKey water =
                IntegrationResourceKey.fluid(
                        new FluidStack(Fluids.WATER, 1));
        MaterialKey token = MaterialKey.of(
                FluidTokenItem.token(
                        InkFluidTestFixtures.tokenItem(),
                        new FluidStack(Fluids.WATER, 1)
                )
        );

        CraftPlanGraph result = TerminalGraphComposer.compose(
                base,
                step("fluid_terminal", 1),
                List.of(new TerminalGraphComposer.TerminalOutput(
                        token,
                        750,
                        750,
                        750,
                        OutputKind.PRIMARY,
                        OutputProbability.guaranteed(),
                        false,
                        null,
                        water
                ))
        );

        assertEquals(water,
                result.nodes().get(0).outputs().get(0).resource());
        CraftPlanValidator.validate(result);
    }

    @Test
    void probabilisticTerminalOutputKeepsZeroLowerBoundAndRetryBudget() {
        MaterialKey geode = MaterialKey.of(new ItemStack(Items.PRISMARINE));
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.PRISMARINE), 1, 0,
                        new ItemStack(Items.PRISMARINE), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(geode), geode, 1)))), List.of(), List.of());
        OutputProbability probability = OutputProbability.dynamic(null, 12, "terminal:test");

        CraftPlanGraph result = TerminalGraphComposer.compose(base, step("probability", 1),
                List.of(TerminalGraphComposer.TerminalOutput.item(
                        MaterialKey.of(new ItemStack(Items.DIAMOND)), 1,
                        OutputKind.PRIMARY, probability, false)));

        OutputDeclaration output = result.nodes().get(0).outputs().get(0);
        assertEquals(0, output.minimumQuantity());
        assertEquals(1, output.maximumQuantity());
        assertEquals(probability, output.probability());
        CraftPlanValidator.validate(result);
    }

    @Test
    void terminalOutputRangeAndSourceInputArePreservedByExecutionGraph() {
        MaterialKey geode = MaterialKey.of(new ItemStack(Items.PRISMARINE));
        CraftPlanGraph base = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.PRISMARINE), 1, 0,
                        new ItemStack(Items.PRISMARINE), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(geode), geode, 1)))),
                List.of(), List.of());

        CraftPlanGraph result = TerminalGraphComposer.compose(
                base,
                step("range", 2),
                List.of(TerminalGraphComposer.TerminalOutput.item(
                        MaterialKey.of(new ItemStack(Items.DIAMOND)),
                        2,
                        1,
                        3,
                        OutputKind.PRIMARY,
                        OutputProbability.guaranteed(),
                        false,
                        0
                ))
        );

        CraftNode terminal = result.nodes().get(0);
        OutputDeclaration output = terminal.outputs().get(0);
        assertEquals(4L, output.quantity());
        assertEquals(2L, output.minimumQuantity());
        assertEquals(6L, output.maximumQuantity());
        assertEquals(terminal.inputs().get(0).id(), output.sourceInput());
        CraftPlanValidator.validate(result);
    }

    @Test
    void rejectsUnresolvedOrUnknownTerminalShape() {
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        CraftPlanGraph unresolved = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.IRON_INGOT), 1, 1,
                        new ItemStack(Items.IRON_INGOT), List.of())), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> TerminalGraphComposer.compose(
                unresolved, step("terminal", 1),
                terminalOutput(new ItemStack(Items.IRON_SWORD))));

        CraftPlanGraph resolved = new CraftPlanGraph(1, List.of(), List.of(), List.of(
                new RootDemand(Ingredient.of(Items.IRON_INGOT), 1, 0,
                        new ItemStack(Items.IRON_INGOT), List.of(new RootAllocation(
                        new MaterialSource.InitialPool(iron), iron, 1)))), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> TerminalGraphComposer.compose(
                resolved, step("terminal", 1), List.of()));
    }

    @Test
    void ordinaryTerminalStillRequiresStaticInputsAndPrimaryOutput() {
        CraftPlanGraph empty = new CraftPlanGraph(
                1, List.of(), List.of(), List.of(), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> TerminalGraphComposer.compose(
                empty, step("terminal", 1), terminalOutput(new ItemStack(Items.DIAMOND))));
        assertThrows(IllegalArgumentException.class, () -> TerminalGraphComposer.compose(
                empty, step("terminal", 1), List.of()));
    }

    private static List<TerminalGraphComposer.TerminalOutput> terminalOutput(
            ItemStack stack
    ) {
        return List.of(TerminalGraphComposer.TerminalOutput.item(
                MaterialKey.of(stack), stack.getCount(), OutputKind.PRIMARY));
    }

    private static ResolutionStep step(String path, int executions) {
        return new ResolutionStep(new ResourceLocation("test", path),
                ModType.GENERIC, new ResourceLocation("test", "type"),
                List.of(), List.of(), false, executions);
    }

    private static CraftNode node(NodeId id, String path, List<InputDemand> inputs,
                                  List<OutputDeclaration> outputs) {
        return new CraftNode(id, new ResourceLocation("test", path), ModType.GENERIC.id(),
                new ResourceLocation("test", "type"), 1, List.of(), List.of(), false,
                null, null, inputs, outputs);
    }
}
