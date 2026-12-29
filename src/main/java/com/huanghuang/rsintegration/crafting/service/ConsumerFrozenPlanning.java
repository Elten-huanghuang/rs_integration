package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternLegacyGate;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 公开检查的请求级冻结、纯搜索和执行图回放；会话与订单仍由运行时管理。 */
public final class ConsumerFrozenPlanning {
    private ConsumerFrozenPlanning() {}

    public static Captured capture(ServerPlayer player, Recipe<?> recipe, ModRecipeHandler handler,
                            List<ScaledIngredientSpec> specs, ItemStack output, int executions,
                            @Nullable DynamicTargetRecipeProvider.Target dynamic, boolean targeted,
                            Map<StackKey, Long> available, @Nullable CraftStorageEndpoint endpoint,
                            @Nullable ResourceLocation dimension, @Nullable BlockPos machinePosition, BlockPos anchor,
                            String networkFingerprint, String bindingFingerprint,
                            Map<ResourceLocation, ResourceLocation> forced, Map<String, ItemStack> locks,
                            PlanningPreferences preferences) {
        var stamp = PatternLegacyGate.capture(player, endpoint);
        if (stamp == null) throw new IllegalArgumentException("native pattern boundary not verified");
        var id = recipe.getId();
        boolean allowDependencies = RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
        var locked = MaterialLocks.narrowScaledSpecs(id, specs, locks);
        var base = ImmutableRecipeGraphProjector.capture(player.serverLevel());
        var indexed = base.recipesById().get(id);
        if (recipe instanceof CraftingRecipe crafting && CraftTerminalSteps.hasUnfrozenTransform(crafting, indexed)) {
            throw new IllegalArgumentException("无法冻结脚本配方变换");
        }
        var inputs = CraftTerminalSteps.prefixInputs(locked, executions, available);
        var machine = CraftTerminalSteps.freezeMachine(player, recipe, dimension, machinePosition,
                executions, inputs, available);
        var ports = machine != null ? machine.roots() : handler.freezeTerminalInputs(recipe, inputs, executions);
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        var lookup = allowDependencies ? CraftPlanningGraphSupport.stockDependencyLookup(player, available, budget) : null;
        BindingAwareGraph binding;
        boolean needsTerminal;
        if (machine == null && !targeted && dynamic == null && (handler.requiresFrozenPlanningRoot(recipe, output)
                || indexed != null && indexed.hasInputTransitions())) {
            if (indexed != null && indexed.hasInputTransitions() && !handler.requiresFrozenPlanningRoot(recipe, output)) {
                var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(
                        allowDependencies ? base : new ImmutableRecipeGraph(Map.of()), indexed, List.of(), budget, lookup);
                binding = CraftPlanningApplicationService.scopedBindingAwareGraph(player, graph, id, false);
            } else {
                binding = RequestRootCapture.captureSlotTarget(player, recipe, locked, executions,
                        false, allowDependencies, locks, output, available);
            }
            needsTerminal = false;
        } else {
            var rootInputs = ports == null ? projectPorts(recipe, handler, inputs) : ports;
            // 入口只描述备料；真实机器由冻结端口或执行前置检查验证。
            var root = new RecipeNode(id, ImmutableRecipeGraphProjector.material(output, true), 1,
                    rootInputs, ModType.GENERIC.id(), id);
            var variants = dynamic == null || !allowDependencies || !CraftExecutionPolicy.allowsMachineDependencies()
                    ? List.<RecipeNode>of() : dynamic.candidates();
            var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(
                    allowDependencies ? base : new ImmutableRecipeGraph(Map.of()), root, variants, budget, lookup);
            binding = CraftPlanningApplicationService.scopedBindingAwareGraph(player, graph, id, false);
            needsTerminal = true;
        }
        if (binding.hasUnfrozenInputs() || !binding.graph().recipesById().containsKey(id)) {
            throw new IllegalArgumentException("配方依赖无法冻结");
        }
        var graph = LockedRecipeProjection.freeze(player, binding.graph(), id, needsTerminal, locks);
        if (needsTerminal) graph = removeTerminalProducer(graph, id);
        var sources = MaterialSourceSelection.fromMask(
                MaterialSourceSelection.current().mask() & preferences.materialSources().mask());
        var quote = RegisteredMaterialSources.capture(player, endpoint, sources, Set.of(),
                RSICraftingMaterialSources.Phase.PLAN, new RSICraftingMaterialSources.Plan(id, 0L), null);
        var snapshot = PlanningSnapshotFactory.capture(player.getUUID(), 0L, id, available, forced, graph,
                networkFingerprint, bindingFingerprint, binding.blockedOutputIds(), false, preferences)
                .withPatternStamp(stamp).withBindingAnchor(dimension == null ? player.serverLevel().dimension()
                        : ResourceKey.create(Registries.DIMENSION, dimension), anchor)
                .withExtensionStock(quote, !quote.isEmpty()).withFrozenTerminal(machine);
        return new Captured(snapshot, needsTerminal, dynamic != null && !targeted, ports != null, inputs);
    }

    private static List<IngredientRef> projectPorts(Recipe<?> recipe, ModRecipeHandler handler,
                                                    List<ScaledIngredientSpec> specs) {
        var result = new ArrayList<IngredientRef>(specs.size());
        var slots = handler.machineSlotBindings(recipe);
        var defaultSlot = CraftExecutionPolicy.usesPhysicalMachineInputSlots(recipe)
                ? MachineSlotBinding.WHOLE_BATCH : null;
        for (var spec : specs) {
            if (spec.isEmpty()) continue;
            var projected = ImmutableRecipeGraphProjector.projectIngredient(spec.role() == DemandRole.DURABILITY
                    ? new ScaledIngredientSpec(spec.ingredient(), spec.count(), InputConsumption.consumed()) : spec);
            if (projected == null) throw new IllegalArgumentException("终端输入无法冻结");
            result.add(projected.withPolicy(projected.recursive(), slots.getOrDefault(result.size(), defaultSlot)));
        }
        return List.copyOf(result);
    }

    private static ImmutableRecipeGraph removeTerminalProducer(ImmutableRecipeGraph graph, ResourceLocation id) {
        var terminal = graph.recipesById().get(id);
        var producers = new HashMap<>(graph.recipesByOutput());
        var retained = producers.getOrDefault(terminal.output(), List.of()).stream()
                .filter(node -> !terminal.equals(node)).toList();
        if (retained.isEmpty()) producers.remove(terminal.output());
        else producers.put(terminal.output(), retained);
        var filtered = graph.withFilteredOutputs(producers);
        return new ImmutableRecipeGraph(producers, graph.recipesById(), filtered.coProductsByItem(),
                true, graph.frozenVariants());
    }

    public static SearchLimits limits(int maxNodes, int maxStates) {
        return new SearchLimits(Math.min(maxNodes, RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_MAX_STEPS)),
                Math.min(maxStates, RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_STATES)),
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_MEMOIZED_FAILURES),
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS));
    }

    public record SearchLimits(int maxNodes, int maxStates, int maxMemo, int timeoutMs) {
        public PureRecipePlanner.Result solve(PlanningSnapshot snapshot, int executions) {
            return PlanningThreadContext.runInBackground(() -> AsyncPurePlanningService.solveFrozenRequest(
                    snapshot, executions, maxNodes, maxStates, maxMemo, timeoutMs));
        }
    }

    public static PlanningStateValidator.ExecutionState revalidate(ServerPlayer player, PlanningSnapshot snapshot,
            CraftPlanGraph graph, ResourceKey<Level> dimension, BlockPos position,
            @Nullable StorageReference reference, boolean playerInventoryOnly) {
        boolean quoted = graph.allocations().stream().anyMatch(allocation -> isExtension(allocation.source()))
                || graph.rootDemands().stream().flatMap(root -> root.allocations().stream())
                .anyMatch(allocation -> isExtension(allocation.source()));
        return PlanningStateValidator.executionGraphState(player, snapshot, graph, dimension, position,
                reference, playerInventoryOnly, quoted ? PlanGraphProjection.from(graph) : null);
    }

    private static boolean isExtension(MaterialSource source) {
        return source instanceof MaterialSource.InitialPool pool && pool.extensionId() != null;
    }

    public record Captured(PlanningSnapshot snapshot, boolean needsTerminal, boolean boundOutput,
                    boolean declaredPorts, List<ScaledIngredientSpec> inputs) {
        public CraftPlanGraph executionGraph(PureRecipePlanner.Result result, ServerPlayer player, Recipe<?> recipe,
                                      ResolutionStep terminal, ItemStack output) {
            if (!needsTerminal || result.materialFlow().outputTarget()) {
                return PurePlanGraphAdapter.toOutputGraph(result, snapshot.searchAvailability());
            }
            var graph = declaredPorts
                    ? PurePlanGraphAdapter.toOutputGraph(result, snapshot.searchAvailability())
                    : PurePlanGraphAdapter.toInputGraph(result, snapshot.searchAvailability(), inputs);
            var machine = snapshot.frozenTerminal();
            if (machine != null) {
                return CraftTerminalSteps.composeFrozenMachine(machine, graph, terminal, output, player.serverLevel(), recipe);
            }
            return boundOutput
                    ? CraftTerminalSteps.composeBoundTerminal(graph, terminal, output, recipe)
                    : CraftTerminalSteps.composeEquivalentTerminalGraph(graph, terminal, output, player.serverLevel());
        }
    }
}
