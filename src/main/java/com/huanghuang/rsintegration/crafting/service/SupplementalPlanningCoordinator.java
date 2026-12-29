package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Phase;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Plan;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternLegacyGate;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.SupplementalPlanningPort;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.AsyncPlanningCoordinator.StalePlanningResultException;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.Feasibility;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;

/** 主线程冻结补料上下文，沿用应用层的有界纯规划队列。 */
public final class SupplementalPlanningCoordinator implements SupplementalPlanningPort {
    public static final SupplementalPlanningCoordinator INSTANCE = new SupplementalPlanningCoordinator();
    private static final ResourceLocation ROOT = ResourceLocation.parse("rs_integration:internal/supplemental_root");
    private static final Runnable NO_WORK = () -> {};

    private SupplementalPlanningCoordinator() {}

    public static void installRuntimePorts() {
        AsyncCraftChain.installSupplementalPlanning(INSTANCE);
    }

    @Override
    public Runnable request(ServerPlayer player, Request request, Consumer<Result> complete) {
        if (!CraftPlanningRevision.isCurrent(request.revision())) return finish(complete, Status.STALE);
        try (var selection = request.sources().enter()) {
            var stamp = PatternLegacyGate.capture(player, request.endpoint());
            if (stamp == null) return finish(complete, Status.UNSUPPORTED);
            var physical = MaterialSources.readAllAvailable(player, request.endpoint(), true);
            if (!physical.snapshotSuccessful()) return finish(complete, Status.RECAPTURE);
            var stock = new LinkedHashMap<>(physical.counts());
            request.surplus().forEach((key, count) -> stock.merge(key, count, SaturatingLongMath::add));
            request.held().forEach((key, count) -> {
                long free = count - request.protectedHeld().getOrDefault(key, 0L);
                if (free > 0) stock.merge(key, free, SaturatingLongMath::add);
            });
            var quote = RegisteredMaterialSources.capture(player, request.endpoint(), request.sources(), Set.of(),
                    Phase.TASK, new Plan(request.recipeId(), request.revision()), request.taskId());
            ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, request.dimension());
            var binding = PlanningStateValidator.bindingFingerprint(player, dimension, request.position());
            var reference = request.endpoint() == null ? null : request.endpoint().session().reference();
            Map<String, ItemStack> locks = new HashMap<>();
            request.materialLocks().forEach((key, item) -> locks.put(key, item.toStack()));
            var graph = freezeGraph(player, request, locks, stock);
            var preferences = new PlanningPreferences(Map.of(), Map.of(), request.excluded(), request.sources());
            var requests = CraftPlanningRuntime.planRequests();
            var playerId = player.getUUID();
            long generation = requests.begin(playerId);
            if (generation == 0L) return finish(complete, Status.RECAPTURE);
            var snapshot = PlanningSnapshotFactory.capture(playerId, generation, ROOT, stock,
                    request.forcedRecipes(), graph, "", binding, Set.of(), false, preferences)
                    .withPatternStamp(stamp).withExtensionStock(quote, !quote.isEmpty());
            requests.submit(snapshot, 1, player.getServer()::execute,
                    RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_MAX_STEPS), done -> {
                        requests.complete(playerId, generation);
                        var plan = done.result();
                        var endpoint = reference == null ? null : CraftStorageEndpoints.resolve(reference, player).orElse(null);
                        if (!PlanningStateValidator.patternStateCurrent(player, done.snapshot(), endpoint)) {
                            finish(complete, Status.STALE);
                            return;
                        }
                        if (!plan.feasible() || plan.hasPendingPatterns()) {
                            finish(complete, plan.feasibility() == Feasibility.UNKNOWN
                                    ? Status.BUDGET : Status.MISSING);
                            return;
                        }
                        try {
                            var patch = PurePlanGraphAdapter.toOutputGraph(plan, stock);
                            complete.accept(new Result(Status.READY, patch, quote,
                                    () -> !player.hasDisconnected() && !player.isRemoved()
                                            && (reference == null || CraftStorageEndpoints.resolve(reference, player).isPresent())
                                            && PlanningStateValidator.patternStateCurrent(player, done.snapshot(),
                                                    reference == null ? null : CraftStorageEndpoints.resolve(reference, player).orElse(null))
                                            && binding.equals(PlanningStateValidator.bindingFingerprint(player,
                                                    dimension, request.position()))
                                            && supportsCurrentMachines(player, patch)));
                        } catch (IllegalArgumentException | ArithmeticException invalid) {
                            finish(complete, Status.UNSUPPORTED);
                        }
                    }, failure -> {
                        requests.complete(playerId, generation);
                        finish(complete, failure instanceof StalePlanningResultException
                                || failure instanceof CancellationException ? Status.STALE
                                : failure instanceof RejectedExecutionException ? Status.RECAPTURE : Status.UNSUPPORTED);
                    });
            return () -> requests.cancel(playerId, generation);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            return finish(complete, Status.BUDGET);
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            return finish(complete, Status.RECAPTURE);
        } catch (IllegalArgumentException | ArithmeticException unsupported) {
            return finish(complete, Status.UNSUPPORTED);
        }
    }

    private static boolean supportsCurrentMachines(ServerPlayer player, CraftPlanGraph patch) {
        for (var node : patch.nodes()) {
            var type = ModType.byId(node.modTypeId());
            if (!CraftExecutionPolicy.requiresBoundMachine(type)) continue;
            var recipe = CraftRecipeResolver.resolve(player.serverLevel(), node.recipeId());
            if (recipe == null || !CraftMachineBindingSupport.isRecipeAvailableForPlanning(player, recipe)
                    || (CraftExecutionPolicy.requiresBoundMachine(recipe, type)
                        && !CraftExecutionPolicy.isSmithingRecipe(recipe)
                        && !CraftMachineBindingSupport.hasBindingForExecutionType(player, recipe, type))) return false;
        }
        return true;
    }

    private static ImmutableRecipeGraph freezeGraph(ServerPlayer player, Request request, Map<String, ItemStack> locks,
                                                    Map<StackKey, Long> stock) {
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        List<IngredientRef> inputs = new ArrayList<>();
        for (var port : request.missing()) {
            var spec = port.spec();
            var predicate = MaterialLocks.narrow(request.recipeId(), spec.ingredient(), locks);
            var demand = ImmutableRecipeGraphProjector.projectMaterialPredicate(predicate);
            if (demand == null) throw new IllegalArgumentException("无法冻结补料需求");
            // 重试需要交给机器的是本轮缺失的实际物品，不把它转换成初始规划的耐久点。
            inputs.add(demand.withCount(spec.count()).withPolicy(true, port.binding()));
        }
        var marker = new MaterialRef(ROOT, "");
        var root = new RecipeNode(ROOT, marker, 1L, inputs);
        var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(
                ImmutableRecipeGraphProjector.capture(player.serverLevel()), root, List.of(), budget,
                CraftPlanningGraphSupport.stockDependencyLookup(player, stock, budget));
        var scoped = CraftPlanningGraphSupport.scopedBindingAwareGraph(player, graph, ROOT, false);
        if (scoped.hasUnfrozenInputs()) throw new IllegalArgumentException("补料含未冻结的机器输入");
        var locked = LockedRecipeProjection.freeze(player, scoped.graph(), ROOT, true, locks);
        var producers = new HashMap<>(locked.recipesByOutput());
        producers.remove(marker);
        return new ImmutableRecipeGraph(producers, locked.recipesById(), locked.coProductsByItem(),
                true, locked.frozenVariants());
    }

    private static Runnable finish(Consumer<Result> complete, Status status) {
        complete.accept(Result.of(status));
        return NO_WORK;
    }
}
