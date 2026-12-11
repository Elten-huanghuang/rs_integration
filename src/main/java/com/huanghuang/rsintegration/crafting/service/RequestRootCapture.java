package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.CaptureBudget;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.RecipeDependencyCapture;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** 终端前缀和动态目标共享同一份依赖采集与绑定过滤。 */
public final class RequestRootCapture {
    private record Root(ImmutableRecipeGraph catalog, RecipeNode node, List<RecipeNode> variants,
                        @Nullable Function<ResourceLocation, List<RecipeNode>> stockLookup) {}

    private final ServerPlayer player;
    private final Recipe<?> recipe;
    private final boolean preview;
    private final boolean terminal;
    private final CaptureBudget budget;
    @Nullable private final Root root;
    private RecipeDependencyCapture dependencies;
    private PreviewBindingCapture bindings;
    private BindingAwareGraph result;

    private RequestRootCapture(ServerPlayer player, Recipe<?> recipe, DynamicTargetRecipeProvider.Target target,
            String modType, List<ScaledIngredientSpec> specs, @Nullable List<IngredientRef> frozenInputs,
            Map<StackKey, Long> available, boolean preview, boolean terminal, CaptureBudget budget) {
        this.player = player;
        this.recipe = recipe;
        this.preview = preview;
        this.terminal = terminal;
        this.budget = budget;
        this.root = prepareRoot(target, modType, specs, frozenInputs, available);
        if (root == null) result = new BindingAwareGraph(new ImmutableRecipeGraph(Map.of()), Set.of(), true);
    }

    public static RequestRootCapture dynamic(ServerPlayer player, Recipe<?> recipe, DynamicTargetRecipeProvider.Target target,
            String modType, List<ScaledIngredientSpec> specs, Map<StackKey, Long> available, boolean preview) {
        return new RequestRootCapture(player, recipe, target, modType, specs, null, available, preview, false,
                new CaptureBudget());
    }

    public static RequestRootCapture terminal(ServerPlayer player, Recipe<?> recipe, ModType type,
            List<ScaledIngredientSpec> specs, int operations, @Nullable FrozenTerminalPlan terminal,
            Map<StackKey, Long> available, boolean preview) {
        var budget = new CaptureBudget();
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        var ports = terminal != null ? terminal.roots() : handler == null ? null
                : handler.freezeTerminalInputs(recipe, specs, operations);
        // 设备负责磨损，前缀预留已经按容量计算的工具实物。
        var frozenSpecs = specs.stream().map(spec -> spec.role() == DemandRole.DURABILITY
                ? new ScaledIngredientSpec(spec.ingredient(), spec.count(), InputConsumption.consumed())
                : spec).toList();
        var target = new DynamicTargetRecipeProvider.Target(new ItemStack(Items.BARRIER), List.of(), List.of());
        return new RequestRootCapture(player, recipe, target, type.id(), frozenSpecs, ports, available, preview,
                true, budget);
    }

    private Root prepareRoot(DynamicTargetRecipeProvider.Target target, String modType,
            List<ScaledIngredientSpec> specs, @Nullable List<IngredientRef> frozenInputs, Map<StackKey, Long> available) {
        var graph = ImmutableRecipeGraphProjector.capture(player.serverLevel());
        List<IngredientRef> inputs = frozenInputs;
        if (inputs == null) {
            inputs = new ArrayList<>();
            for (var spec : specs) {
                budget.checkpoint();
                if (spec.isEmpty()) continue;
                var input = spec.ingredient() instanceof IngredientMatcher.AuthoritativePredicate ? null
                        : ImmutableRecipeGraphProjector.projectIngredient(spec);
                if (input == null && !IngredientMatcher.hasCompleteItemList(spec.ingredient())) {
                    input = ImmutableRecipeGraphProjector.freezeRequestIngredient(spec, available.keySet(),
                            List.of(), graph, budget::checkpoint);
                    if (input == null && (spec.role() == DemandRole.CONSUMED || spec.role() == DemandRole.CATALYST)) {
                        throw new UnresolvedPredicate(inputs.size() + 1, spec.ingredient().getClass().getSimpleName());
                    }
                }
                if (input == null) return null;
                inputs.add(input);
            }
        }
        ItemStack output = target.output();
        var node = new RecipeNode(recipe.getId(), ImmutableRecipeGraphProjector.material(output, true),
                output.getCount(), inputs, modType, recipe.getId()).withBoundExecutionOutput();
        boolean automatic = RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
        var variants = automatic && (preview || CraftExecutionPolicy.allowsMachineDependencies())
                ? target.candidates() : List.<RecipeNode>of();
        return new Root(automatic ? graph : new ImmutableRecipeGraph(Map.of()), node, variants,
                CraftPlanningGraphSupport.stockDependencyLookup(player, available, budget, preview));
    }

    public BindingAwareGraph completeSynchronously() {
        if (result != null) return result;
        var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(
                root.catalog(), root.node(), root.variants(), budget, root.stockLookup());
        startBindings(graph);
        advanceBindings(() -> true);
        return result();
    }

    public void startSliced() {
        if (root == null) return;
        dependencies = ImmutableRecipeGraphProjector.startDynamicTargetCapture(
                root.catalog(), root.node(), root.variants(), budget, root.stockLookup());
    }

    public boolean advance(BooleanSupplier hasBudget) {
        if (result != null) return true;
        if (bindings == null) {
            if (!dependencies.advance(hasBudget)) return false;
            startBindings(dependencies.result());
            dependencies = null;
        }
        return advanceBindings(hasBudget);
    }

    public BindingAwareGraph result() {
        if (result == null) throw new IllegalStateException("请求根尚未采集完成");
        return result;
    }

    private void startBindings(ImmutableRecipeGraph graph) {
        bindings = CraftPlanningGraphSupport.bindingCapture(player, graph, false, recipe.getId(), preview);
    }

    private boolean advanceBindings(BooleanSupplier hasBudget) {
        if (!bindings.advance(() -> {
            budget.checkpointTraversal();
            return hasBudget.getAsBoolean();
        }, budget)) return false;
        var filtered = bindings.result();
        var captured = terminal ? terminalPrefix(filtered) : filtered;
        budget.checkpointTraversal();
        result = captured;
        return true;
    }

    private BindingAwareGraph terminalPrefix(BindingAwareGraph filtered) {
        var graph = filtered.graph();
        if (!graph.recipesById().containsKey(recipe.getId())) return filtered;
        // 保留请求根的输入。只有屏障占位所在的输出桶需要剔除根。
        var candidates = new HashMap<>(graph.recipesByOutput());
        var marker = root.node().output();
        var keep = candidates.getOrDefault(marker, List.of()).stream()
                .filter(node -> !node.recipeId().equals(recipe.getId())).toList();
        if (keep.isEmpty()) candidates.remove(marker);
        else candidates.put(marker, keep);
        Map<MaterialRef, List<RecipeNode>> outputs = RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()
                ? candidates : Map.of();
        var prefix = new ImmutableRecipeGraph(outputs, graph.recipesById(), true);
        return filtered.withGraph(prefix, filtered.hasUnfrozenInputs());
    }

    public static final class UnresolvedPredicate extends IllegalArgumentException {
        public final int slot;
        public final String materialType;

        public UnresolvedPredicate(int slot, String materialType) {
            super("材料槽 " + slot + " 的谓词无已验证候选：" + materialType);
            this.slot = slot;
            this.materialType = materialType;
        }
    }
}
