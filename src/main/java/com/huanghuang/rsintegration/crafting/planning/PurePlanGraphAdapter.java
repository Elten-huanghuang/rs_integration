package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.PlanStep.TraceSource;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.common.crafting.PartialNBTIngredient;

import javax.annotation.Nullable;
import java.util.stream.Stream;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.item.Items;

/** 将成功搜索的材料事件转成执行图，不重新搜索配方或重选 NBT 变体。 */
public final class PurePlanGraphAdapter {
    private PurePlanGraphAdapter() {}

    public static CraftPlanGraph toInputGraph(
            PureRecipePlanner.Result result, Map<StackKey, ? extends Number> available,
            List<ScaledIngredientSpec> terminalInputs) {
        Builder builder = replay(result, available);
        List<IngredientRef> roots = result.materialFlow().roots();
        return roots.stream().anyMatch(root -> root.slotBinding() != null)
                ? builder.finishOutput(roots, false) : builder.finish(terminalInputs);
    }

    /** 自增和反向换算已经按最终产物规划，不得再追加一次原终端配方。 */
    public static CraftPlanGraph toOutputGraph(
            PureRecipePlanner.Result result, Map<StackKey, ? extends Number> available) {
        return replay(result, available).finishOutput(
                result.materialFlow().roots(), result.materialFlow().additionalOutput());
    }

    /** 冻结待证图，沿用普通材料流重放；原生待收货只在消费端绑定 ProducerOutput。 */
    public static CraftPlanGraph preparePatternGraph(PureRecipePlanner.Result result,
            Map<StackKey, ? extends Number> available, List<PatternLeaf> leaves,
            @Nullable List<ScaledIngredientSpec> terminalInputs) {
        if (!result.hasPendingPatterns() || result.materialFlow() == null || leaves.isEmpty()) {
            throw new IllegalArgumentException("样板图缺少冻结委托需求");
        }
        var flow = result.materialFlow();
        Builder builder = initialStock(available, flow.events(), flow.excludedInitialOutput());
        for (var leaf : leaves) builder.nativeLeaf(leaf);
        for (var event : flow.events()) {
            PlanningThreadContext.throwIfCancelled();
            if (event instanceof PureRecipePlanner.MaterialUse use) {
                var demand = use.demand();
                if (demand.rawTagIdentity() == RawTagIdentity.EMPTY && (demand.mixedModes()
                        || demand.slotBinding() != null || demand.nbtMatchMode() != NbtMatchMode.ANY)) {
                    throw new IllegalArgumentException("严格材料的空标签无法在执行图中保留");
                }
                builder.consume(use);
            }
            else if (event instanceof PureRecipePlanner.Production production) builder.produce(production);
            else if (event instanceof PureRecipePlanner.PatternDemand pending) builder.delegate(pending);
        }
        if (terminalInputs == null || flow.outputTarget()) {
            return builder.finishOutput(flow.roots(), flow.additionalOutput());
        }
        // 委托根端口保留原记录，不以归一化库存键为不同原始标签的叶重新选路。
        if (flow.roots().stream().anyMatch(input -> input.patternBoundary() != null)) {
            return builder.finishPatternInputs(flow.roots(), terminalInputs);
        }
        return builder.finish(terminalInputs);
    }

    public static List<IngredientRef> normalizedRoots(List<IngredientRef> roots) {
        return PureDemandNormalizer.mergeEquivalent(roots);
    }

    public static ItemStack displayStack(MaterialRef material) {
        return stack(material);
    }

    public static boolean targetsOutput(PureRecipePlanner.Result result,
                                        RecipeNode target) {
        if (result == null || result.materialFlow() == null || target == null
                || !result.materialFlow().outputTarget()) return false;
        List<IngredientRef> roots = result.materialFlow().roots();
        return roots.size() == 1
                && roots.get(0).alternatives().equals(List.of(target.output()));
    }

    private static Builder replay(
            PureRecipePlanner.Result result, Map<StackKey, ? extends Number> available) {
        if (!result.feasible() || result.materialFlow() == null) {
            throw new IllegalArgumentException("Pure plan has no successful material flow");
        }
        var flow = result.materialFlow();
        Builder builder = initialStock(available, flow.events(), flow.excludedInitialOutput());
        for (PureRecipePlanner.FlowEvent event : flow.events()) {
            if (event instanceof PureRecipePlanner.MaterialUse use) builder.consume(use);
            else builder.produce((PureRecipePlanner.Production) event);
        }
        return builder;
    }

    /** 只重放已完成的生产和已分配的根。尚处于搜索栈中的消费者不形成缺口或扣料。 */
    @Nullable
    public static CraftPlanGraph toDraftInputGraph(
            PureRecipePlanner.Result result, Map<StackKey, ? extends Number> available) {
        if (result.status() != PureRecipePlanner.Status.SEARCH_LIMIT || result.draftFlow() == null) return null;
        var draft = result.draftFlow();
        Set<Integer> completed = new HashSet<>();
        for (var event : draft.events()) {
            PlanningThreadContext.throwIfCancelled();
            if (event instanceof PureRecipePlanner.Production production) {
                if (production.batches() > Integer.MAX_VALUE) return null;
                completed.add(production.node());
            }
        }
        var builder = initialStock(available, draft.events(), null);
        for (var event : draft.events()) {
            PlanningThreadContext.throwIfCancelled();
            if (event instanceof PureRecipePlanner.MaterialUse use) {
                if (use.consumer() < 0 || completed.contains(use.consumer())) builder.consume(use);
            } else {
                builder.produce((PureRecipePlanner.Production) event);
            }
        }
        return builder.finishDraft(draft.roots());
    }

    private static Builder initialStock(Map<StackKey, ? extends Number> available,
                                        List<PureRecipePlanner.FlowEvent> events,
                                        @Nullable MaterialRef excludedOutput) {
        Builder builder = new Builder();
        Map<StackKey, MaterialRef> usedItems = null;
        Set<MaterialRef> used = null;
        // 重放只按已记录的精确身份取料；库存较小时不必为了筛选先遍历轨迹。
        if (available.size() > events.size()) {
            used = new HashSet<>();
            Map<StackKey, MaterialRef> itemIndex = new HashMap<>();
            for (var event : events) {
                if (!(event instanceof PureRecipePlanner.MaterialUse use)) continue;
                for (var material : use.materials().keySet()) {
                    used.add(material);
                    if (material.isItem()) {
                        BuiltInRegistries.ITEM.getOptional(material.itemId()).ifPresent(item ->
                                itemIndex.putIfAbsent(new StackKey(item, material.nbt()), material));
                    }
                }
            }
            usedItems = itemIndex;
        }
        for (var entry : available.entrySet()) {
            var count = entry.getValue();
            if (count == null || count.longValue() <= 0L) continue;
            var key = entry.getKey();
            MaterialRef material;
            if (usedItems != null && !(key.item() instanceof FluidTokenItem)) {
                material = usedItems.get(key);
                if (material == null && BuiltInRegistries.ITEM.getKey(key.item()) != null) continue;
                if (material == null) material = ImmutableRecipeGraphProjector.material(key.toStack(), true);
            } else {
                // 流体凭据可能以不同的序列化数量指代同一流体，仍需完整解码身份。
                material = ImmutableRecipeGraphProjector.material(key.toStack(), true);
            }
            if (material.equals(excludedOutput) || used != null && !used.contains(material)) continue;
            var identity = new MaterialKey(key.item(), key.tag());
            builder.publish(material, identity, new MaterialSource.InitialPool(identity), count.longValue());
        }
        return builder;
    }

    /** 将轨迹绑定到已生成的卡片；缺失的生产卡片不能改指到下一张。 */
    public static void attachPreviewTrace(List<PlanStep> steps, PureRecipePlanner.PreviewTrace trace,
                                          Map<Integer, Integer> cards, int terminal) {
        cards.forEach((ordinal, card) -> steps.set(card, steps.get(card).withTraceInputs(
                previewInputs(trace.inputs().get(ordinal), cards))));
        if (terminal >= 0 && trace.roots() != null) {
            steps.set(terminal, steps.get(terminal).withTraceInputs(
                    previewInputs(trace.roots(), cards)));
        }
    }

    private static List<PlanStep.TraceInput> previewInputs(List<PureRecipePlanner.PreviewDemand> demands,
                                                          Map<Integer, Integer> cards) {
        return demands.stream().map(d -> {
            int producer = cards.getOrDefault(d.producer(), -1);
            TraceSource source;
            if (d.producer() >= 0) source = producer >= 0 ? TraceSource.PRODUCER : TraceSource.UNKNOWN;
            else if (d.extensionId() != null) source = TraceSource.EXTENSION;
            else if (d.pending()) source = TraceSource.PENDING;
            else if (d.shortage()) source = TraceSource.MISSING;
            else source = TraceSource.STOCK;
            return new PlanStep.TraceInput(stack(d.material()), d.quantity(), d.role(), producer,
                    source, d.extensionId());
        }).toList();
    }

    public static Map<IngredientKey, Long> previewShortages(
            PureRecipePlanner.Result result, Map<StackKey, ? extends Number> available) {
        boolean traced = result.previewTrace() != null;
        if (result.missing().isEmpty() || !traced && !PureRecipePlanner.hasShortage(result)) return Map.of();

        Map<MaterialRef, Long> stock = traced ? Map.of() : ImmutableRecipeGraphProjector.projectAvailability(available);
        Map<IngredientKey, Long> shortages = new LinkedHashMap<>();
        for (IngredientRef demand : result.missing()) {
            long count = demand.count();
            // 草稿轨迹已扣除分配量；只有未生成轨迹的搜索诊断仍是原始需求。
            if (!traced) {
                long matching = stock.entrySet().stream()
                        .filter(entry -> ImmutableRecipeGraphProjector.matchesIngredient(entry.getKey(), demand))
                        .mapToLong(Map.Entry::getValue).reduce(0L, SaturatingLongMath::add);
                count -= matching;
            }
            if (count > 0L) {
                shortages.merge(IngredientKey.of(stack(demand.alternatives().get(0))), count, SaturatingLongMath::add);
            }
        }
        return shortages;
    }

    private static ItemStack stack(MaterialRef material) {
        if (material.isFluid()) {
            ItemStack token = FluidTokenItem.tokenFor(new IntegrationResourceKey(
                    IntegrationResourceKey.ResourceKind.FLUID,
                    material.resourceId(), parseTag(material.nbt())), 1);
            if (token.isEmpty()) throw new IllegalArgumentException("Unavailable fluid token");
            return token;
        }
        ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(material.itemId()));
        if (stack.isEmpty()) throw new IllegalArgumentException("Unknown planned item " + material);
        if (!material.nbt().isEmpty()) stack.setTag(parseTag(material.nbt()));
        return stack;
    }

    private static CompoundTag parseTag(String nbt) {
        if (nbt == null || nbt.isEmpty()) return new CompoundTag();
        CompoundTag parsed = CanonicalNbt.copyParsedTag(nbt);
        if (parsed != null) return parsed;
        try {
            return TagParser.parseTag(nbt);
        } catch (CommandSyntaxException exception) {
            throw new IllegalArgumentException("Invalid planned material NBT", exception);
        }
    }

    private static Ingredient exactIngredient(List<RootAllocation> supplies) {
        if (supplies.size() == 1) {
            return StrictNBTIngredient.of(supplies.get(0).material().toStack(1));
        }
        List<Ingredient> choices = supplies.stream().map(RootAllocation::material).distinct()
                .map(material -> (Ingredient) StrictNBTIngredient.of(material.toStack(1)))
                .toList();
        return choices.size() == 1 ? choices.get(0)
                : CompoundIngredient.of(choices.toArray(Ingredient[]::new));
    }

    private static Ingredient executionIngredient(IngredientRef demand, List<RootAllocation> supplies) {
        if (!demand.mixedModes()) return exactIngredient(supplies);
        Ingredient[] branches = new Ingredient[demand.alternatives().size()];
        for (int i = 0; i < branches.length; i++) {
            MaterialRef expected = demand.alternatives().get(i);
            ItemStack template = stack(expected);
            NbtMatchMode mode = demand.modeAt(i);
            branches[i] = switch (mode) {
                case ANY -> Ingredient.of(template.getItem());
                case EXACT -> StrictNBTIngredient.of(template);
                case PARTIAL -> PartialNBTIngredient.of(template.getItem(), parseTag(expected.nbt()));
                case SLASHBLADE, STACK_IDENTITY -> new FrozenInputBranch(template, expected, mode);
            };
        }
        // 执行图不序列化内部谓词，不经 Forge 的配方序列化器合并分支。
        return new FrozenInputAlternatives(List.of(branches));
    }

    private static List<FrozenOutput> guaranteedOutputs(PureRecipePlanner.Production production) {
        // 保持选中产物为首端口，再按冻结配方的顺序声明其余产物。
        var declared = production.recipe().guaranteedOutputs();
        Long selected = declared.get(production.output());
        if (declared.size() == 1 && selected != null) {
            return List.of(freezeOutput(production.output(), selected));
        }
        Map<MaterialRef, Long> produced = new LinkedHashMap<>();
        produced.put(production.output(), production.recipe().outputCount());
        produced.putAll(declared);
        List<FrozenOutput> frozen = new ArrayList<>(produced.size());
        produced.forEach((ref, count) -> frozen.add(freezeOutput(ref, count)));
        return List.copyOf(frozen);
    }

    private static FrozenOutput freezeOutput(MaterialRef ref, long perBatch) {
        if (!ref.isFluid()) {
            var item = BuiltInRegistries.ITEM.get(ref.itemId());
            if (item != Items.AIR && !(item instanceof FluidTokenItem)) {
                String nbt = ref.nbt();
                MaterialKey material = MaterialKey.fromCanonical(item, nbt);
                IntegrationResourceKey resource = nbt.isEmpty()
                        ? new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, ref.itemId(), null)
                        : new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, ref.itemId(), parseTag(nbt));
                return new FrozenOutput(ref, material, perBatch, resource);
            }
        }
        ItemStack display = stack(ref);
        IntegrationResourceKey resource = FluidTokenItem.resource(display);
        return new FrozenOutput(ref, MaterialKey.of(display), perBatch,
                resource == null ? IntegrationResourceKey.item(display) : resource);
    }

    private record FrozenOutput(MaterialRef ref, MaterialKey material, long perBatch, IntegrationResourceKey resource) {
        OutputDeclaration declare(NodeId node, int port, int executions) {
            long count = Math.multiplyExact(perBatch, executions);
            return new OutputDeclaration(new OutputPortId(node, port), material, count,
                    port == 0 ? OutputKind.PRIMARY : OutputKind.SECONDARY,
                    count, count, OutputProbability.guaranteed(), ref.runtimeNbt() || ref.constrainedNbt(), null, resource);
        }
    }

    private static final class FrozenInputAlternatives extends CompoundIngredient {
        private FrozenInputAlternatives(List<Ingredient> children) {
            super(children);
        }
    }

    private static final class FrozenInputBranch extends Ingredient implements IngredientMatcher.AuthoritativePredicate {
        private final MaterialRef expected;
        private final NbtMatchMode mode;

        private FrozenInputBranch(ItemStack template, MaterialRef expected, NbtMatchMode mode) {
            super(Stream.of(new ItemValue(template)));
            this.expected = expected;
            this.mode = mode;
        }

        @Override
        public boolean test(@Nullable ItemStack actual) {
            return actual != null && !actual.isEmpty() && ImmutableRecipeGraphProjector.matchesAlternative(
                    ImmutableRecipeGraphProjector.material(actual, true), expected, mode);
        }

        @Override
        public boolean isSimple() {
            return false;
        }
    }

    private static final class Lot {
        private final MaterialKey material;
        private final MaterialSource source;
        private long remaining;

        private Lot(MaterialKey material, MaterialSource source, long remaining) {
            this.material = material;
            this.source = source;
            this.remaining = remaining;
        }
    }

    private static final class Builder {
        private final Map<MaterialRef, Deque<Lot>> stock = new HashMap<>();
        private final Map<Integer, Map<Integer, PendingInput>> inputs = new HashMap<>();
        private final List<CraftNode> nodes = new ArrayList<>();
        private final List<MaterialAllocation> allocations = new ArrayList<>();
        private final Map<Integer, List<RootAllocation>> rootSupply = new LinkedHashMap<>();
        private final Map<MaterialKey, Ingredient> strictIngredientCache = new HashMap<>();
        private Map<PatternTarget, PatternPort> nativePorts;
        private long nextAllocation;
        private int nextNode;

        private Ingredient cachedExactIngredient(List<RootAllocation> supplies) {
            if (supplies.size() == 1) {
                MaterialKey key = supplies.get(0).material();
                return strictIngredientCache.computeIfAbsent(key,
                        k -> StrictNBTIngredient.of(k.toStack(1)));
            }
            return exactIngredient(supplies);
        }

        private ItemStack displayStack(RootAllocation supply) {
            if (nativePorts != null && supply.source() instanceof MaterialSource.ProducerOutput producer) {
                var node = nodes.get(producer.outputPort().nodeId().value());
                if (node.isPatternLeaf()) return node.patternLeaf().target().toStack();
            }
            return supply.material().toStack(1);
        }

        private Ingredient cachedExecutionIngredient(IngredientRef demand, List<RootAllocation> supplies) {
            var boundary = demand.patternBoundary();
            if (boundary != null && boundary.target() != null && boundary.target().tagKind() == PatternTarget.TagKind.EMPTY) {
                // MaterialKey 会归一化空标签，严格谓词必须取回原生端口上的原始栈。
                var expected = boundary.target();
                for (var supply : supplies) {
                    if (!expected.equals(PatternTarget.of(displayStack(supply)))) {
                        throw new IllegalArgumentException("样板空标签与普通供料无法无损合并");
                    }
                }
                return StrictNBTIngredient.of(expected.toStack());
            }
            return !demand.mixedModes() ? cachedExactIngredient(supplies) : executionIngredient(demand, supplies);
        }

        private void publish(MaterialRef ref, MaterialKey material, MaterialSource source, long amount) {
            stock.computeIfAbsent(ref, ignored -> new ArrayDeque<>())
                    .add(new Lot(material, source, amount));
        }

        private void nativeLeaf(PatternLeaf leaf) {
            if (leaf.certified()) throw new IllegalArgumentException("候选图不得跳过原生证书核验");
            if (nativePorts == null) nativePorts = new LinkedHashMap<>();
            var node = CraftNode.nativePattern(new NodeId(nextNode++), leaf);
            if (nativePorts.putIfAbsent(leaf.target(), new PatternPort(node)) != null) {
                throw new IllegalArgumentException("重复的原生委托组");
            }
            nodes.add(node);
        }

        private void delegate(PureRecipePlanner.PatternDemand pending) {
            var boundary = pending.boundary();
            if (boundary.unknown() || boundary.target() == null || nativePorts == null) {
                throw new IllegalArgumentException("样板身份未核验");
            }
            var port = nativePorts.get(boundary.target());
            var demand = pending.demand();
            if (port == null || pending.amount() > port.remaining || demand.role() != DemandRole.CONSUMED
                    || demand.slotBinding() != null || demand.transition() != null
                    || !RecipeMaterialProjection.matchesIngredient(port.material, demand)) {
                throw new IllegalArgumentException("样板委托不能满足记录的消费端口");
            }
            port.remaining -= pending.amount();
            var output = port.node.outputs().get(0);
            var supply = new RootAllocation(new MaterialSource.ProducerOutput(output.id()), output.material(), pending.amount());
            if (pending.consumer() < 0) {
                rootSupply.computeIfAbsent(pending.port(), ignored -> new ArrayList<>()).add(supply);
                return;
            }
            var recorded = inputs.get(pending.consumer());
            PendingInput previous = recorded == null ? null : recorded.get(pending.port());
            if (previous == null) {
                // 仅记录既有消费契约，不产生实际库存或普通取料事件。
                addInput(new PureRecipePlanner.MaterialUse(pending.consumer(), pending.port(), demand, Map.of()),
                        List.of(supply));
            } else {
                var used = previous.use();
                if (Math.addExact(used.demand().count(), pending.amount()) != demand.count()
                        || !used.demand().withCount(demand.count()).equals(demand)) {
                    throw new IllegalArgumentException("样板消费契约变化");
                }
                previous.supply().addLast(new Lot(supply.material(), supply.source(), supply.quantity()));
                recorded.put(pending.port(), new PendingInput(new PureRecipePlanner.MaterialUse(
                        used.consumer(), used.port(), demand, used.materials(), used.sourceShares()), previous.supply()));
            }
        }

        private void consume(PureRecipePlanner.MaterialUse use) {
            List<RootAllocation> supply = takeRecorded(use.materials());
            for (var share : use.sourceShares()) {
                var material = new MaterialKey(share.key().item(), share.key().tag());
                supply.add(new RootAllocation(new MaterialSource.InitialPool(material, share.source()), material, share.count()));
            }
            if (use.consumer() < 0) {
                rootSupply.computeIfAbsent(use.port(), ignored -> new ArrayList<>()).addAll(supply);
            } else {
                addInput(use, supply);
            }
        }

        private void addInput(PureRecipePlanner.MaterialUse use, List<RootAllocation> supply) {
            PendingInput previous = inputs.computeIfAbsent(use.consumer(), ignored -> new LinkedHashMap<>())
                    .put(use.port(), new PendingInput(use, lots(supply)));
            if (previous != null) throw new IllegalArgumentException("Duplicate recorded input");
        }

        private List<RootAllocation> takeRecorded(Map<MaterialRef, Long> materials) {
            List<RootAllocation> supply = new ArrayList<>(materials.size());
            for (Map.Entry<MaterialRef, Long> entry : materials.entrySet()) {
                Deque<Lot> deque = stock.get(entry.getKey());
                if (deque == null) throw new IllegalArgumentException("Missing recorded material supply");
                supply.addAll(take(deque, entry.getValue()));
            }
            return supply;
        }

        private void produce(PureRecipePlanner.Production production) {
            Map<Integer, PendingInput> recorded = inputs.remove(production.node());
            List<Map.Entry<Integer, PendingInput>> ordered;
            if (recorded == null || recorded.isEmpty()) {
                ordered = List.of();
            } else if (recorded.size() == 1) {
                ordered = List.of(recorded.entrySet().iterator().next());
            } else {
                ordered = new ArrayList<>(recorded.entrySet());
                ordered.sort(Map.Entry.comparingByKey());
            }
            long remaining = production.batches();
            if (remaining <= 0L) return;
            var produced = guaranteedOutputs(production);
            boolean first = true;
            while (remaining > 0L) {
                int executions = (int) Math.min(Integer.MAX_VALUE, remaining);
                produceChunk(production, ordered, produced, executions, first);
                first = false;
                remaining -= executions;
            }
        }

        private void produceChunk(PureRecipePlanner.Production production,
                                  List<Map.Entry<Integer, PendingInput>> recorded,
                                  List<FrozenOutput> produced,
                                  int executions, boolean first) {
            NodeId node = new NodeId(nextNode++);
            List<InputDemand> demands = new ArrayList<>(recorded.size());
            Map<InputPortId, List<RootAllocation>> borrowed = null;
            for (int i = 0, n = recorded.size(); i < n; i++) {
                Map.Entry<Integer, PendingInput> entry = recorded.get(i);
                PendingInput pending = entry.getValue();
                IngredientRef demand = pending.use().demand();
                boolean catalyst = demand.role() == DemandRole.CATALYST;
                if (!catalyst && demand.count() % production.batches() != 0L) {
                    throw new IllegalArgumentException("Input cannot be split across execution batches");
                }
                long quantity = catalyst ? demand.count()
                        : Math.multiplyExact(demand.count() / production.batches(), executions);
                List<RootAllocation> supply = catalyst && !first
                        ? takeRecorded(pending.use().materials()) : take(pending.supply(), quantity);
                InputPortId port = new InputPortId(node, entry.getKey());
                demands.add(new InputDemand(port, cachedExecutionIngredient(demand, supply), quantity,
                        demand.transition() instanceof FrozenInputTransition.Wear wear
                                ? InputConsumption.durability(wear.damage()) : InputConsumption.fromDemandRole(demand.role()),
                        displayStack(supply.get(0)), demand.slotBinding()));
                for (int j = 0, m = supply.size(); j < m; j++) {
                    RootAllocation allocation = supply.get(j);
                    allocations.add(new MaterialAllocation(new AllocationId(nextAllocation++),
                            port, allocation.source(), allocation.material(), allocation.quantity()));
                }
                if (catalyst) {
                    if (borrowed == null) borrowed = new LinkedHashMap<>();
                    borrowed.put(port, supply);
                }
            }
            List<OutputDeclaration> outputs = new ArrayList<>(produced.size());
            for (int i = 0, n = produced.size(); i < n; i++) {
                FrozenOutput output = produced.get(i);
                var declaration = output.declare(node, outputs.size(), executions);
                outputs.add(declaration);
                publish(output.ref(), output.material(), new MaterialSource.ProducerOutput(declaration.id()),
                        declaration.quantity());
            }
            if (!production.inputReturns().isEmpty()) {
                production.inputReturns().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                    var remainder = entry.getValue();
                    MaterialKey material = MaterialKey.of(stack(remainder.material()));
                    OutputPortId returned = new OutputPortId(node, outputs.size());
                    var input = new InputPortId(node, entry.getKey());
                    OutputKind kind = production.recipe().inputs().get(entry.getKey()).role() == DemandRole.DURABILITY
                            ? OutputKind.DURABILITY_RETURN : OutputKind.TRANSFORMED;
                    outputs.add(OutputDeclaration.item(returned, material, remainder.count(), kind,
                            remainder.count(), remainder.count(), OutputProbability.guaranteed(), false, input));
                    publish(remainder.material(), material, new MaterialSource.ProducerOutput(returned), remainder.count());
                });
            }
            if (borrowed != null) {
                borrowed.forEach((port, catalysts) -> {
                    for (RootAllocation catalyst : catalysts) {
                        OutputPortId returned = new OutputPortId(node, outputs.size());
                        outputs.add(OutputDeclaration.item(returned, catalyst.material(), catalyst.quantity(),
                                OutputKind.CATALYST_RETURN, catalyst.quantity(), catalyst.quantity(),
                                OutputProbability.guaranteed(), false, port));
                        MaterialRef ref = ImmutableRecipeGraphProjector.material(catalyst.material().toStack(1), true);
                        publish(ref, catalyst.material(), new MaterialSource.ProducerOutput(returned),
                                catalyst.quantity());
                    }
                });
            }
            nodes.add(new CraftNode(node, production.recipe().recipeId(),
                    production.recipe().modTypeId(), production.recipe().recipeTypeId(),
                    executions, List.of(), List.of(), false, null,
                    production.demandedOutput() == null ? null : stack(production.demandedOutput()),
                    demands, outputs, production.recipe().magicCosts()));
        }


        private CraftPlanGraph finish(List<ScaledIngredientSpec> terminalInputs) {
            // 只在已选定的供料中恢复原槽位；最大流避免宽标签抢走后续精确槽的材料。
            Deque<Lot> remaining = lots(rootSupply.values().stream().flatMap(List::stream).toList());
            Map<MaterialKey, Deque<Lot>> byMaterial = new HashMap<>();
            Map<StackKey, Long> supplied = new LinkedHashMap<>();
            for (Lot lot : remaining) {
                byMaterial.computeIfAbsent(lot.material, ignored -> new ArrayDeque<>()).addLast(lot);
                supplied.merge(new StackKey(lot.material.item(), lot.material.tag()),
                        lot.remaining, Math::addExact);
            }
            DirectMaterialAllocator.Result assigned =
                    DirectMaterialAllocator.allocateScaled(terminalInputs, supplied);
            if (!assigned.feasible()) throw new IllegalArgumentException("Terminal inputs differ from pure plan");
            Map<Integer, List<RootAllocation>> bySlot = new HashMap<>();
            for (DirectMaterialAllocator.Allocation allocation : assigned.allocations()) {
                MaterialKey material = new MaterialKey(allocation.material().item(), allocation.material().tag());
                Deque<Lot> matches = byMaterial.getOrDefault(material, new ArrayDeque<>());
                bySlot.computeIfAbsent(allocation.ingredientIndex(), ignored -> new ArrayList<>())
                        .addAll(take(matches, allocation.count()));
            }
            List<RootDemand> roots = new ArrayList<>();
            for (int index = 0; index < terminalInputs.size(); index++) {
                ScaledIngredientSpec spec = terminalInputs.get(index);
                if (spec.isEmpty()) continue;
                List<RootAllocation> supply = bySlot.get(index);
                IngredientRef original = spec.ingredient() instanceof CompoundIngredient
                        ? ImmutableRecipeGraphProjector.projectIngredient(spec) : null;
                roots.add(new RootDemand(original != null && original.mixedModes()
                        ? executionIngredient(original, supply) : exactIngredient(supply), spec.count(), 0,
                        supply.get(0).material().toStack(1), supply, spec.role()));
            }
            if (remaining.stream().anyMatch(lot -> lot.remaining > 0L)) {
                throw new IllegalArgumentException("Unused recorded terminal supply");
            }
            return graph(roots);
        }

        private CraftPlanGraph finishPatternInputs(List<IngredientRef> demands, List<ScaledIngredientSpec> terminalInputs) {
            var specs = terminalInputs.stream().filter(spec -> !spec.isEmpty()).toList();
            if (specs.size() != demands.size()) throw new IllegalArgumentException("样板终端输入端口布局未核验");
            var graph = finishOutput(demands, false);
            var byId = graph.nodesById();
            for (int i = 0; i < specs.size(); i++) {
                var spec = specs.get(i);
                var root = graph.rootDemands().get(i);
                if (spec.count() != root.quantity() || spec.role() != root.role()) {
                    throw new IllegalArgumentException("样板终端消费数量或角色变化");
                }
                for (var allocation : root.allocations()) {
                    ItemStack actual = allocation.material().toStack(1);
                    if (allocation.source() instanceof MaterialSource.ProducerOutput producer) {
                        var source = byId.get(producer.outputPort().nodeId());
                        if (source != null && source.isPatternLeaf()) actual = source.patternLeaf().target().toStack();
                    }
                    if (actual.isEmpty() || !IngredientMatcher.test(spec.ingredient(), actual)) {
                        throw new IllegalArgumentException("样板终端精确实物不满足原端口");
                    }
                }
            }
            return graph;
        }

        private CraftPlanGraph finishOutput(List<IngredientRef> demands, boolean additionalOutput) {
            List<RootDemand> roots = new ArrayList<>();
            for (int index = 0; index < demands.size(); index++) {
                IngredientRef demand = demands.get(index);
                List<RootAllocation> supply = rootSupply.getOrDefault(index, List.of());
                long quantity = demand.count();
                if (additionalOutput) {
                    // 旧库存只参与净增量计算，未投入本次复制的物品不能成为交付需求。
                    supply = supply.stream().filter(allocation ->
                            allocation.source() instanceof MaterialSource.ProducerOutput).toList();
                    quantity = supply.stream().mapToLong(RootAllocation::quantity).reduce(0L, Math::addExact);
                    if (quantity == 0L) throw new IllegalArgumentException("Additional output plan has no production");
                }
                if (supply.isEmpty()) throw new IllegalArgumentException("产物根缺少完整消费分配");
                roots.add(new RootDemand(cachedExecutionIngredient(demand, supply), quantity, 0L,
                        displayStack(supply.get(0)), supply, demand.role(), demand.slotBinding()));
            }
            return graph(roots);
        }

        private CraftPlanGraph finishDraft(List<IngredientRef> demands) {
            List<RootDemand> roots = new ArrayList<>();
            for (int index = 0; index < demands.size(); index++) {
                IngredientRef demand = demands.get(index);
                var supply = rootSupply.getOrDefault(index, List.of());
                var display = supply.isEmpty() ? stack(demand.alternatives().get(0))
                        : supply.get(0).material().toStack(1);
                roots.add(new RootDemand(supply.isEmpty() ? Ingredient.of(display)
                        : executionIngredient(demand, supply), demand.count(), supply.isEmpty() ? demand.count() : 0,
                        display, supply, demand.role(), demand.slotBinding()));
            }
            return graph(roots);
        }

        private CraftPlanGraph graph(List<RootDemand> roots) {
            if (!inputs.isEmpty()) throw new IllegalArgumentException("Recorded consumer did not complete");
            if (nativePorts != null && nativePorts.values().stream().anyMatch(port -> port.remaining != 0L)) {
                throw new IllegalArgumentException("原生委托组与消费数量不一致");
            }
            CraftPlanGraph graph = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION,
                    nodes, allocations, roots, List.of(), nodes.stream().map(CraftNode::id).toList());
            CraftPlanValidator.validate(graph);
            return graph;
        }

        private static Deque<Lot> lots(List<RootAllocation> supply) {
            Deque<Lot> lots = new ArrayDeque<>();
            for (RootAllocation allocation : supply) {
                lots.addLast(new Lot(allocation.material(), allocation.source(), allocation.quantity()));
            }
            return lots;
        }

        private static List<RootAllocation> take(Deque<Lot> lots, long quantity) {
            List<RootAllocation> supply = new ArrayList<>();
            long remaining = quantity;
            // FIFO 保留原来的材料来源顺序；耗尽的批次立即移除，取够即停。
            while (remaining > 0L && !lots.isEmpty()) {
                Lot lot = lots.peekFirst();
                long taken = Math.min(remaining, lot.remaining);
                if (taken > 0L) supply.add(new RootAllocation(lot.source, lot.material, taken));
                lot.remaining -= taken;
                remaining -= taken;
                if (lot.remaining == 0L) lots.removeFirst();
            }
            if (remaining != 0L) throw new IllegalArgumentException("Missing recorded material supply");
            return supply;
        }

        private static final class PatternPort {
            private final CraftNode node;
            private final MaterialRef material;
            private long remaining;

            private PatternPort(CraftNode node) {
                this.node = node;
                this.material = ImmutableRecipeGraphProjector.material(node.patternLeaf().target().toStack(), true);
                this.remaining = node.patternLeaf().amount();
            }
        }

        private record PendingInput(PureRecipePlanner.MaterialUse use, Deque<Lot> supply) {}
    }
}
