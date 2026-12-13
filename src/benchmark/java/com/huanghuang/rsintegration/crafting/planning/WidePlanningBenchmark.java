package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.sun.management.ThreadMXBean;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeManager;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 参数：分叉上限、全树原料种数、匹配场景、目录大小。mixed 为 9～81 叉、冷热分布的交叉复用图。 */
public final class WidePlanningBenchmark extends BootstrapTest {
    private static final int STEPS = 3333;
    private static final int WARMUP = 4;
    private static final int SAMPLES = 11;
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    public static void main(String[] args) {
        bootstrapMinecraft();
        int width = Integer.parseInt(args[0]);
        int rawCount = Integer.parseInt(args[1]);
        String scenario = args[2];
        int total = args.length > 3 ? Integer.parseInt(args[3]) : 1_000_000;
        var mode = switch (scenario) {
            case "any" -> NbtMatchMode.ANY;
            case "exact", "nbt", "mixed" -> NbtMatchMode.EXACT;
            default -> throw new IllegalArgumentException(scenario);
        };
        Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
        List<MaterialRef> parts = new ArrayList<>();
        for (int i = 0; i < STEPS; i++) {
            parts.add(scenario.equals("nbt")
                    ? new MaterialRef(id("part_" + i % 900), "{tier:" + i / 900 + "}")
                    : material("part_" + i));
        }
        List<MaterialRef> raw = new ArrayList<>();
        for (int i = 0; i < rawCount; i++) raw.add(material("raw_" + i));
        boolean shared = rawCount > width;
        boolean mixed = scenario.equals("mixed");
        if (mixed && (width != 81 || rawCount != 4096)) throw new IllegalArgumentException("mixed 使用 81 4096");
        int[] consumers = new int[rawCount];
        int start = 1;
        int sharedParts = 0;
        long[] needed = new long[STEPS];
        needed[0] = 1;
        long[] batches = new long[STEPS];
        Map<MaterialRef, Long> full = new LinkedHashMap<>();
        for (int i = 0; i < STEPS; i++) {
            // 按编号自上而下独立计算用量。相邻父节点共用一个子节点，先汇总再取整。
            int output = shared && i % 5 == 0 ? 2 : 1;
            batches[i] = (needed[i] + output - 1) / output;
            int fanout = mixed ? 9 + (i * 31 + 37) % 73 : width;
            List<MaterialRef> children = new ArrayList<>();
            if (start < STEPS) {
                for (int j = start; j < Math.min(start + fanout, STEPS); j++) {
                    children.add(parts.get(j));
                    if (needed[j] > 0) sharedParts++;
                    needed[j] += batches[i];
                }
                start += mixed ? fanout - fanout / 4 : shared ? fanout - 1 : fanout;
            }
            if (children.isEmpty() || mixed) {
                // 混合图每四个原料端口有一个来自 128 种热门原料，末层未填满的分支也接入原料。
                for (int j = children.size(); j < Math.min(fanout, rawCount); j++) {
                    int index = shared ? (i * 97 + j * 43) % rawCount : j;
                    if (mixed) index = j % 4 == 0 ? (i * 13 + j / 4) % 128 : 128 + (i * 97 + j * 43) % (rawCount - 128);
                    consumers[index]++;
                    var key = raw.get(index);
                    children.add(key);
                    full.merge(key, batches[i], Long::sum);
                }
            }
            var routes = new ArrayList<RecipeNode>();
            for (int j = 0; j < 3; j++) {
                var inputs = children.stream().map(child -> new IngredientRef(List.of(child), 1, mode)).toList();
                routes.add(new RecipeNode(id("make_" + i + "_" + j), parts.get(i), output, inputs));
            }
            outputs.put(parts.get(i), routes);
        }
        if (full.size() != rawCount) throw new AssertionError("原料未覆盖：" + full.size());
        System.err.println("原料消费者分布：" + Arrays.stream(consumers).summaryStatistics()
                + "，中间件复用边数：" + sharedParts + "，总批次：" + Arrays.stream(batches).sum());
        int targets = WARMUP + SAMPLES;
        for (int i = 0; i < targets; i++) {
            var target = material("target_" + i);
            outputs.put(target, List.of(new RecipeNode(target.itemId(), target, 1,
                    List.of(new IngredientRef(List.of(parts.get(0)), 1, mode)))));
        }
        var filler = List.of(new IngredientRef(List.of(material("unused")), 1));
        for (int i = STEPS * 3 + targets; i < total; i++) {
            var out = material("unrelated_" + i / 10);
            outputs.computeIfAbsent(out, key -> new ArrayList<>()).add(new RecipeNode(id("other_" + i), out, 1, filler));
        }
        var catalog = new ImmutableRecipeGraph(outputs);
        if (catalog.recipesById().size() != total) throw new AssertionError("目录大小不符");
        ImmutableRecipeGraphProjector.publishCompiled(new RecipeManager(), 1, catalog, 0);
        System.out.println("width,raw,scenario,total,sample,shortfall,cut_ms,solve_ms,solve_mib,status,steps,states,missing,trace,repeat_ms,repeat_mib,cut_mib");
        for (int i = 0; i < targets; i++) {
            var target = id("target_" + i);
            long cutBefore = THREADS.getCurrentThreadAllocatedBytes();
            long cutStart = System.nanoTime();
            var graph = ImmutableRecipeGraphProjector.restrictToDependencies(catalog, target);
            long elapsed = System.nanoTime() - cutStart;
            long cutBytes = THREADS.getCurrentThreadAllocatedBytes() - cutBefore;
            if (graph.recipesById().size() != 10_000
                    || graph != ImmutableRecipeGraphProjector.restrictToDependencies(catalog, target)) {
                throw new AssertionError("目标裁剪或缓存不符");
            }
            for (int offset = 0; offset < 2; offset++) {
                int shortfall = (i + offset) % 2;
                Map<MaterialRef, Long> stock = new LinkedHashMap<>(full);
                stock.merge(raw.get(0), -(long) shortfall, Long::sum);
                long before = THREADS.getCurrentThreadAllocatedBytes();
                long begin = System.nanoTime();
                var result = AsyncPurePlanningService.resolveInScope(graph, stock, graph.recipesById().get(target),
                        1, 4096, 65536, 8192, begin + 1_500_000_000L, Map.of(), PlanningPreferences.empty());
                long nanos = System.nanoTime() - begin;
                long bytes = THREADS.getCurrentThreadAllocatedBytes() - before;
                long repeat = System.nanoTime();
                var again = AsyncPurePlanningService.resolveInScope(graph, stock, graph.recipesById().get(target),
                        1, 4096, 65536, 8192, repeat + 1_500_000_000L, Map.of(), PlanningPreferences.empty());
                long repeatNanos = System.nanoTime() - repeat;
                long repeatBytes = THREADS.getCurrentThreadAllocatedBytes() - before - bytes;
                if (result.feasible()) {
                    if (shortfall != 0 || result.steps().size() != STEPS || result.materialFlow() == null
                            || !result.steps().equals(again.steps()) || !result.materialFlow().equals(again.materialFlow())
                            || !result.remaining().equals(again.remaining())) throw new AssertionError("错误的成功计划");
                    if (i == targets - 1) verifyPorts(result, parts, batches);
                    for (var key : raw) if (result.remaining().containsKey(key)) throw new AssertionError(key);
                    for (int k = 0; k < STEPS; k++) {
                        long extra = batches[k] * (shared && k % 5 == 0 ? 2 : 1) - needed[k];
                        if (result.remaining().getOrDefault(parts.get(k), 0L) != extra) throw new AssertionError(k);
                    }
                } else if (result.status() == PureRecipePlanner.Status.UNRESOLVABLE) {
                    if (shortfall != 1 || !result.missing().equals(List.of(new IngredientRef(List.of(raw.get(0)), 1, mode)))
                            || result.steps().size() != STEPS || result.previewTrace() == null
                            || result.previewTrace().inputs().stream().flatMap(List::stream)
                            .filter(PureRecipePlanner.PreviewDemand::shortage)
                            .mapToLong(PureRecipePlanner.PreviewDemand::quantity).sum() != 1) {
                        throw new AssertionError("缺料结论或轨迹不符：" + result.missing());
                    }
                }
                System.out.printf(Locale.ROOT, "%d,%d,%s,%d,%d,%d,%.3f,%.3f,%.3f,%s,%d,%d,%d,%b,%.4f,%.4f,%.4f%n",
                        width, rawCount, scenario, total, i - WARMUP, shortfall, elapsed / 1e6, nanos / 1e6,
                        bytes / 1048576.0, result.status(), result.steps().size(), result.expandedStates(),
                        result.missing().size(), result.previewTrace() != null, repeatNanos / 1e6,
                        repeatBytes / 1048576.0, cutBytes / 1048576.0);
            }
        }
    }

    /** 计时结束后，从独立求出的批数检验所有生产和消费端口，避免只比较两次返回的同一个对象。 */
    private static void verifyPorts(PureRecipePlanner.Result result, List<MaterialRef> parts, long[] batches) {
        var events = result.materialFlow().events();
        Map<MaterialRef, Long> expected = new HashMap<>();
        for (int i = 0; i < parts.size(); i++) expected.put(parts.get(i), batches[i]);
        // 通用回溯的端口会与其他子树交错，按消费者和端口号核对，不要求事件连续。
        Map<Integer, boolean[]> seen = new HashMap<>();
        Map<Integer, PureRecipePlanner.Production> nodes = new HashMap<>();
        int produced = 0;
        int pendingPorts = 0;
        for (var event : events) {
            if (!(event instanceof PureRecipePlanner.Production production)) continue;
            var recipe = production.recipe();
            Long count = expected.remove(recipe.output());
            if (count == null || production.batches() != count || nodes.put(production.node(), production) != null
                    || !result.steps().get(produced).recipeId().equals(recipe.recipeId())) {
                throw new AssertionError("生产批次或步骤错误：" + recipe.recipeId());
            }
            produced++;
            seen.put(production.node(), new boolean[recipe.inputs().size()]);
            pendingPorts += recipe.inputs().size();
        }
        int roots = 0;
        for (var event : events) {
            if (!(event instanceof PureRecipePlanner.MaterialUse use)) continue;
            if (use.consumer() == -1) {
                if (!use.materials().equals(Map.of(parts.get(0), 1L))) throw new AssertionError("错误的根需求");
                roots++;
                continue;
            }
            var production = nodes.get(use.consumer());
            var input = production.recipe().inputs().get(use.port());
            var material = input.alternatives().get(0);
            long amount = production.batches() * input.count();
            var ports = seen.get(use.consumer());
            if (ports[use.port()] || use.demand().count() != amount
                    || use.materials().size() != 1 || use.materials().getOrDefault(material, 0L) != amount) {
                throw new AssertionError("端口分配不符：" + use);
            }
            ports[use.port()] = true;
            pendingPorts--;
        }
        if (produced != STEPS || pendingPorts != 0 || roots != 1) {
            throw new AssertionError("根需求或生产节点数量错误");
        }
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("wide", path);
    }

    private static MaterialRef material(String path) {
        return new MaterialRef(id(path), "");
    }
}
