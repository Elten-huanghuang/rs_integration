package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftingPlanningLimitException;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternLegacyGate;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

/** 材料准备图的裁剪、可执行判断和摘要。 */
public final class CraftPreparationPlans {
    private CraftPreparationPlans() {}

    public record Request(long previewRequestId, int timeout) {}

    /** 完整前缀缺料时沿用本次冻结的输入条件，重新读取库存后只制作可独立完成的部分。 */
    static void retryMissing(ServerPlayer player, Recipe<?> recipe, List<ScaledIngredientSpec> specs,
            CraftStorageEndpoint endpoint, MachineSelectionMode mode, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, Map<String, ItemStack> locks, Request request, PlanningSnapshot snapshot) {
        if (player.hasDisconnected() || player.isRemoved()) return;
        var root = snapshot.recipeGraph().recipesById().get(recipe.getId());
        var anchor = snapshot.bindingAnchor();
        if (root == null || anchor == null || !PlanningStateValidator.revalidateGraphForExecution(
                player, snapshot, null, anchor.dimension(), anchor.position(), endpoint.session().reference())) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
            return;
        }
        try (var sources = snapshot.preferences().materialSources().enter()) {
            prepare(player, recipe, specs, snapshot.forcedRecipes(), endpoint, mode, dimension, position,
                    locks, snapshot.preferences(), request, root.inputs());
        }
    }

    static void prepare(ServerPlayer player, Recipe<?> recipe, List<ScaledIngredientSpec> specs,
                        @Nullable Map<ResourceLocation, ResourceLocation> forced, CraftStorageEndpoint endpoint,
                        MachineSelectionMode machineMode, @Nullable ResourceLocation dimension,
                        @Nullable BlockPos position, Map<String, ItemStack> locks,
                        PlanningPreferences preferences, Request request, @Nullable List<IngredientRef> frozenPorts) {
        if (PatternLegacyGate.capture(player, endpoint) == null) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.native_pattern_unsupported");
            return;
        }
        var id = recipe.getId();
        var supply = RevalidationStock.readForPlanning(player, endpoint, preferences, id,
                RSICraftingMaterialSources.Phase.REVALIDATE);
        var stock = supply.physical();
        if (!stock.snapshotSuccessful()) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.material_stock_unavailable");
            return;
        }
        var quote = supply.quote();
        try {
            var narrowed = MaterialLocks.narrowScaledSpecs(id, specs, locks).stream()
                    .filter(input -> !input.isEmpty()).toList();
            var handler = ModRecipeHandlers.claimFor(recipe).winner();
            var bindings = handler == null ? Map.<Integer, MachineSlotBinding>of() : handler.machineSlotBindings(recipe);
            List<IngredientRef> ports = frozenPorts;
            if (ports == null && !bindings.isEmpty()) {
                ports = new ArrayList<>();
                for (var spec : narrowed) {
                    var projected = ImmutableRecipeGraphProjector.projectIngredient(spec);
                    ports.add(projected == null ? null : projected.withSlotBinding(bindings.get(ports.size())));
                }
            }
            var plan = FrozenMaterialPlanning.plan(narrowed, stock.counts(), player.serverLevel(), player,
                    request.timeout(), forced, locks, preferences, quote, id, ports);
            var graph = pruneValidatedPlan(plan.graph());
            var stillMissing = summarizePreparationMissing(plan.graph());
            if (plan.diagnostic() != null && !plan.diagnostic().missing().isEmpty()) {
                stillMissing = CraftFailureMessages.pureMissingSummary(plan.diagnostic().missing());
            }
            if (stillMissing == null) stillMissing = Component.literal("-");
            if (!isExecutable(graph)) {
                CraftChatNotifier.sendError(player, "rsi.generic.preparation.none", id, stillMissing);
                return;
            }
            var products = summarizePreparedOutputs(graph);
            CraftExecutionService.launchPreparation(player, graph, id, endpoint, dimension, position, machineMode,
                    products == null ? Component.translatable("rsi.plan.unknown_item") : products,
                    stillMissing, locks, forced, quote, request.previewRequestId());
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
        } catch (CraftingPlanningLimitException | DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
        } catch (CraftingPlanningTimeoutException timeoutFailure) {
            CraftChatNotifier.sendError(player, "rsi.generic.preparation.failed", id);
        } catch (CancellationException stale) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
        } catch (IllegalArgumentException unsupported) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
        }
    }

    public static boolean isExecutable(CraftPlanGraph graph) {
        return graph != null && !graph.nodes().isEmpty()
                && graph.unresolvedDemands().isEmpty();
    }

    /** 冻结规划器已验证节点、端口和顺序；只有根缺料时，不需要过滤任何图边。 */
    @Nullable
    static CraftPlanGraph pruneValidatedPlan(CraftPlanGraph graph) {
        if (!graph.unresolvedDemands().isEmpty()) return pruneBlocked(graph);
        if (graph.nodes().isEmpty()) return null;
        return withPreparedRoots(graph, graph.nodes(), graph.allocations(), graph.topologicalOrder());
    }

    @Nullable
    public static CraftPlanGraph pruneBlocked(CraftPlanGraph graph) {
        if (graph == null || graph.nodes().isEmpty()) return null;

        Set<NodeId> blocked = graph.unresolvedDemands().stream()
                .map(unresolved -> unresolved.consumer().nodeId())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        boolean changed;
        do {
            changed = false;
            for (var node : graph.nodes()) {
                var run = node.physicalRun();
                if (run != null && blocked.contains(run.previous()) && blocked.add(node.id())) changed = true;
            }
            for (var allocation : graph.allocations()) {
                if (!(allocation.source() instanceof MaterialSource.ProducerOutput producer)) {
                    continue;
                }
                if (blocked.contains(producer.outputPort().nodeId())
                        && blocked.add(allocation.consumer().nodeId())) {
                    changed = true;
                }
            }
        } while (changed);

        Set<NodeId> retained = graph.nodes().stream()
                .map(CraftNode::id)
                .filter(nodeId -> !blocked.contains(nodeId))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (retained.isEmpty()) return null;

        List<CraftNode> nodes = graph.nodes().stream()
                .filter(node -> retained.contains(node.id()))
                .toList();
        List<MaterialAllocation> allocations = graph.allocations().stream()
                .filter(allocation -> retained.contains(allocation.consumer().nodeId()))
                .filter(allocation -> !(allocation.source()
                        instanceof MaterialSource.ProducerOutput producer)
                        || retained.contains(producer.outputPort().nodeId()))
                .toList();
        List<NodeId> topologicalOrder = graph.topologicalOrder().stream()
                .filter(retained::contains)
                .toList();

        return withPreparedRoots(graph, nodes, allocations, topologicalOrder);
    }

    @Nullable
    private static CraftPlanGraph withPreparedRoots(CraftPlanGraph graph, List<CraftNode> nodes,
            List<MaterialAllocation> allocations, List<NodeId> topologicalOrder) {
        Map<OutputPortId, Long> internallyConsumed = new HashMap<>();
        for (var allocation : allocations) {
            if (allocation.source() instanceof MaterialSource.ProducerOutput producer) {
                internallyConsumed.merge(producer.outputPort(), allocation.quantity(),
                        SaturatingLongMath::add);
            }
        }
        List<RootDemand> roots = new ArrayList<>();
        for (CraftNode node : nodes) {
            for (var output : node.outputs()) {
                long deliverable = output.quantity()
                        - internallyConsumed.getOrDefault(output.id(), 0L);
                if (deliverable <= 0L) continue;
                ItemStack display = output.material().toStack(1);
                roots.add(new RootDemand(Ingredient.of(display), deliverable, 0, display,
                        List.of(new RootAllocation(
                                new MaterialSource.ProducerOutput(output.id()),
                                output.material(), deliverable))));
            }
        }
        if (roots.isEmpty()) return null;

        CraftPlanGraph pruned = new CraftPlanGraph(graph.version(), nodes, allocations,
                roots, List.of(), topologicalOrder, graph.planningRevision());
        CraftPlanValidator.validate(pruned);
        return pruned;
    }

    @Nullable
    public static Component summarizePreparedOutputs(CraftPlanGraph graph) {
        Map<OutputPortId, Long> consumed = new HashMap<>();
        for (var allocation : graph.allocations()) {
            if (allocation.source() instanceof MaterialSource.ProducerOutput producer) {
                consumed.merge(producer.outputPort(), allocation.quantity(),
                        SaturatingLongMath::add);
            }
        }
        Map<MaterialKey, Long> totals = new LinkedHashMap<>();
        for (CraftNode node : graph.nodes()) {
            for (var output : node.outputs()) {
                long returned = output.quantity() - consumed.getOrDefault(output.id(), 0L);
                if (returned > 0L) {
                    totals.merge(output.material(), returned, SaturatingLongMath::add);
                }
            }
        }
        return formatTotals(totals);
    }

    @Nullable
    public static Component summarizePreparationMissing(CraftPlanGraph graph) {
        Map<MaterialKey, Long> totals = new LinkedHashMap<>();
        for (var unresolved : graph.unresolvedDemands()) {
            ItemStack display = unresolved.displayHint();
            if (!display.isEmpty()) {
                totals.merge(MaterialKey.of(display), (long) unresolved.quantity(),
                        SaturatingLongMath::add);
            }
        }
        for (var root : graph.rootDemands()) {
            if (root.unresolvedQuantity() <= 0) continue;
            ItemStack display = root.displayHint();
            if (!display.isEmpty()) {
                totals.merge(MaterialKey.of(display), root.unresolvedQuantity(),
                        SaturatingLongMath::add);
            }
        }
        return formatTotals(totals);
    }

    @Nullable
    public static Component summarizeUnresolvedInputs(CraftPlanGraph graph) {
        Map<MaterialKey, Long> totals = new LinkedHashMap<>();
        for (var unresolved : graph.unresolvedDemands()) {
            ItemStack display = unresolved.displayHint();
            if (display.isEmpty()) continue;
            totals.merge(MaterialKey.of(display), (long) unresolved.quantity(),
                    SaturatingLongMath::add);
        }
        return formatTotals(totals);
    }

    @Nullable
    private static Component formatTotals(Map<MaterialKey, Long> totals) {
        if (totals.isEmpty()) return null;
        var summary = Component.empty();
        int index = 0;
        for (Map.Entry<MaterialKey, Long> entry : totals.entrySet()) {
            if (index++ > 0) summary.append(Component.literal("、"));
            summary.append(entry.getKey().toStack(1).getHoverName())
                    .append(Component.literal(" x"
                            + CompactQuantityFormat.format(entry.getValue())));
        }
        return summary;
    }
}
