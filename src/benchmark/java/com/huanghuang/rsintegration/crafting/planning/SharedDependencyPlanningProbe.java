package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.sun.management.ThreadMXBean;
import net.minecraft.resources.ResourceLocation;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** 共享依赖规划基线；复用组只在同一线程复用现有编译缓存，不代表生产已支持跨请求共享。 */
public final class SharedDependencyPlanningProbe extends BootstrapTest {
    private static final int WARMUP = 80;
    private static final int SAMPLES = 101;
    private static final int MAX_STATES = 65_536;
    private static volatile Object sink;

    public static void main(String[] args) {
        Locale.setDefault(Locale.ROOT);
        bootstrapMinecraft();
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        threads.setThreadAllocatedMemoryEnabled(true);
        long threadId = Thread.currentThread().getId();
        System.out.println("depth,case,mode,samples,median_us,p95_us,mean_kib,new_compilations");
        for (int depth : new int[]{24, 40}) {
            measure(threads, threadId, fixture(depth));
        }
    }

    private static void measure(ThreadMXBean threads, long threadId, Fixture fixture) {
        long bulk = 1_000_000_000L;
        Request one = request(fixture, 1L, 0L);
        Request many = request(fixture, bulk, 0L);
        long intermediateNeed = many.batches()[fixture.stockTier()];
        Request restocked = request(fixture, bulk, intermediateNeed / 2L);
        Request fullyStockedTier = request(fixture, bulk, intermediateNeed);
        Request[] cases = {one, many, restocked, fullyStockedTier};
        String[] names = {"one", "quantity_change", "intermediate_partial", "intermediate_full"};
        var reused = cache(fixture);
        verifyCompiled(fixture, one, prepare(fixture, reused, one));
        var stockFirst = cache(fixture);
        verifyCompiled(fixture, fullyStockedTier, prepare(fixture, stockFirst, fullyStockedTier));
        int oldCompilations = stockFirst.compilationCount();
        verifyCompiled(fixture, many, prepare(fixture, stockFirst, many));
        if (stockFirst.compilationCount() <= oldCompilations) {
            throw new AssertionError("库存清空后应展开原来被库存截住的依赖");
        }
        verifyCompiled(fixture, fullyStockedTier, prepare(fixture, stockFirst, fullyStockedTier));

        for (int index = 0; index < cases.length; index++) {
            Request request = cases[index];
            var production = resolve(fixture, request);
            var fresh = prepare(fixture, cache(fixture), request);
            var warm = prepare(fixture, reused, request);
            verifyCompiled(fixture, request, fresh);
            verifyCompiled(fixture, request, warm);
            if (!production.feasible() || production.materialFlow() == null
                    || !production.steps().equals(fresh.steps().stream().map(step ->
                        new PureRecipePlanner.PlannedStep(step.recipeId(), step.batches(), step.output())).toList())
                    || !warm.steps().equals(fresh.steps()) || !warm.flow().equals(fresh.flow())
                    || !production.materialFlow().events().equals(expectedFlow(fresh, request))
                    || !production.remaining().equals(fresh.remaining()) || !warm.remaining().equals(fresh.remaining())
                    || production.backtracks() != 0 || production.expandedStates() > 20 * fixture.depth()) {
                throw new AssertionError("编译模式与生产规划结果不一致: " + names[index]);
            }
            String[] modes = {"production", "fresh_prepare", "reused_prepare"};
            List<Supplier<Object>> calls = List.of(
                    () -> resolve(fixture, request),
                    () -> prepare(fixture, cache(fixture), request),
                    () -> prepare(fixture, reused, request));
            for (int i = 0; i < WARMUP; i++) {
                for (var call : calls) sink = call.get();
            }
            int compilations = reused.compilationCount();
            double[][] micros = new double[modes.length][SAMPLES];
            long[] bytes = new long[modes.length];
            for (int i = 0; i < SAMPLES; i++) {
                for (int offset = 0; offset < modes.length; offset++) {
                    int mode = (i + offset) % modes.length;
                    long beforeBytes = threads.getThreadAllocatedBytes(threadId);
                    long start = System.nanoTime();
                    sink = calls.get(mode).get();
                    micros[mode][i] = (System.nanoTime() - start) / 1_000.0;
                    bytes[mode] += threads.getThreadAllocatedBytes(threadId) - beforeBytes;
                }
            }
            for (int mode = 0; mode < modes.length; mode++) {
                Arrays.sort(micros[mode]);
                System.out.printf("%d,%s,%s,%d,%.3f,%.3f,%.3f,%s%n",
                        fixture.depth(), names[index], modes[mode], SAMPLES, micros[mode][SAMPLES / 2],
                        micros[mode][(int) Math.ceil(SAMPLES * 0.95) - 1],
                        bytes[mode] / (1024.0 * SAMPLES),
                        mode == 2 ? Integer.toString(reused.compilationCount() - compilations) : "");
            }
            System.out.printf("VERIFIED depth=%d case=%s amount=%d raw_used=%d steps=%d states=%d%n",
                    fixture.depth(), names[index], request.amount(), request.rawUsed(),
                    production.steps().size(), production.expandedStates());
        }
    }

    /** 编译条目与生产事件是不同类型。按夹具中每个独立单选端口核对数量、顺序和消费者。 */
    private static List<PureRecipePlanner.FlowEvent> expectedFlow(DeterministicRecipePlanner.Plan plan, Request request) {
        List<PureRecipePlanner.FlowEvent> events = new ArrayList<>();
        for (var event : plan.flow()) {
            if (!(event instanceof DeterministicRecipePlanner.ProductionEntry production)) continue;
            var recipe = production.recipe();
            for (int port = 0; port < recipe.inputs().size(); port++) {
                var demand = recipe.inputs().get(port);
                var key = demand.alternatives().get(0);
                long quantity = Math.multiplyExact(demand.count(), production.batches());
                events.add(new PureRecipePlanner.MaterialUse(production.node(), port, input(key, quantity), Map.of(key, quantity)));
            }
            events.add(new PureRecipePlanner.Production(production.node(), recipe, production.batches(),
                    recipe.output(), recipe.executionOutput()));
        }
        var root = request.roots().get(0);
        events.add(new PureRecipePlanner.MaterialUse(-1, 0, root, Map.of(root.alternatives().get(0), root.count())));
        return events;
    }

    private static Fixture fixture(int depth) {
        MaterialRef[] materials = new MaterialRef[depth + 1];
        materials[0] = material("raw");
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int tier = 1; tier <= depth; tier++) {
            MaterialRef output = material("cell_" + tier);
            materials[tier] = output;
            List<IngredientRef> inputs = tier == 1 ? List.of(input(materials[0], 1L))
                    : List.of(input(materials[tier - 1], 1L), input(materials[tier - 2], 1L));
            recipes.put(output, List.of(new RecipeNode(output.itemId(), output, 1L, inputs)));
        }
        return new Fixture(new ImmutableRecipeGraph(recipes), materials, depth, depth / 2);
    }

    private static Request request(Fixture fixture, long amount, long intermediateStock) {
        long[] rawPerTier = new long[fixture.depth() + 1];
        rawPerTier[0] = rawPerTier[1] = 1L;
        for (int i = 2; i <= fixture.depth(); i++) rawPerTier[i] = rawPerTier[i - 1] + rawPerTier[i - 2];
        long initialRaw = rawPerTier[fixture.depth()] * amount;
        long[] batches = new long[rawPerTier.length];
        batches[fixture.depth()] = amount;
        for (int tier = fixture.depth() - 1; tier >= 1; tier--) {
            batches[tier] = batches[tier + 1];
            if (tier + 2 <= fixture.depth()) batches[tier] += batches[tier + 2];
            if (tier == fixture.stockTier()) batches[tier] -= intermediateStock;
        }
        MaterialRef raw = fixture.materials()[0];
        Map<MaterialRef, Long> stock = intermediateStock == 0L ? Map.of(raw, initialRaw)
                : Map.of(raw, initialRaw, fixture.materials()[fixture.stockTier()], intermediateStock);
        return new Request(amount, List.of(input(fixture.materials()[fixture.depth()], amount)), stock,
                initialRaw - rawPerTier[fixture.stockTier()] * intermediateStock, batches);
    }

    private static PureRecipePlanner.Result resolve(Fixture fixture, Request request) {
        return PureRecipePlanner.resolve(fixture.graph(), request.stock(), request.roots(),
                fixture.depth(), MAX_STATES, 8_192, Long.MAX_VALUE);
    }

    private static DeterministicRecipePlanner.CompilationCache cache(Fixture fixture) {
        return new DeterministicRecipePlanner.CompilationCache(fixture.graph(), Map.of(),
                PlanningPreferences.empty(), MAX_STATES);
    }

    private static DeterministicRecipePlanner.Plan prepare(Fixture fixture,
            DeterministicRecipePlanner.CompilationCache cache, Request request) {
        var prepared = cache.prepare(request.stock(), request.roots(), Set.of(), fixture.depth(), MAX_STATES, () -> {});
        if (prepared == null || prepared.plan() == null) throw new AssertionError("确定性规划未完成");
        return prepared.plan();
    }

    private static void verifyCompiled(Fixture fixture, Request request, DeterministicRecipePlanner.Plan plan) {
        Map<ResourceLocation, Long> batches = new LinkedHashMap<>();
        for (var step : plan.steps()) {
            if (batches.put(step.recipeId(), step.batches()) != null) {
                throw new AssertionError("共享生产者被拆成多个步骤: " + step);
            }
        }
        for (int tier = 1; tier <= fixture.depth(); tier++) {
            if (batches.getOrDefault(fixture.materials()[tier].itemId(), 0L) != request.batches()[tier]) {
                throw new AssertionError("产量不符: tier=" + tier);
            }
        }
        MaterialRef raw = fixture.materials()[0];
        long leftover = request.stock().get(raw) - request.rawUsed();
        Map<MaterialRef, Long> expected = leftover == 0 ? Map.of() : Map.of(raw, leftover);
        if (!expected.equals(plan.remaining())) throw new AssertionError("库存不符: " + plan.remaining());
    }

    private static IngredientRef input(MaterialRef material, long quantity) {
        return new IngredientRef(List.of(material), quantity);
    }

    private static MaterialRef material(String path) {
        return new MaterialRef(ResourceLocation.fromNamespaceAndPath("shared_dependency_probe", path), "");
    }

    private record Fixture(ImmutableRecipeGraph graph, MaterialRef[] materials, int depth, int stockTier) {}
    private record Request(long amount, List<IngredientRef> roots, Map<MaterialRef, Long> stock,
                           long rawUsed, long[] batches) {}
}
