package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PureRecipePlannerPropertyTest {
    private static final int CASES = 200;

    @Test
    void quantityShortageProofNeverRejectsExhaustivelyReachableCyclicStock() {
        Random random = new Random(0x5155414E54495459L);
        var materials = List.of(material("cycle_a"), material("cycle_b"),
                material("cycle_c"), material("cycle_d"));
        int certificates = 0;
        int unitCertificates = 0;
        for (int caseIndex = 0; caseIndex < CASES; caseIndex++) {
            Map<MaterialRef, List<RecipeNode>> indexed = new LinkedHashMap<>();
            for (int index = 0; index < materials.size(); index++) {
                var output = materials.get(index);
                var input = materials.get((index + 1) % materials.size());
                indexed.put(output, new ArrayList<>(List.of(new RecipeNode(
                        id("cycle_" + index), output, 1,
                        List.of(new IngredientRef(List.of(input), 1)), "generic", id("crafting")))));
            }
            for (int index = 0; index < 4; index++) {
                var output = materials.get(random.nextInt(materials.size()));
                var input = materials.get(random.nextInt(materials.size()));
                var alternative = materials.get(random.nextInt(materials.size()));
                long count = 1 + random.nextInt(3);
                long produced = 1 + random.nextInt((int) count);
                var recipe = new RecipeNode(id("extra_" + index), output, produced,
                        List.of(new IngredientRef(input.equals(alternative) ? List.of(input)
                                : List.of(input, alternative), count)), "generic", id("crafting"));
                if (produced < count) {
                    var side = materials.get((materials.indexOf(output) + 1) % materials.size());
                    recipe = recipe.withAdditionalGuaranteedOutputs(Map.of(side, count - produced));
                }
                indexed.get(output).add(recipe);
            }
            var graph = new ImmutableRecipeGraph(indexed);
            Map<MaterialRef, Integer> initial = Map.of(
                    materials.get(random.nextInt(materials.size())), 1 + random.nextInt(5));
            var reachable = new HashSet<Map<MaterialRef, Integer>>();
            var pending = new ArrayDeque<Map<MaterialRef, Integer>>();
            reachable.add(initial);
            pending.add(initial);
            // 独立枚举全部可执行库存，随机图的每次执行都不增加总物料，状态空间有限。
            while (!pending.isEmpty()) {
                var stock = pending.removeFirst();
                for (var recipe : graph.recipesById().values()) {
                    var consumed = Set.of(stock);
                    for (var input : recipe.inputs()) consumed = consume(consumed, input);
                    for (var remainder : consumed) {
                        var result = new HashMap<>(remainder);
                        recipe.guaranteedOutputs().forEach((material, count) ->
                                result.merge(material, count.intValue(), Integer::sum));
                        var next = Map.copyOf(result);
                        if (reachable.add(next)) pending.addLast(next);
                    }
                }
            }
            var supply = new HashMap<MaterialRef, Long>();
            initial.forEach((material, count) -> supply.put(material, count.longValue()));
            for (long count = 2; count <= 7; count++) {
                for (var alternatives : List.of(List.of(materials.get(0)), materials.subList(1, 3))) {
                    var root = new IngredientRef(alternatives, count);
                    var unitMissing = PureSupplyProof.findUnitCountShortage(graph, supply, root, 10000, () -> {});
                    if (unitMissing != null) {
                        unitCertificates++;
                        assertTrue(consume(reachable, root).isEmpty(),
                                "unit case=" + caseIndex + " stock=" + initial + " root=" + root);
                    }
                    var missing = PureSupplyProof.findQuantityShortage(
                            graph, supply, List.of(root), 10000, () -> {});
                    if (missing == null) continue;
                    certificates++;
                    assertTrue(consume(reachable, root).isEmpty(),
                            "case=" + caseIndex + " stock=" + initial + " root=" + root);
                }
            }
        }
        assertTrue(certificates > CASES, "必须实际验证数量不足证书，避免全部回退而空过测试");
        assertTrue(unitCertificates > CASES, "单位证书必须实际证明数百个独立穷举案例");
    }

    @Test
    void mixedCoProductRoutesMatchExhaustiveExecutionCountsAndConserveMaterials() {
        Random random = new Random(0x434F50524F445543L);
        MaterialRef a = material("input_a");
        MaterialRef b = material("input_b");
        MaterialRef c = material("joint_c");
        MaterialRef d = material("joint_d");
        for (int index = 0; index < CASES; index++) {
            int haveA = random.nextInt(9), haveB = random.nextInt(9);
            int useA = 1 + random.nextInt(3), useB = 1 + random.nextInt(3);
            int ac = 1 + random.nextInt(3), ad = 1 + random.nextInt(3);
            int bc = 1 + random.nextInt(3), bd = 1 + random.nextInt(3);
            int needC = 1 + random.nextInt(12), needD = 1 + random.nextInt(12);
            Map<MaterialRef, List<RecipeNode>> indexed = new LinkedHashMap<>();
            for (MaterialRef selected : List.of(c, d)) {
                indexed.put(selected, List.of(
                        coProducer("first", selected, Map.of(c, (long) ac, d, (long) ad), a, useA),
                        coProducer("second", selected, Map.of(c, (long) bc, d, (long) bd), b, useB)));
            }
            boolean expected = false;
            for (int first = 0; first <= haveA / useA; first++) {
                for (int second = 0; second <= haveB / useB; second++) {
                    if (first * ac + second * bc >= needC && first * ad + second * bd >= needD) expected = true;
                }
            }
            for (boolean reverse : List.of(false, true)) {
                var roots = new ArrayList<>(List.of(new IngredientRef(List.of(c), needC),
                        new IngredientRef(List.of(d), needD)));
                if (reverse) Collections.reverse(roots);
                var graph = new ImmutableRecipeGraph(indexed);
                var actual = PureRecipePlanner.resolve(graph, Map.of(a, haveA, b, haveB), roots,
                        20, 20000, 2048);
                assertEquals(expected, actual.feasible(), "case=" + index + " reverse=" + reverse + " " + actual);
                if (!actual.feasible()) continue;
                Map<MaterialRef, Long> replay = new HashMap<>();
                replay.put(a, (long) haveA);
                replay.put(b, (long) haveB);
                for (var step : actual.steps()) {
                    var recipe = graph.recipesById().get(step.recipeId());
                    var input = recipe.inputs().get(0);
                    replay.merge(input.alternatives().get(0), -input.count() * step.batches(), Long::sum);
                    recipe.guaranteedOutputs().forEach((material, count) ->
                            replay.merge(material, count * step.batches(), Long::sum));
                }
                replay.merge(c, -(long) needC, Long::sum);
                replay.merge(d, -(long) needD, Long::sum);
                assertTrue(replay.values().stream().allMatch(count -> count >= 0L));
                replay.values().removeIf(count -> count == 0L);
                assertEquals(replay, actual.remaining(), "case=" + index);
            }
        }
    }

    private static RecipeNode coProducer(String name, MaterialRef selected, Map<MaterialRef, Long> outputs,
                                         MaterialRef input, long count) {
        return new RecipeNode(id(name), selected, outputs.get(selected),
                List.of(new IngredientRef(List.of(input), count)), "generic", id("crafting"),
                List.of(), false, false, outputs);
    }

    @Test
    void randomizedSmallDagMatchesIndependentBreadthFirstReference() {
        Random random = new Random(0x525349504C414EL);
        for (int caseIndex = 0; caseIndex < CASES; caseIndex++) {
            GeneratedCase generated = generate(random, caseIndex);
            PureRecipePlanner.Result actual = PureRecipePlanner.resolve(
                    generated.graph(), generated.available(), generated.roots(),
                    generated.maxSteps(), 200_000, 16_384);
            PureRecipePlanner.Result uncached = PlanningLookupCache.run(
                    new PlanningLookupCache.Limits(0, 0, 0, 0), () -> PureRecipePlanner.resolve(
                            generated.graph(), generated.available(), generated.roots(),
                            generated.maxSteps(), 200_000, 16_384));
            assertEquals(uncached, actual, "lookup cache changed plan for case " + caseIndex);
            boolean expected = referenceFeasible(generated);

            assertEquals(expected, actual.feasible(),
                    "case " + caseIndex + " " + generated + " actual=" + actual);
            // 库存差量键必须区分耗尽/新增/回滚，并且不受未参与合成的库存影响。
            Map<MaterialRef, Integer> noisyStock = new HashMap<>(generated.available());
            Map<MaterialRef, Long> expectedRemaining = new HashMap<>(actual.remaining());
            for (int noise = 0; noise < 16; noise++) {
                MaterialRef unrelated = new MaterialRef(id("unrelated_" + noise), "{variant:" + noise + "}");
                noisyStock.put(unrelated, noise + 1);
                expectedRemaining.put(unrelated, (long) noise + 1L);
            }
            for (int memoLimit : List.of(0, 1, 16_384)) {
                PureRecipePlanner.Result noisy = PureRecipePlanner.resolve(
                        generated.graph(), noisyStock, generated.roots(), generated.maxSteps(),
                        200_000, memoLimit);
                assertEquals(actual.feasible(), noisy.feasible(), "memo=" + memoLimit + " case=" + caseIndex);
                assertEquals(expectedRemaining, noisy.remaining(), "memo=" + memoLimit + " case=" + caseIndex);
                if (noisy.feasible()) assertEquals(actual.steps(), noisy.steps(), "case=" + caseIndex);
            }
            assertTrue(actual.expandedStates() <= 200_001, "case " + caseIndex);
            if (actual.feasible()) {
                assertTrue(actual.steps().size() <= generated.maxSteps(), "case " + caseIndex);
                assertTrue(canReplayToRemaining(generated, actual),
                        "material conservation failed for case " + caseIndex);
            }
        }
    }

    @Test
    void veryDeepAcyclicChainCompletesWithoutUsingTheJavaStack() {
        int length = 1_200;
        List<MaterialRef> materials = new ArrayList<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int i = 0; i < length; i++) materials.add(material("deep_" + i));
        for (int i = 1; i < length; i++) {
            MaterialRef output = materials.get(i);
            recipes.put(output, List.of(new RecipeNode(id("deep_recipe_" + i), output, 1,
                    List.of(new IngredientRef(List.of(materials.get(i - 1)), 1)))));
        }

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(materials.get(0), 1),
                List.of(new IngredientRef(List.of(materials.get(length - 1)), 1)),
                4_096, 100_000, 8_192);

        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertEquals(length - 1, result.steps().size());
    }

    private static GeneratedCase generate(Random random, int caseIndex) {
        int materialCount = 4 + random.nextInt(3);
        List<MaterialRef> materials = new ArrayList<>();
        for (int i = 0; i < materialCount; i++) {
            materials.add(material("case_" + caseIndex + "_material_" + i));
        }

        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        int recipeIndex = 0;
        for (int outputIndex = 1; outputIndex < materialCount; outputIndex++) {
            int candidateCount = random.nextInt(3);
            List<RecipeNode> candidates = new ArrayList<>();
            for (int candidateIndex = 0; candidateIndex < candidateCount; candidateIndex++) {
                int inputCount = 1 + random.nextInt(Math.min(2, outputIndex));
                List<IngredientRef> inputs = new ArrayList<>();
                for (int inputIndex = 0; inputIndex < inputCount; inputIndex++) {
                    int first = random.nextInt(outputIndex);
                    List<MaterialRef> alternatives = new ArrayList<>();
                    alternatives.add(materials.get(first));
                    if (outputIndex > 1 && random.nextBoolean()) {
                        MaterialRef second = materials.get(random.nextInt(outputIndex));
                        if (!alternatives.contains(second)) alternatives.add(second);
                    }
                    inputs.add(new IngredientRef(alternatives, 1 + random.nextInt(2)));
                }
                candidates.add(new RecipeNode(id("case_" + caseIndex + "_recipe_" + recipeIndex++),
                        materials.get(outputIndex), 1 + random.nextInt(2), inputs));
            }
            if (!candidates.isEmpty()) recipes.put(materials.get(outputIndex), candidates);
        }

        Map<MaterialRef, Integer> available = new HashMap<>();
        for (MaterialRef material : materials) {
            int count = random.nextInt(3);
            if (count > 0) available.put(material, count);
        }
        List<IngredientRef> roots = new ArrayList<>();
        int rootCount = 1 + random.nextInt(3);
        for (int i = 0; i < rootCount; i++) {
            MaterialRef first = materials.get(random.nextInt(materialCount));
            List<MaterialRef> alternatives = new ArrayList<>(List.of(first));
            if (random.nextBoolean()) {
                MaterialRef second = materials.get(random.nextInt(materialCount));
                if (!alternatives.contains(second)) alternatives.add(second);
            }
            roots.add(new IngredientRef(alternatives, 1 + random.nextInt(2)));
        }
        return new GeneratedCase(new ImmutableRecipeGraph(recipes), Map.copyOf(available),
                List.copyOf(roots), 6);
    }

    private static boolean referenceFeasible(GeneratedCase generated) {
        ArrayDeque<ReferenceState> queue = new ArrayDeque<>();
        List<ReferenceTask> roots = generated.roots().stream()
                .map(ReferenceNeed::new).map(ReferenceTask.class::cast).toList();
        queue.add(new ReferenceState(generated.available(), roots, 0));
        Set<ReferenceState> visited = new HashSet<>();
        int expanded = 0;
        while (!queue.isEmpty() && expanded++ < 500_000) {
            ReferenceState state = queue.removeFirst();
            if (!visited.add(state)) continue;
            if (state.pending().isEmpty()) return true;
            ReferenceTask current = state.pending().get(0);
            List<ReferenceTask> rest = state.pending().subList(1, state.pending().size());
            if (current instanceof ReferenceNeed need) {
                enqueueDirectChoices(queue, state.stock(), need.ingredient(), rest, state.steps());
                int availableWithoutStealing = unreservedStock(
                        state.stock(), need.ingredient(), rest);
                for (MaterialRef wanted : need.ingredient().alternatives()) {
                    int missing = (int) need.ingredient().count() - availableWithoutStealing;
                    if (missing <= 0) continue;
                    for (RecipeNode recipe : generated.graph().recipesByOutput()
                            .getOrDefault(wanted, List.of())) {
                        if (state.steps() + scheduled(rest) >= generated.maxSteps()) continue;
                        int batches = Math.toIntExact(
                                (missing + recipe.outputCount() - 1)
                                        / recipe.outputCount());
                        List<ReferenceTask> pending = new ArrayList<>();
                        for (IngredientRef input : recipe.inputs()) {
                            pending.add(new ReferenceNeed(new IngredientRef(input.alternatives(),
                                    (int) input.count() * batches)));
                        }
                        boolean aggregateDemand = need.ingredient().alternatives().size() > 1;
                        pending.add(new ReferenceProduce(recipe.output(),
                                Math.toIntExact(recipe.outputCount()),
                                aggregateDemand ? 0 : (int) need.ingredient().count(), batches));
                        if (aggregateDemand) pending.add(new ReferenceNeed(need.ingredient()));
                        pending.addAll(rest);
                        queue.addLast(new ReferenceState(state.stock(), List.copyOf(pending), state.steps()));
                    }
                }
            } else {
                ReferenceProduce produce = (ReferenceProduce) current;
                int before = state.stock().getOrDefault(produce.output(), 0);
                int after = before + produce.outputCount() * produce.batches() - produce.consumeCount();
                if (after >= 0) {
                    queue.addLast(new ReferenceState(withCount(state.stock(), produce.output(), after),
                            List.copyOf(rest), state.steps() + 1));
                }
            }
        }
        return false;
    }

    private static int unreservedStock(Map<MaterialRef, Integer> stock,
                                       IngredientRef ingredient,
                                       List<ReferenceTask> rest) {
        long total = 0L;
        for (MaterialRef material : ingredient.alternatives()) {
            long reserved = 0L;
            for (ReferenceTask task : rest) {
                if (task instanceof ReferenceNeed need
                        && need.ingredient().alternatives().size() == 1
                        && need.ingredient().alternatives().get(0).equals(material)) {
                    reserved += need.ingredient().count();
                }
            }
            total += Math.max(0L, stock.getOrDefault(material, 0) - reserved);
        }
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    private static boolean canReplayToRemaining(GeneratedCase generated,
                                                PureRecipePlanner.Result result) {
        Set<Map<MaterialRef, Integer>> states = Set.of(generated.available());
        for (PureRecipePlanner.PlannedStep step : result.steps()) {
            RecipeNode recipe = generated.graph().recipesById().get(step.recipeId());
            if (recipe == null) return false;
            for (IngredientRef input : recipe.inputs()) {
                states = consume(states, new IngredientRef(input.alternatives(),
                        (int) input.count() * (int) step.batches()));
            }
            Set<Map<MaterialRef, Integer>> produced = new HashSet<>();
            for (Map<MaterialRef, Integer> state : states) {
                int count = state.getOrDefault(recipe.output(), 0)
                        + Math.toIntExact(
                        recipe.outputCount() * step.batches());
                produced.add(withCount(state, recipe.output(), count));
            }
            states = produced;
        }
        for (IngredientRef root : generated.roots()) states = consume(states, root);
        return states.contains(intRemaining(result.remaining()));
    }

    private static Map<MaterialRef, Integer> intRemaining(
            Map<MaterialRef, ? extends Number> remaining) {
        Map<MaterialRef, Integer> compatible = new HashMap<>();
        remaining.forEach((material, count) -> compatible.put(material,
                (int) Math.min(Integer.MAX_VALUE, Math.max(0L, count.longValue()))));
        return compatible;
    }

    private static Set<Map<MaterialRef, Integer>> consume(Set<Map<MaterialRef, Integer>> states,
                                                           IngredientRef ingredient) {
        Set<Map<MaterialRef, Integer>> consumed = new HashSet<>();
        for (Map<MaterialRef, Integer> state : states) {
            consumeCombinations(state, ingredient.alternatives(), 0,
                    (int) ingredient.count(), consumed);
        }
        return consumed;
    }

    private static void enqueueDirectChoices(ArrayDeque<ReferenceState> queue,
                                             Map<MaterialRef, Integer> stock,
                                             IngredientRef ingredient,
                                             List<ReferenceTask> rest, int steps) {
        Set<Map<MaterialRef, Integer>> consumed = new HashSet<>();
        consumeCombinations(stock, ingredient.alternatives(), 0,
                (int) ingredient.count(), consumed);
        for (Map<MaterialRef, Integer> result : consumed) {
            queue.addLast(new ReferenceState(result, List.copyOf(rest), steps));
        }
    }

    private static void consumeCombinations(Map<MaterialRef, Integer> stock,
                                            List<MaterialRef> alternatives, int index,
                                            int remaining,
                                            Set<Map<MaterialRef, Integer>> results) {
        if (remaining == 0) {
            results.add(Map.copyOf(stock));
            return;
        }
        if (index >= alternatives.size()) return;

        MaterialRef material = alternatives.get(index);
        int have = stock.getOrDefault(material, 0);
        for (int take = 0; take <= Math.min(have, remaining); take++) {
            consumeCombinations(take == 0 ? stock : withCount(stock, material, have - take),
                    alternatives, index + 1, remaining - take, results);
        }
    }

    private static int scheduled(List<ReferenceTask> tasks) {
        int count = 0;
        for (ReferenceTask task : tasks) if (task instanceof ReferenceProduce) count++;
        return count;
    }

    private static Map<MaterialRef, Integer> withCount(Map<MaterialRef, Integer> stock,
                                                        MaterialRef material, int count) {
        Map<MaterialRef, Integer> copy = new HashMap<>(stock);
        if (count <= 0) copy.remove(material);
        else copy.put(material, count);
        return Map.copyOf(copy);
    }

    private sealed interface ReferenceTask permits ReferenceNeed, ReferenceProduce {}
    private record ReferenceNeed(IngredientRef ingredient) implements ReferenceTask {}
    private record ReferenceProduce(MaterialRef output, int outputCount,
                                    int consumeCount, int batches) implements ReferenceTask {}
    private record ReferenceState(Map<MaterialRef, Integer> stock,
                                  List<ReferenceTask> pending, int steps) {
        private ReferenceState {
            stock = Map.copyOf(stock);
            pending = List.copyOf(pending);
        }
    }
    private record GeneratedCase(ImmutableRecipeGraph graph,
                                 Map<MaterialRef, Integer> available,
                                 List<IngredientRef> roots, int maxSteps) {}

    private static MaterialRef material(String path) {
        return new MaterialRef(id(path), "");
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("test", path);
    }
}
