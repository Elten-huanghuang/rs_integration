package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.PlanStep.TraceSource;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 服务端按规划图及库存快照计算材料需求、缺口和余料。 */
public final class PlanMaterialSummary {
    private PlanMaterialSummary() {}

    public static Result summarize(Map<Item, ? extends Number> neededCounts,
                                   Map<Item, Ingredient> itemSources,
                                   Map<Item, ? extends Number> itemAvailable,
                                   Map<StackKey, ? extends Number> stackAvailable,
                                   ItemStack targetOutput,
                                   List<PlanStep> steps,
                                   int repeatCount,
                                   @Nullable PlanGraphView graph,
                                   boolean hasMissing) {
        return summarize(neededCounts, itemSources, itemAvailable, stackAvailable,
                targetOutput, steps, repeatCount, graph, hasMissing, Map.of());
    }

    public static Result summarize(Map<Item, ? extends Number> neededCounts,
                                   Map<Item, Ingredient> itemSources,
                                   Map<Item, ? extends Number> itemAvailable,
                                   Map<StackKey, ? extends Number> stackAvailable,
                                   ItemStack targetOutput,
                                   List<PlanStep> steps,
                                   int repeatCount,
                                   @Nullable PlanGraphView graph,
                                   boolean hasMissing,
                                   Map<IngredientKey, Long> resolverShortages) {
        // 只有一部分树展开时，卡片的投入产出差额既不能证明缺料，也不能证明有余料。
        boolean allTraced = !steps.isEmpty() && steps.stream().allMatch(step -> step.traceInputs() != null);
        boolean partial = graph == null && allTraced && steps.stream().anyMatch(step -> step.traceInputs().stream()
                .anyMatch(input -> input.source() == TraceSource.PENDING));
        boolean tracedExtension = graph == null && allTraced && steps.stream().anyMatch(PlanStep::hasExtensionInputs);
        Map<IngredientKey, PlanResponse.Availability> displayMaterials;
        if (graph != null) {
            displayMaterials = buildGraphNetMaterials(graph, stackAvailable);
        } else if (partial || tracedExtension) {
            // 完整追踪的扩展源步骤直接按实际分配汇总，避免混入旧物理估算的标签代表缺料行或中间产物残留。
            displayMaterials = traceAllocations(steps, stackAvailable);
        } else {
            var gross = traceDemand(steps);
            var net = buildTraceNetMaterials(neededCounts, itemSources, itemAvailable, stackAvailable,
                    targetOutput, steps, gross);
            displayMaterials = buildDisplayMaterials(net, itemSources, itemAvailable, stackAvailable, gross);
            if (steps.stream().anyMatch(PlanStep::hasExtensionInputs))
                displayMaterials.putAll(traceAllocations(steps, stackAvailable));
        }
        Map<IngredientKey, Long> leftovers = new LinkedHashMap<>();
        if (!partial) {
            for (Map.Entry<Item, ? extends Number> entry : neededCounts.entrySet()) {
                long count = entry.getValue() == null ? 0L : entry.getValue().longValue();
                if (count >= 0L || entry.getKey() == targetOutput.getItem()) continue;
                leftovers.put(IngredientKey.of(new ItemStack(entry.getKey())),
                        count == Long.MIN_VALUE ? Long.MAX_VALUE : -count);
            }
        }

        if (graph == null) {
            resolverShortages.forEach((key, shortage) -> displayMaterials.compute(key, (ignored, row) ->
                    row == null
                            ? new PlanResponse.Availability(shortage,
                                    countOf(stackAvailable, StackKey.of(key.stack(1), true)), shortage)
                            : new PlanResponse.Availability(Math.max(row.needed(), shortage), row.available(),
                                    Math.max(row.missingCount(), shortage))));
        }
        boolean feasible = !partial && !hasMissing
                && (graph == null || !graph.hasUnresolvedDemands())
                && displayMaterials.values().stream().allMatch(material -> material.missingCount() == 0);
        return new Result(feasible, displayMaterials, leftovers);
    }

    private static Map<IngredientKey, PlanResponse.Availability> buildNetMaterials(
            Map<Item, ? extends Number> neededCounts,
            Map<Item, Ingredient> itemSources,
            Map<Item, ? extends Number> itemAvailable,
            Map<StackKey, ? extends Number> stackAvailable) {
        Map<IngredientKey, PlanResponse.Availability> materials = new LinkedHashMap<>();
        Set<String> mergedTagKeys = new HashSet<>();
        for (Map.Entry<Item, ? extends Number> entry : neededCounts.entrySet()) {
            long needed = entry.getValue() == null ? 0L : entry.getValue().longValue();
            if (needed <= 0L) continue;
            Item displayItem = entry.getKey();
            Ingredient source = itemSources.get(displayItem);
            if (source != null && source.getItems().length > 1) {
                String tagKey = source.toJson().toString();
                if (!mergedTagKeys.add(tagKey)) continue;
                long netNeeded = 0L;
                long totalHave = 0L;
                for (ItemStack option : source.getItems()) {
                    if (option.isEmpty()) continue;
                    Item optionItem = option.getItem();
                    netNeeded = SaturatingLongMath.signedAdd(netNeeded,
                            countOf(neededCounts, optionItem));
                    totalHave = SaturatingLongMath.add(totalHave,
                            countAvailable(itemAvailable, optionItem));
                }
                materials.put(IngredientKey.of(new ItemStack(displayItem)),
                        new PlanResponse.Availability(Math.max(0, netNeeded), totalHave));
                continue;
            }

            boolean nbtStrict = source != null && IngredientMatcher.requiresNbt(source);
            long have = nbtStrict
                    ? countNbtMatching(source, stackAvailable)
                    : countAvailable(itemAvailable, displayItem);
            ItemStack materialDisplay = new ItemStack(displayItem);
            if (nbtStrict && source.getItems().length > 0) {
                materialDisplay = source.getItems()[0].copyWithCount(1);
            }
            materials.put(IngredientKey.of(materialDisplay),
                    new PlanResponse.Availability(needed, have));
        }
        return materials;
    }

    private static Map<IngredientKey, PlanResponse.Availability> buildTraceNetMaterials(
            Map<Item, ? extends Number> neededCounts,
            Map<Item, Ingredient> itemSources,
            Map<Item, ? extends Number> itemAvailable,
            Map<StackKey, ? extends Number> stackAvailable,
            ItemStack targetOutput,
            List<PlanStep> steps,
            Map<IngredientKey, Long> gross) {
        Map<IngredientKey, PlanResponse.Availability> materials = buildNetMaterials(
                neededCounts, itemSources, itemAvailable, stackAvailable);
        Set<Item> nbtItems = new HashSet<>();
        for (IngredientKey key : gross.keySet()) {
            Ingredient source = itemSources.get(key.item());
            if (key.stack(1).hasTag()
                    && source != null
                    && IngredientMatcher.requiresNbt(source)) {
                nbtItems.add(key.item());
            }
        }
        if (nbtItems.isEmpty()) return materials;

        // 原清单按物品类型合并，同一物品的不同严格 NBT 变体必须分别计数。
        // 普通槽和严格槽混用时仍保留原有的物品类型汇总。
        for (Item item : nbtItems) {
            boolean allTagged = gross.keySet().stream()
                    .filter(key -> key.item() == item)
                    .allMatch(key -> key.stack(1).hasTag());
            if (!allTagged) continue;
            materials.entrySet().removeIf(entry -> entry.getKey().item() == item);
            for (Map.Entry<IngredientKey, Long> entry : gross.entrySet()) {
                IngredientKey key = entry.getKey();
                if (key.item() != item) continue;
                long produced = 0L;
                int terminalStep = terminalStepIndex(targetOutput, steps);
                for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
                    // 终点操作的产出不能冲抵它自己的输入。
                    if (stepIndex == terminalStep) continue;
                    PlanStep step = steps.get(stepIndex);
                    if (IngredientKey.of(step.output()).equals(key)) {
                        produced = SaturatingLongMath.add(
                                produced, step.totalOutputCount());
                    }
                }
                long externalNeeded = Math.max(0L, entry.getValue() - produced);
                if (externalNeeded == 0L) continue;
                ItemStack display = key.stack(1);
                materials.put(key, new PlanResponse.Availability(
                        externalNeeded, countExactStack(display, stackAvailable)));
            }
        }
        return materials;
    }

    private static <K> long countOf(Map<K, ? extends Number> counts, K key) {
        Number count = counts.get(key);
        return count == null ? 0L : count.longValue();
    }

    private static long countAvailable(Map<Item, ? extends Number> counts, Item item) {
        return countOf(counts, item);
    }

    /** 每个已知操作只计一次；同一操作的催化剂槽相加，不同操作只需保留峰值。 */
    private static Map<IngredientKey, Long> traceDemand(List<PlanStep> steps) {
        Map<IngredientKey, Long> consumed = new LinkedHashMap<>();
        Map<IngredientKey, Long> peak = new LinkedHashMap<>();
        for (PlanStep step : steps) {
            Map<IngredientKey, Long> reusable = new LinkedHashMap<>();
            if (step.traceInputs() != null) {
                for (var input : step.traceInputs()) {
                    mergeDemand(input.role() == DemandRole.CATALYST ? reusable : consumed,
                            input.material(), input.quantity());
                }
            } else {
                for (int slot = 0; slot < step.inputs().size(); slot++) {
                    mergeDemand(step.inputRole(slot) == DemandRole.CATALYST ? reusable : consumed,
                            step.inputs().get(slot), step.totalInputCount(slot, step.batches()));
                }
            }
            reusable.forEach((key, quantity) -> peak.merge(key, quantity, Math::max));
        }
        peak.forEach((key, quantity) -> consumed.merge(key, quantity, SaturatingLongMath::add));
        return consumed;
    }

    private static int terminalStepIndex(ItemStack targetOutput, List<PlanStep> steps) {
        IngredientKey targetKey = IngredientKey.of(targetOutput);
        for (int i = steps.size() - 1; i >= 0; i--) {
            if (IngredientKey.of(steps.get(i).output()).equals(targetKey)) return i;
        }
        return -1;
    }

    private static Map<IngredientKey, PlanResponse.Availability> traceAllocations(
            List<PlanStep> steps, Map<StackKey, ? extends Number> stock) {
        var demand = new GraphMaterialDemand();
        Map<IngredientKey, Long> extensions = new LinkedHashMap<>();
        for (int i = 0; i < steps.size(); i++) {
            var trace = steps.get(i).traceInputs();
            if (trace == null) continue;
            for (var input : trace) {
                if (input.source() == TraceSource.PRODUCER || input.source() == TraceSource.UNKNOWN
                        || input.source() == TraceSource.PENDING) continue;
                demand.add(input.material(), input.quantity(), input.role(), i, input.source() == TraceSource.MISSING);
                if (input.extensionId() != null) mergeDemand(extensions, input.material(), input.quantity());
            }
        }
        return externalMaterials(demand, stock, extensions);
    }

    /** 外部材料仅来自图上已分配的初始库存和未分配需求，保留图选定的精确身份。 */
    public static Map<IngredientKey, PlanResponse.Availability> buildGraphNetMaterials(
            PlanGraphView graph,
            Map<StackKey, ? extends Number> stackAvailable) {
        var demand = new GraphMaterialDemand();
        Map<Integer, Map<Integer, DemandRole>> roles = new LinkedHashMap<>();
        for (var node : graph.nodes()) {
            Map<Integer, DemandRole> inputs = new LinkedHashMap<>();
            for (var input : node.inputs()) inputs.put(input.portIndex(), input.role());
            roles.put(node.nodeId(), inputs);
        }
        for (var edge : graph.edges()) {
            if (edge.source().initial()) {
                demand.add(edge.material(), edge.quantity(), roles.getOrDefault(edge.consumerNodeId(), Map.of())
                        .getOrDefault(edge.consumerPortIndex(), DemandRole.CONSUMED), edge.consumerNodeId(), false);
            }
        }
        for (var input : graph.unresolved()) {
            demand.add(input.display(), input.quantity(), roles.getOrDefault(input.consumerNodeId(), Map.of())
                    .getOrDefault(input.consumerPortIndex(), DemandRole.CONSUMED), input.consumerNodeId(), true);
        }
        for (var root : graph.roots()) {
            for (var edge : root.allocations()) {
                if (edge.source().initial()) demand.add(edge.material(), edge.quantity(), root.role(), -1, false);
            }
            demand.add(root.display(), root.unresolvedQuantity(), root.role(), -1, true);
        }
        return externalMaterials(demand, stackAvailable, graph.extensionAmounts());
    }

    private static Map<IngredientKey, PlanResponse.Availability> externalMaterials(
            GraphMaterialDemand demand, Map<StackKey, ? extends Number> stackAvailable,
            Map<IngredientKey, Long> extensionAmounts) {
        demand.mergeCatalysts();
        Map<IngredientKey, Long> initial = demand.initial;
        Map<IngredientKey, Long> unresolved = demand.unresolved;

        Map<IngredientKey, PlanResponse.Availability> result = new LinkedHashMap<>();
        initial.forEach((key, count) -> {
            long available = SaturatingLongMath.add(countOf(stackAvailable, StackKey.of(key.stack(1), true)),
                    extensionAmounts.getOrDefault(key, 0L));
            result.put(key, new PlanResponse.Availability(count, available));
        });
        for (Map.Entry<IngredientKey, Long> entry : unresolved.entrySet()) {
            IngredientKey key = entry.getKey();
            long quantity = entry.getValue();
            PlanResponse.Availability allocated = result.get(key);
            // 未分配需求不能被同名库存冲销，只能在新规划中重新匹配。
            result.put(key, allocated == null
                    ? new PlanResponse.Availability(quantity,
                            countOf(stackAvailable, StackKey.of(key.stack(1), true)), quantity)
                    : new PlanResponse.Availability(SaturatingLongMath.add(allocated.needed(), quantity),
                            allocated.available(), SaturatingLongMath.add(allocated.missingCount(), quantity)));
        }
        return result;
    }

    /** 同一操作的催化剂槽相加，不同操作复用；未分配份额仍保留为必须重新规划的缺口。 */
    private static final class GraphMaterialDemand {
        private final Map<IngredientKey, Long> initial = new LinkedHashMap<>();
        private final Map<IngredientKey, Long> unresolved = new LinkedHashMap<>();
        private final Map<Integer, Map<IngredientKey, CatalystDemand>> catalysts = new LinkedHashMap<>();

        private void add(ItemStack material, long quantity, DemandRole role, int consumer, boolean shortage) {
            if (material.isEmpty() || quantity <= 0L) return;
            if (role != DemandRole.CATALYST) {
                mergeDemand(shortage ? unresolved : initial, material, quantity);
                return;
            }
            var operation = catalysts.computeIfAbsent(consumer, ignored -> new LinkedHashMap<>());
            operation.merge(IngredientKey.of(material), new CatalystDemand(quantity, shortage ? quantity : 0L),
                    (left, right) -> new CatalystDemand(SaturatingLongMath.add(left.quantity(), right.quantity()),
                            SaturatingLongMath.add(left.missing(), right.missing())));
        }

        private void mergeCatalysts() {
            Map<IngredientKey, CatalystDemand> peak = new LinkedHashMap<>();
            for (var operation : catalysts.values()) {
                operation.forEach((key, demand) -> peak.merge(key, demand,
                        (left, right) -> new CatalystDemand(Math.max(left.quantity(), right.quantity()),
                                Math.max(left.missing(), right.missing()))));
            }
            peak.forEach((key, demand) -> {
                long allocated = demand.quantity() - demand.missing();
                if (allocated > 0L) initial.merge(key, allocated, SaturatingLongMath::add);
                if (demand.missing() > 0L) unresolved.merge(key, demand.missing(), SaturatingLongMath::add);
            });
        }

        private record CatalystDemand(long quantity, long missing) {}
    }

    private static void mergeDemand(Map<IngredientKey, Long> demand,
                                    ItemStack material, long quantity) {
        if (material == null || material.isEmpty() || quantity <= 0L) return;
        IngredientKey key = IngredientKey.of(material);
        demand.merge(key, quantity, SaturatingLongMath::add);
    }

    private static Map<IngredientKey, PlanResponse.Availability> buildDisplayMaterials(
            Map<IngredientKey, PlanResponse.Availability> netMaterials,
            Map<Item, Ingredient> itemSources,
            Map<Item, ? extends Number> itemAvailable,
            Map<StackKey, ? extends Number> stackAvailable,
            Map<IngredientKey, Long> grossDemand) {

        Map<IngredientKey, PlanResponse.Availability> displayMaterials = new LinkedHashMap<>();
        for (Map.Entry<IngredientKey, Long> entry : grossDemand.entrySet()) {
            IngredientKey key = entry.getKey();
            ItemStack display = key.stack(1);
            Ingredient source = itemSources.get(key.item());
            boolean nbtStrict = source != null && IngredientMatcher.requiresNbt(source);
            long have;
            IngredientKey materialKey = key;
            if (source != null && !nbtStrict) {
                // 普通配方的展示堆可以带标签，但计数仍按任意同种物品合并。
                have = countAvailable(itemAvailable, key.item());
                materialKey = IngredientKey.of(new ItemStack(key.item()));
            } else if (source != null) {
                have = display.hasTag() ? countExactStack(display, stackAvailable)
                        : countNbtMatching(source, stackAvailable);
            } else {
                have = display.hasTag()
                        ? countExactStack(display, stackAvailable)
                        : countAvailable(itemAvailable, key.item());
            }
            PlanResponse.Availability availability =
                    new PlanResponse.Availability(entry.getValue(), have);
            displayMaterials.merge(materialKey, availability, (left, right) ->
                    new PlanResponse.Availability(SaturatingLongMath.add(left.needed(), right.needed()),
                            Math.max(left.available(), right.available())));
        }
        // 树节点保留总需求，缺口则只计算计划产出无法覆盖的需求。
        displayMaterials.replaceAll((key, gross) -> {
            PlanResponse.Availability net = netMaterials.get(key);
            return new PlanResponse.Availability(gross.needed(), gross.available(),
                    net == null ? 0 : net.missingCount());
        });
        for (Map.Entry<IngredientKey, PlanResponse.Availability> entry : netMaterials.entrySet()) {
            displayMaterials.putIfAbsent(entry.getKey(), entry.getValue());
        }
        return displayMaterials;
    }

    private static long countNbtMatching(Ingredient ingredient,
                                         Map<StackKey, ? extends Number> available) {
        long total = 0L;
        for (Map.Entry<StackKey, ? extends Number> entry : available.entrySet()) {
            if (IngredientMatcher.test(ingredient, entry.getKey())) {
                total = SaturatingLongMath.add(total, entry.getValue().longValue());
            }
        }
        return total;
    }

    private static long countExactStack(ItemStack expected,
                                        Map<StackKey, ? extends Number> available) {
        long total = 0L;
        for (Map.Entry<StackKey, ? extends Number> entry : available.entrySet()) {
            if (MaterialMatcher.equivalentRuntimeFragment(entry.getKey().toStack(), expected)) {
                total = SaturatingLongMath.add(total, entry.getValue().longValue());
            }
        }
        return total;
    }

    public record Result(boolean feasible,
                         Map<IngredientKey, PlanResponse.Availability> materials,
                          Map<IngredientKey, Long> leftovers) {
        public Result {
            materials = Collections.unmodifiableMap(new LinkedHashMap<>(materials));
            leftovers = Collections.unmodifiableMap(new LinkedHashMap<>(leftovers));
        }
    }
}
