package com.huanghuang.rsintegration.crafting.service;

import com.google.gson.JsonElement;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import java.util.function.Predicate;

/** 服务器线程上的预览分片。完成估算和恢复组装分两次准入，恢复前再次校验请求和绑定。 */
record PreviewWork(ServerPlayer player, ResourceLocation recipeId, long generation,
                   PlanningSnapshot snapshot, CraftPlanResultDispatcher.Sink sink) {

    record CompletedPurePreview(CraftPlanGraph graph, ItemStack output, List<RootDemandKey> roots,
                                Map<Integer, ParallelPlan> parallelPlans) {
        boolean matches(ItemStack target, List<ScaledIngredientSpec> demands) {
            return ItemStack.matches(output, target) && roots.equals(rootDemandKeys(demands));
        }
    }

    void estimate(CraftPlanGraph graph, ItemStack output, List<ScaledIngredientSpec> demands,
                  Map<Item, Long> available, ResourceKey<Level> dimension, @Nullable BlockPos pos,
                  Consumer<CompletedPurePreview> resume) {
        var level = player.serverLevel();
        var estimate = new ParallelPlanEstimator.Request(player, available).start(graph);
        var roots = rootDemandKeys(demands);
        schedule(() -> player.serverLevel() == level && snapshot.bindingFingerprint().equals(
                        PlanningStateValidator.bindingFingerprint(player, dimension, pos)),
                estimate::advance,
                () -> resume.accept(new CompletedPurePreview(graph, output, roots, estimate.result())));
    }

    private record RootDemandKey(Class<?> predicateType, Object predicate, long count,
                                InputConsumption consumption) {}

    private static List<RootDemandKey> rootDemandKeys(List<ScaledIngredientSpec> roots) {
        return roots.stream().filter(root -> root != null && !root.isEmpty())
                .map(root -> {
                    Object predicate;
                    try {
                        JsonElement serialized = root.ingredient().toJson();
                        predicate = serialized.deepCopy();
                    } catch (RuntimeException | LinkageError unsupported) {
                        // 无法序列化的原生谓词只认同一实例，不能当作相同的材料集合。
                        predicate = root.ingredient();
                    }
                    return new RootDemandKey(root.ingredient().getClass(), predicate, root.count(), root.consumption());
                })
                .toList();
    }

    static boolean isSnapshotActive(
            ServerPlayer player, PlanningSnapshot snapshot, long previewGeneration) {
        return isRequestIdentityActive(player, snapshot, previewGeneration)
                && isPatternSnapshotActive(player, snapshot);
    }

    static boolean isRequestIdentityActive(
            ServerPlayer player, PlanningSnapshot snapshot, long previewGeneration) {
        return !player.hasDisconnected() && !player.isRemoved()
                && snapshot.playerId().equals(player.getUUID())
                && snapshot.requestGeneration() == previewGeneration
                && CraftPlanningRuntime.planRequests().isCurrent(
                        player.getUUID(), previewGeneration)
                && CraftPlanningRevision.isCurrent(snapshot.recipeRevision());
    }

    private static boolean isPatternSnapshotActive(ServerPlayer player, PlanningSnapshot snapshot) {
        var stamp = snapshot.patternStamp();
        if (!stamp.enabled()) return !PatternRequest.enabled();
        var endpoint = stamp.reference() == null ? null
                : CraftStorageEndpoints.resolve(stamp.reference(), player).orElse(null);
        return PlanningStateValidator.patternStateCurrent(player, snapshot, endpoint);
    }

    void schedule(BooleanSupplier sameContext, LongPredicate advance, Runnable completed) {
        schedule(sameContext, advance, completed, failure -> false);
    }

    void schedule(BooleanSupplier sameContext, LongPredicate advance, Runnable completed,
                  Predicate<Throwable> handledFailure) {
        var queue = CraftPlanningRuntime.typedPreviewRequests();
        class SliceTask implements Runnable {
            private boolean ready;

            void enqueue() {
                Runnable busy = () -> sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.PLANNER_BUSY));
                var offered = queue.offer(new TypedPreviewAdmissionQueue.Request(
                        player.getUUID(), generation, System.nanoTime(), this, busy, failure -> {
                    if (handledFailure.test(failure)) return;
                    RsiCore.LOGGER.error("[RSI-plan] 预览分片失败：recipe={}", recipeId, failure);
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.INTERNAL_ERROR));
                }));
                if (offered == TypedPreviewAdmissionQueue.OfferResult.FULL) busy.run();
            }

            @Override
            public void run() {
                if (!isSnapshotActive(player, snapshot, generation) || !sameContext.getAsBoolean()) {
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
                    return;
                }
                try (var ignored = snapshot.preferences().materialSources().enter()) {
                    if (!ready) {
                        long budget = queue.remainingTickNanos();
                        if (budget > 0L) ready = advance.test(budget);
                        enqueue();
                        return;
                    }
                    completed.run();
                }
            }
        }
        new SliceTask().enqueue();
    }
}
