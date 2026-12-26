package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftTerminalSteps;

import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.DagScheduler;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.service.SelfAmplifyingTerminalGraphComposer;
import com.huanghuang.rsintegration.crafting.graph.TerminalGraphComposer.TerminalOutput;
import com.huanghuang.rsintegration.mods.malum.MalumRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

class SelfAmplifyingTerminalGraphTest extends BootstrapTest {
    @ParameterizedTest
    @CsvSource({"1, 2, false", "3, 4, true"})
    void malumDefaultNbtInheritanceComposesThroughTheRealRecipeHandler(
            int consumed, int produced, boolean tagged) {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        if (tagged) seed.getOrCreateTag().putString("variant", "inherited");
        MalumCopyRecipe recipe = new MalumCopyRecipe(produced);
        MalumRecipeHandler handler = new MalumRecipeHandler();
        Level level = mock(Level.class);
        RecipeManager recipes = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(recipes);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        doReturn(Optional.of(recipe)).when(recipes).byKey(recipe.getId());
        ResolutionStep terminal = new ResolutionStep(recipe.getId(), ModType.byId("malum"),
                new ResourceLocation("malum", "spirit_infusion"), List.of(), List.of(), false, 11);
        assertTrue(handler.hasRuntimeDependentPrimaryNbt(recipe));
        assertEquals(produced, handler.getDeclaredOutputs(recipe, RegistryAccess.EMPTY).get(0).expectedPerOperation());

        CraftPlanGraph graph;
        try (MockedStatic<ModRecipeHandlers> handlers = mockStatic(ModRecipeHandlers.class)) {
            handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                    .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            graph = CraftTerminalSteps.composeEquivalentTerminalGraph(input(seed, consumed, 11, false),
                    terminal, handler.getResultItem(recipe, RegistryAccess.EMPTY), level);
        }

        assertTrue(graph.nodes().stream().flatMap(node -> node.outputs().stream())
                .filter(output -> output.kind() == OutputKind.PRIMARY)
                .allMatch(output -> output.material().equals(MaterialKey.of(seed)) && !output.dynamicIdentity()));
        execute(graph, seed, consumed, produced, 11, consumed, false);
    }

    @Test
    void unknownDynamicNbtAndProbabilisticCopiesStillCannotPromiseSeeds() {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        CraftPlanGraph input = input(seed, 1, 11, false);
        ResolutionStep terminal = new ResolutionStep(new ResourceLocation("test", "unknown_copy"),
                ModType.byId("malum"), new ResourceLocation("test", "infusion"),
                List.of(), List.of(), false, 11);
        TerminalOutput dynamic = TerminalOutput.item(MaterialKey.of(seed), 2, OutputKind.PRIMARY,
                OutputProbability.guaranteed(), true);
        TerminalOutput random = TerminalOutput.item(MaterialKey.of(seed), 2, OutputKind.PRIMARY,
                OutputProbability.probabilistic(0.5, 16, "copy"), false);

        assertThrows(IllegalArgumentException.class, () -> SelfAmplifyingTerminalGraphComposer.tryCompose(
                input, terminal, List.of(dynamic), null));
        assertThrows(IllegalArgumentException.class, () -> SelfAmplifyingTerminalGraphComposer.tryCompose(
                input, terminal, List.of(random), 0));
        ItemStack taggedSeed = seed.copy();
        taggedSeed.getOrCreateTag().putString("variant", "unknown_output");
        assertThrows(IllegalArgumentException.class, () -> SelfAmplifyingTerminalGraphComposer.tryCompose(
                input(taggedSeed, 1, 11, false), terminal, List.of(dynamic), null));
    }

    @ParameterizedTest
    @CsvSource({"1, 2, 11, 1", "5, 12, 37, 5", "3, 4, 1, 3", "2, 3, 97, 59", "20, 21, 100, 20"})
    void machineCopyStagesCanReserveEveryOperationAndDeliverOnlyNetProduction(
            int consumed, int produced, int operations, int stock) {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        CraftPlanGraph input = input(seed, consumed, operations, false);
        CraftPlanGraph graph = compose(input, seed.copyWithCount(produced), operations, ModType.byId("malum"));

        assertEquals(operations, graph.nodes().stream().mapToInt(CraftNode::executions).sum());
        assertEquals(consumed + (long) operations * (produced - consumed),
                graph.rootDemands().get(0).quantity());
        if (consumed == 1 && operations == 11) {
            assertEquals(List.of(1, 2, 4, 4), graph.nodes().stream().map(CraftNode::executions).toList());
        }
        execute(graph, seed, consumed, produced, operations, stock, false);
    }

    @Test
    void genericCompactionKeepsFeedbackEdgesAndCatalystReturns() {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        CraftPlanGraph graph = compose(input(seed, 2, 11, true), seed.copyWithCount(5),
                11, ModType.GENERIC);

        assertTrue(graph.nodes().size() > 1, "有回流依赖的阶段不能压回一个整单节点");
        execute(graph, seed, 2, 5, 11, 2, true);
    }

    @Test
    void exactSeedNbtSurvivesFeedbackWithoutUsingAnotherVariant() {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        CompoundTag tag = new CompoundTag();
        tag.putString("variant", "chosen");
        seed.setTag(tag);
        CraftPlanGraph graph = compose(input(seed, 2, 11, false), seed.copyWithCount(5),
                11, ModType.byId("malum"));

        assertTrue(graph.allocations().stream().filter(allocation -> allocation.material().item() == Items.SLIME_BALL)
                .allMatch(allocation -> allocation.material().equals(MaterialKey.of(seed))));
        execute(graph, seed, 2, 5, 11, 2, false);
    }

    @Test
    void recursivelyProducedSeedsRemainDependenciesOfTheFirstCopyStage() {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        CraftPlanGraph stocked = input(seed, 3, 11, false);
        NodeId producer = new NodeId(4);
        OutputPortId output = new OutputPortId(producer, 0);
        MaterialKey material = MaterialKey.of(seed);
        CraftNode node = new CraftNode(producer, new ResourceLocation("test", "seed_producer"),
                ModType.GENERIC.id(), new ResourceLocation("minecraft", "crafting"),
                1, List.of(), List.of(), false, null, null, List.of(),
                List.of(OutputDeclaration.item(output, material, 3L, OutputKind.PRIMARY)));
        List<RootDemand> roots = new ArrayList<>(stocked.rootDemands());
        roots.set(0, new RootDemand(StrictNBTIngredient.of(seed), 3L, 0L, seed,
                List.of(new RootAllocation(new MaterialSource.ProducerOutput(output), material, 3L))));
        CraftPlanGraph input = new CraftPlanGraph(1, List.of(node), List.of(), roots,
                List.of(), List.of(producer));

        CraftPlanGraph graph = compose(input, seed.copyWithCount(4), 11, ModType.byId("malum"));

        CraftPlanValidator.validate(graph);
        assertEquals(List.of(producer), graph.dependenciesOf(new NodeId(5)).stream().toList());
        assertEquals(14L, graph.rootDemands().get(0).quantity());
        assertFalse(graph.allocations().stream().anyMatch(allocation ->
                allocation.material().item() == Items.SLIME_BALL
                        && allocation.source() instanceof MaterialSource.InitialPool));
    }

    @Test
    void multipleSeedSlotsShareTheSameFeedbackSupply() {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        CraftPlanGraph stocked = input(seed, 3, 11, false);
        List<RootDemand> roots = new ArrayList<>(stocked.rootDemands());
        roots.set(0, root(seed, 2L, DemandRole.CONSUMED));
        roots.add(root(seed, 1L, DemandRole.CONSUMED));
        CraftPlanGraph input = new CraftPlanGraph(1, List.of(), List.of(), roots, List.of(), List.of());

        CraftPlanGraph graph = compose(input, seed.copyWithCount(4), 11, ModType.byId("malum"));

        execute(graph, seed, 3, 4, 11, 3, false);
        graph.nodes().forEach(node -> {
            assertEquals(2L * node.executions(), node.inputs().get(0).quantity());
            assertEquals(node.executions(), node.inputs().get(3).quantity());
        });
    }

    @Test
    void missingOrWrongSeedCannotStartTheFirstStage() {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        CraftPlanGraph graph = compose(input(seed, 3, 11, false), seed.copyWithCount(4),
                11, ModType.byId("malum"));
        MaterialBroker broker = new MaterialBroker();
        publish(broker, seed, 2);
        publish(broker, new ItemStack(Items.DIRT), 44);
        publish(broker, new ItemStack(Items.AMETHYST_SHARD), 704);

        assertFalse(broker.canReserve(requests(graph, graph.topologicalOrder().get(0))));
    }

    @Test
    void ordinaryTagAlternativeDoesNotBecomeASeed() {
        ItemStack seed = new ItemStack(Items.SLIME_BALL);
        RootDemand broad = new RootDemand(Ingredient.of(Items.SLIME_BALL, Items.CLAY_BALL), 1, 0,
                seed, List.of(new RootAllocation(new MaterialSource.InitialPool(MaterialKey.of(seed)),
                MaterialKey.of(seed), 1)));
        CraftPlanGraph input = new CraftPlanGraph(1, List.of(), List.of(), List.of(broad), List.of(), List.of());

        assertEquals(1, compose(input, seed.copyWithCount(2), 11, ModType.GENERIC).nodes().size());
    }

    @Test
    void oldSingleNodeNeedsElevenSeedsAndCannotReserveWithOne() {
        CountedOperationMaterials.Pool pool = new CountedOperationMaterials.Pool()
                .add(CountedOperationMaterials.Origin.INITIAL, new ItemStack(Items.SLIME_BALL), 1);
        assertThrows(IllegalArgumentException.class, () -> new CountedOperationMaterials.Builder(11, 1)
                .add(MaterialPlan.graphSlot(0, new IngredientSpec(Ingredient.of(Items.SLIME_BALL), 1)), pool));
    }

    @Nested
    class PortLookup {
        private static final ResourceLocation RECIPE = ResourceLocation.parse("test:copy");

        @Test
        void inheritedIdentityChecksEverySparseProducerPortAndPreservesSeedOrder() {
            ItemStack seed = new ItemStack(Items.SLIME_BALL);
            seed.getOrCreateTag().putString("variant", "upstream");
            MaterialKey material = MaterialKey.of(seed);
            int lots = 24;
            int operations = 17;
            var nodes = new ArrayList<CraftNode>();
            var order = new ArrayList<NodeId>();
            var stock = new ArrayList<RootAllocation>();
            for (int i = 0; i < lots; i++) {
                NodeId id = new NodeId(i * 3 + 11);
                var port = new OutputPortId(id, i + 17);
                order.add(id);
                nodes.add(producer(id, OutputDeclaration.item(port, material, 1, OutputKind.PRIMARY)));
                stock.add(new RootAllocation(new MaterialSource.ProducerOutput(port), material, 1));
            }
            Collections.reverse(nodes); // 节点列表顺序与拓扑顺序和 ID 顺序不同
            var inputs = List.of(new RootDemand(StrictNBTIngredient.of(seed), lots, 0, seed, stock));
            var step = new ResolutionStep(RECIPE, ModType.GENERIC, null, List.of(), List.of(), false, operations);
            var output = TerminalOutput.item(MaterialKey.of(new ItemStack(Items.SLIME_BALL)), lots + 1,
                    OutputKind.PRIMARY, OutputProbability.guaranteed(), true);
            var base = new CraftPlanGraph(1, nodes, List.of(), inputs, List.of(), order);
            var plan = SelfAmplifyingTerminalGraphComposer.tryCompose(base, step, List.of(output), 0);
            assertNotNull(plan);
            var graph = plan.graph();
            CraftPlanValidator.validate(graph);
            assertEquals(material, plan.outputs().get(0).material());
            assertFalse(plan.outputs().get(0).dynamicIdentity());
            assertEquals(operations, plan.stages().size());
            assertEquals(lots + operations, graph.rootDemands().get(0).quantity());
            assertEquals(order, graph.topologicalOrder().subList(0, lots));
            assertEquals(new NodeId(order.get(lots - 1).value() + 1), graph.topologicalOrder().get(lots));
            assertEquals(stock.stream().map(RootAllocation::source).toList(), graph.allocations().stream()
                    .limit(lots).map(MaterialAllocation::source).toList());

            // 前面的种子全部静态，也不能忽略最后一批仍不确定的生产身份。
            var lastPort = ((MaterialSource.ProducerOutput) stock.get(lots - 1).source()).outputPort();
            nodes.set(0, producer(lastPort.nodeId(), OutputDeclaration.item(lastPort, material, 1,
                    OutputKind.PRIMARY, 1, 1, OutputProbability.guaranteed(), true, null)));
            var uncertain = new CraftPlanGraph(1, nodes, List.of(), inputs, List.of(), order);
            assertThrows(IllegalArgumentException.class, () ->
                    SelfAmplifyingTerminalGraphComposer.tryCompose(uncertain, step, List.of(output), 0));
        }

        @Test
        void fragmentedCatalystReturnsRetainPortNumbersAndFeedTheNextStage() {
            ItemStack seed = new ItemStack(Items.SLIME_BALL);
            ItemStack tool = new ItemStack(Items.BUCKET);
            var material = MaterialKey.of(tool);
            var inputs = List.of(root(seed, DemandRole.CONSUMED, 1), root(tool, DemandRole.CATALYST, 2, 3),
                    root(tool, DemandRole.CATALYST, 4, 5));
            var base = new CraftPlanGraph(1, List.of(), List.of(), inputs, List.of(), List.of());
            var outputs = List.of(TerminalOutput.item(MaterialKey.of(seed), 2, OutputKind.PRIMARY),
                    returned(material, 2), returned(material, 1));
            var step = new ResolutionStep(RECIPE, ModType.GENERIC, null, List.of(), List.of(), false, 3);
            var plan = SelfAmplifyingTerminalGraphComposer.tryCompose(base, step, outputs, null);
            assertNotNull(plan);
            var graph = plan.graph();
            CraftPlanValidator.validate(graph);
            assertEquals(2, graph.nodes().size());
            for (CraftNode node : graph.nodes()) {
                // 删除末尾声明后复用端口 2，随后删除端口 1 留出空洞。
                assertEquals(List.of(0, 2, 3, 4, 5), node.outputs().stream().map(o -> o.id().index()).toList());
                var returns = node.outputs().subList(1, 5);
                assertEquals(List.of(1, 1, 2, 2), returns.stream().map(o -> o.sourceInput().index()).toList());
                assertEquals(List.of(2L, 3L, 4L, 5L), returns.stream().map(OutputDeclaration::quantity).toList());
            }
            var first = graph.nodes().get(0);
            var second = graph.nodes().get(1);
            assertEquals(first.outputs().subList(1, 5).stream().map(o -> new MaterialSource.ProducerOutput(o.id())).toList(),
                    graph.allocations().stream().filter(a -> a.consumer().nodeId().equals(second.id()) && a.consumer().index() > 0)
                            .map(MaterialAllocation::source).toList());
        }

        private static CraftNode producer(NodeId id, OutputDeclaration output) {
            return new CraftNode(id, RECIPE, ModType.GENERIC.id(), null, 1, List.of(), List.of(), false,
                    null, null, List.of(), List.of(output));
        }

        private static RootDemand root(ItemStack stack, DemandRole role, long... lots) {
            var key = MaterialKey.of(stack);
            var allocations = new ArrayList<RootAllocation>();
            long quantity = 0;
            for (long lot : lots) {
                allocations.add(new RootAllocation(new MaterialSource.InitialPool(key), key, lot));
                quantity += lot;
            }
            return new RootDemand(StrictNBTIngredient.of(stack), quantity, 0, stack, allocations, role);
        }

        private static TerminalOutput returned(MaterialKey material, int slot) {
            return TerminalOutput.item(material, 1, 1, 1, OutputKind.CATALYST_RETURN,
                    OutputProbability.guaranteed(), false, slot);
        }
    }

    private static CraftPlanGraph compose(CraftPlanGraph input, ItemStack output, int operations, ModType type) {
        Level level = mock(Level.class);
        RecipeManager recipes = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(recipes);
        when(recipes.byKey(any())).thenReturn(Optional.empty());
        ResolutionStep terminal = new ResolutionStep(new ResourceLocation("test", "copy"), type,
                new ResourceLocation("test", "infusion"), List.of(), List.of(), false, operations);
        return CraftTerminalSteps.composeEquivalentTerminalGraph(input, terminal, output, level);
    }

    private static CraftPlanGraph input(ItemStack seed, int consumed, int operations, boolean catalyst) {
        List<RootDemand> roots = new ArrayList<>(List.of(root(seed, consumed, DemandRole.CONSUMED),
                root(new ItemStack(Items.DIRT), 4L * operations, DemandRole.CONSUMED),
                root(new ItemStack(Items.AMETHYST_SHARD), 64L * operations, DemandRole.CONSUMED)));
        if (catalyst) roots.add(root(new ItemStack(Items.BUCKET), 1L, DemandRole.CATALYST));
        return new CraftPlanGraph(1, List.of(), List.of(), roots, List.of(), List.of());
    }

    private static RootDemand root(ItemStack stack, long quantity, DemandRole role) {
        MaterialKey key = MaterialKey.of(stack);
        return new RootDemand(StrictNBTIngredient.of(stack), quantity, 0L, stack,
                List.of(new RootAllocation(new MaterialSource.InitialPool(key), key, quantity)), role);
    }

    private static void execute(CraftPlanGraph graph, ItemStack seed, int consumed, int produced,
                                int operations, int stock, boolean catalyst) {
        CraftPlanValidator.validate(graph);
        MaterialBroker broker = new MaterialBroker();
        publish(broker, seed, stock);
        publish(broker, new ItemStack(Items.DIRT), 4L * operations);
        publish(broker, new ItemStack(Items.AMETHYST_SHARD), 64L * operations);
        if (catalyst) publish(broker, new ItemStack(Items.BUCKET), 1L);
        DagScheduler scheduler = new DagScheduler(graph);
        for (int i = 0; i < graph.nodes().size(); i++) {
            List<NodeId> ready = scheduler.claimReady(1);
            assertEquals(1, ready.size());
            CraftNode node = graph.nodesById().get(ready.get(0));
            MaterialBroker.ReservationToken token = broker.reserve(node.id(), requests(graph, node.id()));
            assertNotNull(token, "前序种子实际回流后，每阶段都应有足够的图材料");
            MaterialBroker.Checkout checkout = broker.checkout(token);
            CountedOperationMaterials.Pool pool = new CountedOperationMaterials.Pool()
                    .add(CountedOperationMaterials.Origin.INITIAL, checkout.initialStacks())
                    .add(CountedOperationMaterials.Origin.PRODUCER, checkout.producerStacks());
            CountedOperationMaterials.Builder builder = new CountedOperationMaterials.Builder(node.executions(), 1);
            builder.add(MaterialPlan.graphSlot(0, new IngredientSpec(StrictNBTIngredient.of(seed), consumed)), pool)
                    .add(MaterialPlan.graphSlot(1, new IngredientSpec(Ingredient.of(Items.DIRT), 4)), pool)
                    .add(MaterialPlan.graphSlot(2, new IngredientSpec(Ingredient.of(Items.AMETHYST_SHARD), 64)), pool);
            if (catalyst) builder.add(MaterialPlan.graphSlot(3, new IngredientSpec(Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST)), pool);
            CountedOperationMaterials materials = builder.build();
            for (int operation = 0; operation < node.executions(); operation++) {
                List<ItemStack> batch = materials.batchMaterials(0, operation, 1).stream().map(ReservedMaterial::stack).toList();
                assertEquals(List.of(consumed, 4, 64), batch.stream().limit(3).map(ItemStack::getCount).toList());
            }
            broker.commit(token);
            broker.settle(token);
            node.outputs().forEach(output -> broker.publish(new MaterialSource.ProducerOutput(output.id()),
                    output.material(), output.quantity()));
            scheduler.succeed(node.id());
        }
        assertTrue(scheduler.allSucceeded());
        var delivery = graph.rootDemands().stream().flatMap(root -> root.allocations().stream())
                .map(allocation -> new MaterialBroker.Request(allocation.source(), allocation.material(), allocation.quantity()))
                .toList();
        assertTrue(broker.canReserve(delivery));
        assertEquals(stock + (long) operations * (produced - consumed),
                stock - consumed + graph.rootDemands().stream().mapToLong(RootDemand::quantity).sum());
        assertEquals(4L * operations, graph.allocations().stream()
                .filter(allocation -> allocation.material().item() == Items.DIRT)
                .mapToLong(allocation -> allocation.quantity()).sum());
        assertEquals(64L * operations, graph.allocations().stream()
                .filter(allocation -> allocation.material().item() == Items.AMETHYST_SHARD)
                .mapToLong(allocation -> allocation.quantity()).sum());
    }

    private static List<MaterialBroker.Request> requests(CraftPlanGraph graph, NodeId id) {
        return graph.allocations().stream().filter(allocation -> allocation.consumer().nodeId().equals(id))
                .map(allocation -> new MaterialBroker.Request(allocation.source(), allocation.material(), allocation.quantity()))
                .toList();
    }

    private static void publish(MaterialBroker broker, ItemStack stack, long quantity) {
        MaterialKey key = MaterialKey.of(stack);
        broker.publish(new MaterialSource.InitialPool(key), key, quantity);
    }

    /** 与 Malum 注魔配方相同的输出字段及默认 NBT 继承开关。 */
    private static final class MalumCopyRecipe extends ShapelessRecipe {
        public final boolean useNbtFromInput = true;
        public final ItemStack output;

        private MalumCopyRecipe(int produced) {
            super(new ResourceLocation("test", "malum_copy"), "", CraftingBookCategory.MISC,
                    new ItemStack(Items.SLIME_BALL, produced),
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.SLIME_BALL)));
            output = new ItemStack(Items.SLIME_BALL, produced);
        }
    }
}
