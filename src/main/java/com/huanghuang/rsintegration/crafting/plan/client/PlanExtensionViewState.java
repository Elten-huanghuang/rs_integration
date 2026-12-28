package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanExtensionState;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.PlanStep.TraceSource;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.SourceAllocation;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Context;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Decoration;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Material;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.MaterialNote;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Network;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Provider;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Source;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

public final class PlanExtensionViewState {
    private record Response(long sequence, Decoration decoration) {}

    private final Map<ResourceLocation, Response> responses = new LinkedHashMap<>();
    private UUID planId = UUID.randomUUID();
    private long revision;
    private long generation;
    private long decorationRevision;

    /** 仅在已发布数据可能发生变化时更新，避免每帧或每次搜索都重算。 */
    long decorationRevision() { return decorationRevision; }

    void invalidate() {
        generation++;
        decorationRevision++;
        responses.clear();
    }

    void newPlan() {
        invalidate();
        planId = UUID.randomUUID();
        revision = 0;
    }

    void update(PlanResponse plan, MaterialSourceSelection selection, boolean inventoryChange, Executor executor) {
        update(plan, selection, inventoryChange, executor, PlanExtensionState.providers());
    }

    void update(PlanResponse plan, MaterialSourceSelection selection, boolean inventoryChange, Executor executor,
                Map<ResourceLocation, Provider> registered) {
        ResourceLocation recipe = ResourceLocation.tryParse(plan.recipeId());
        if (registered.isEmpty() || recipe == null) return;
        long current = ++generation;
        decorationRevision++;
        if (inventoryChange) {
            revision++;
            responses.clear();
        }
        EnumSet<Source> sources = EnumSet.noneOf(Source.class);
        if (selection.inventory()) sources.add(Source.INVENTORY);
        if (selection.storageNetwork()) sources.add(Source.STORAGE_NETWORK);
        if (selection.backpacks()) sources.add(Source.BACKPACKS);
        record AllocationKey(IntegrationResourceKey key, ResourceLocation source) {}
        var bySource = new LinkedHashMap<AllocationKey, Long>();
        var external = new HashSet<IngredientKey>();
        boolean traced = plan.graph() == null && plan.standaloneSteps().stream().anyMatch(PlanStep::hasExtensionInputs);
        boolean complete = (plan.graph() != null || traced) && !plan.outcome().incomplete();
        if (plan.graph() != null) {
            plan.graph().visitExtensionAllocations((source, stack, count) ->
                    bySource.merge(new AllocationKey(key(stack), source), count, SaturatingLongMath::add));
        } else if (traced) {
            // 独立步骤按卡片访问一次，不能沿树上的重复引用累计，也不能从展示库存猜测来源。
            for (var step : plan.standaloneSteps()) {
                if (step.traceInputs() == null) {
                    complete = false;
                    continue;
                }
                for (var input : step.traceInputs()) {
                    if (input.source() == TraceSource.UNKNOWN) {
                        complete = false;
                        continue;
                    }
                    if (input.source() == TraceSource.PRODUCER) continue;
                    external.add(IngredientKey.of(input.material()));
                    if (input.extensionId() != null) {
                        bySource.merge(new AllocationKey(key(input.material()), input.extensionId()),
                                input.quantity(), SaturatingLongMath::add);
                    }
                }
            }
        }
        List<Material> materials = plan.graph() == null && !traced ? List.of() : plan.materials().entrySet().stream()
                .filter(entry -> !traced || external.contains(entry.getKey()))
                .filter(entry -> !entry.getKey().stack(1).isEmpty())
                .map(entry -> new Material(key(entry.getKey().stack(1)), entry.getValue().needed(),
                        entry.getValue().available(), entry.getValue().missingCount()))
                .toList();
        List<SourceAllocation> allocations = bySource.entrySet().stream()
                .map(entry -> new SourceAllocation(entry.getKey().key(), entry.getKey().source(), entry.getValue()))
                .toList();
        Context context = new Context(planId, revision, recipe, plan.repeatCount(),
                Optional.ofNullable(plan.storageReference())
                        .map(reference -> new Network(reference.backendId().value(), reference.networkId())),
                sources, materials, complete, allocations, routeGaps(plan, materials, complete));
        registered.forEach((id, provider) -> {
            responses.put(id, new Response(0, null));
            AtomicLong sequence = new AtomicLong();
            try {
                provider.onPlan(context, decoration -> {
                    Objects.requireNonNull(decoration);
                    long publication = sequence.incrementAndGet();
                    executor.execute(() -> {
                        if (generation != current) return;
                        Response previous = responses.get(id);
                        if (previous.sequence() < publication) {
                            responses.put(id, new Response(publication, decoration));
                            decorationRevision++;
                        }
                    });
                });
            } catch (RuntimeException exception) {
                RsiCore.LOGGER.warn("[RSI-Plan] Extension {} failed", id, exception);
            }
        });
    }

    /** 草稿的展示缺口与实际分配分开传递。存在待展开的根或非消耗品时，不提供整条路线的试算。 */
    private static Map<IntegrationResourceKey, Long> routeGaps(PlanResponse plan, List<Material> materials,
                                                               boolean complete) {
        var graph = plan.graph();
        if (graph == null || !graph.hasUnresolvedDemands()) return Map.of();
        for (var root : graph.roots()) {
            if (root.pending() || root.unresolvedQuantity() > 0 && root.role() != DemandRole.CONSUMED) return Map.of();
        }
        if (!graph.unresolved().isEmpty()) {
            record Port(int node, int input) {}
            var unresolved = new HashSet<Port>();
            for (var input : graph.unresolved()) {
                if (input.display().isEmpty()) return Map.of();
                unresolved.add(new Port(input.consumerNodeId(), input.consumerPortIndex()));
            }
            for (var node : graph.nodes()) {
                for (var port : node.inputs()) {
                    if (port.role() == DemandRole.CONSUMED) unresolved.remove(new Port(node.nodeId(), port.portIndex()));
                }
            }
            if (!unresolved.isEmpty()) return Map.of();
        }
        Map<IntegrationResourceKey, Long> gaps = new LinkedHashMap<>();
        if (complete) {
            for (var material : materials) {
                if (material.missing() > 0) gaps.merge(material.key(), material.missing(), SaturatingLongMath::add);
            }
        } else {
            graph.visitUnresolvedDemand((stack, count) -> {
                if (!stack.isEmpty() && count > 0) gaps.merge(key(stack), count, SaturatingLongMath::add);
            });
        }
        return gaps;
    }

    List<String> summaries() {
        return decorations().flatMap(decoration -> decoration.summaryLines().stream()).toList();
    }

    boolean hasNotes() {
        return decorations().anyMatch(decoration -> !decoration.materials().isEmpty());
    }

    List<MaterialNote> notes(ItemStack stack) {
        if (stack.isEmpty() || responses.isEmpty()) return List.of();
        IntegrationResourceKey key = key(stack);
        return decorations().map(decoration -> decoration.materials().get(key))
                .filter(Objects::nonNull).toList();
    }

    private Stream<Decoration> decorations() {
        return responses.values().stream().map(Response::decoration).filter(Objects::nonNull);
    }

    private static IntegrationResourceKey key(ItemStack stack) {
        IntegrationResourceKey fluid = FluidTokenItem.resource(stack);
        return fluid == null ? IntegrationResourceKey.item(stack) : fluid;
    }
}
