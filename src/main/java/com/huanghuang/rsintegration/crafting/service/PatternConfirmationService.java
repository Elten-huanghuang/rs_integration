package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.graph.PatternGraphBudget;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanRequestService;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.runtime.StableRecipeBatch;
import com.huanghuang.rsintegration.crafting.runtime.PatternChainExecution;
import com.huanghuang.rsintegration.crafting.support.RecipeStageGate;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternExecutionProof;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 已核验原生叶使用显式一次性确认，绝不回落到普通自动合成或部分备料。 */
public final class PatternConfirmationService {
    private static final MaterialSourceSelection SAME_NETWORK_ONLY = PatternChainExecution.NETWORK_ONLY;
    private static final String STALE = "rsi.plan.failure.stale";
    private static final String UNSUPPORTED = "rsi.plan.failure.native_pattern_unsupported";
    private static final String BUSY = "rsi.plan.failure.planner_busy";

    private PatternConfirmationService() {}

    /** 只有真实隔离服务器的完整单叶计划能暂时获得阶段三确认资格。其余继续原只读预览。 */
    static boolean publish(ServerPlayer player, PlanCache.Key key, PlanningSnapshot snapshot,
                           PlanResponse ready, CraftPlanGraph certified, PatternPreviewBatch batch,
                           CraftPlanResultDispatcher.Sink sink) {
        if (!PatternExecutionGate.enabled(player) || !ready.canConfirmExecution()
                || batch.incomplete() || batch.entries().size() != 1
                || batch.stock().status() != PatternBatchStock.Status.VERIFIED
                || !SAME_NETWORK_ONLY.equals(snapshot.preferences().materialSources())
                || !snapshot.forcedRecipes().isEmpty() || !noRouteChoices(snapshot.preferences())
                || snapshot.extensionPlanning() || !snapshot.extensionStock().isEmpty()
                || snapshot.bindingAnchor() == null
                || !CraftPlanningRevision.isCurrent(snapshot.recipeRevision())
                || !CraftPlanningRuntime.planRequests().isCurrent(player.getUUID(), snapshot.requestGeneration())) {
            return false;
        }
        var leaf = eligibleLeaf(player, certified, snapshot.recipeRevision());
        var initial = batch.initialUse();
        var nativeEntry = batch.entries().get(0);
        if (leaf == null || initial == null || !sameNetworkOnly(initial, batch.stock())
                || !leaf.stamp().equals(snapshot.patternStamp()) || !leaf.stamp().equals(initial.stamp())
                || !leaf.stamp().player().equals(player.getUUID())
                || !leaf.target().equals(nativeEntry.target()) || leaf.amount() != nativeEntry.amount()
                || !matchesNative(leaf, nativeEntry.preview())
                || ready.baseItem() != null && !ready.baseItem().isEmpty()) return false;
        var requested = ready.clickedOutput() == null || ready.clickedOutput().isEmpty()
                ? ready.targetResult() : ready.clickedOutput();
        var requestedTarget = PatternTarget.of(requested);
        var output = PatternTarget.of(ready.targetResult());
        if (requestedTarget == null || output == null
                || !newlyProducedRoot(player, certified, output, ready.targetResult().getCount(), ready.repeatCount())
                || freshEndpoint(player, leaf) == null) return false;
        var proof = new PatternExecutionProof(leaf.stamp(), requestedTarget, requested.getCount(),
                output, ready.targetResult().getCount(), initial, batch.stock().required(), batch.stock().sameNetworkRsi());
        if (!CraftPlanningRuntime.planCache().putCertifiedPattern(key, ready, snapshot, certified, proof, System.nanoTime())) {
            return false;
        }
        sink.success(ready, snapshot);
        return true;
    }

    private static boolean noRouteChoices(PlanningPreferences preferences) {
        return preferences.recipeChoices().isEmpty() && preferences.ingredientChoices().isEmpty()
                && preferences.excludedRecipes().isEmpty();
    }

    static boolean sameNetworkOnly(PatternInitialUse initial, PatternBatchStock.Check check) {
        if (initial.detail() != PatternInitialUse.Detail.NONE || !SAME_NETWORK_ONLY.equals(initial.sources())
                || check.status() != PatternBatchStock.Status.VERIFIED
                || check.sameNetworkRsi().size() != initial.lines().size()) return false;
        // 原生空标签别名不能冒充普通账本的实际物品键。当前阶段仅接收唯一精确同网份额。
        for (var entry : initial.lines().entrySet()) {
            if (!Objects.equals(check.sameNetworkRsi().get(entry.getKey()), entry.getValue().amount())) return false;
        }
        return true;
    }

    static boolean matchesNative(PatternLeaf leaf, NativePatternPreview current) {
        return leaf.certified() && current != null && current.status() == NativePatternPreview.Status.OK
                && current.externalVerified() && leaf.planFingerprint().equals(current.planFingerprint())
                && leaf.external().equals(current.external());
    }

    @Nullable
    private static PatternLeaf eligibleLeaf(ServerPlayer player, CraftPlanGraph graph, long revision) {
        if (!PatternGraphBudget.supports(graph) || graph.planningRevision() != revision
                || !PatternChainExecution.supportedGraph(graph, player.serverLevel())) return null;
        PatternLeaf leaf = null;
        try {
            CraftPlanValidator.validate(graph);
            for (var node : graph.nodes()) {
                if (node.patternLeaf() != null) {
                    leaf = node.patternLeaf();
                    continue;
                }
                var recipe = CraftRecipeResolver.resolve(player.serverLevel(), node.recipeId());
                if (!(recipe instanceof CraftingRecipe crafting)
                        || !"minecraft".equals(node.recipeId().getNamespace())
                        || RecipeStageGate.isRecipeLocked(recipe, player)
                        || !CraftingGridOperations.isCraftingRecipeAvailable(crafting, player)
                        || !StableRecipeBatch.isEligible(player.serverLevel(), ExecutionEquivalence.projectStep(node),
                        null, Map.of())) return null;
            }
            return leaf;
        } catch (RuntimeException | LinkageError invalid) {
            return null;
        }
    }

    /** 根是明确的新做目标：不能把初始库存或普通备料图冒充已认证成品。 */
    private static boolean newlyProducedRoot(ServerPlayer player, CraftPlanGraph graph, PatternTarget required,
                                             int unitCount, int repeat) {
        if (unitCount <= 0 || repeat <= 0) return false;
        try {
            long expected = Math.multiplyExact((long) unitCount, repeat);
            long total = 0;
            var nodes = graph.nodesById();
            for (var root : graph.rootDemands()) {
                long produced = 0;
                for (var allocation : root.allocations()) {
                    if (!(allocation.source() instanceof MaterialSource.ProducerOutput source)) return false;
                    var node = nodes.get(source.outputPort().nodeId());
                    if (node == null) return false;
                    PatternTarget actual;
                    if (node.patternLeaf() != null) {
                        actual = node.patternLeaf().target();
                    } else {
                        var recipe = CraftRecipeResolver.resolve(player.serverLevel(), node.recipeId());
                        if (recipe == null) return false;
                        actual = PatternTarget.of(recipe.getResultItem(player.serverLevel().registryAccess()));
                    }
                    if (!required.equals(actual)) return false;
                    produced = Math.addExact(produced, allocation.quantity());
                }
                if (produced != root.quantity() || root.unresolvedQuantity() != 0L) return false;
                total = Math.addExact(total, produced);
            }
            return total == expected;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    @Nullable
    private static CraftStorageEndpoint freshEndpoint(ServerPlayer player, PatternLeaf leaf) {
        if (!PatternExecutionGate.enabled(player) || player.hasDisconnected() || player.isRemoved()) return null;
        try {
            var endpoint = CraftStorageEndpoints.resolve(leaf.stamp().reference(), player).orElse(null);
            if (endpoint == null || !endpoint.session().reference().equals(leaf.stamp().reference())
                    || !endpoint.session().hasPermission(player, StoragePermission.VIEW)
                    || !endpoint.session().hasPermission(player, StoragePermission.EXTRACT)
                    || !endpoint.session().hasPermission(player, StoragePermission.INSERT)) return null;
            return PatternRequest.isCurrent(player, endpoint.session(), leaf.stamp()) ? endpoint : null;
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** 由旧确认入口在普通配方解析前调用。只读标记、过期证据和重复包一律由这里结束。 */
    public static boolean tryHandle(ServerPlayer player, ResourceLocation recipeId, Map<String, String> forced,
                                    @Nullable ResourceLocation dimension, @Nullable BlockPos position,
                                    int repeat, boolean infer, @Nullable ItemStack base, @Nullable ItemStack requested,
                                    OutputDestination destination, MachineSelectionMode machines,
                                    @Nullable StorageReference storage, Map<String, ItemStack> locks,
                                    boolean partial, PlanningPreferences preferences, long previewId) {
        if (previewId <= 0) return false;
        var cache = CraftPlanningRuntime.planCache();
        var playerId = player.getUUID();
        if (!cache.isPatternReadOnlyRequest(playerId, previewId)) return false;
        if (partial || !PatternExecutionGate.enabled(player)) {
            CraftChatNotifier.sendError(player, UNSUPPORTED);
            return true;
        }
        var entry = cache.peekCertifiedPattern(playerId, previewId, System.nanoTime());
        if (entry == null || !matchesConfirmation(entry, player, recipeId, forced, dimension, position,
                repeat, infer, base, requested, destination, machines, storage, locks, preferences)) {
            CraftChatNotifier.sendError(player, STALE);
            return true;
        }
        var leaf = eligibleLeaf(player, entry.resolvedGraph(), entry.snapshot().recipeRevision());
        if (leaf == null || freshEndpoint(player, leaf) == null) {
            CraftChatNotifier.sendError(player, STALE);
            return true;
        }

        // 先通过所有不耗原生计算的检查，再领取同一请求服务中的一个短复验代数。
        PlanRequestService requests = CraftPlanningRuntime.planRequests();
        long generation = requests.begin(playerId);
        if (generation == 0L) {
            CraftChatNotifier.sendError(player, BUSY);
            return true;
        }
        if (!cache.consumeCertifiedPattern(playerId, previewId, entry, System.nanoTime())) {
            requests.complete(playerId, generation);
            CraftChatNotifier.sendError(player, STALE);
            return true;
        }
        long queuedNanos = System.nanoTime();
        var queue = CraftPlanningRuntime.typedPreviewRequests();
        var offered = queue.offer(new TypedPreviewAdmissionQueue.Request(playerId, generation, queuedNanos,
                () -> confirmOnAdmission(player, entry, leaf, requests, generation, previewId,
                        dimension, position, queuedNanos),
                () -> finishFailure(player, requests, generation, BUSY),
                failure -> finishFailure(player, requests, generation, STALE), true,
                () -> requests.complete(playerId, generation)));
        if (offered == TypedPreviewAdmissionQueue.OfferResult.FULL) finishFailure(player, requests, generation, BUSY);
        return true;
    }

    static boolean matchesConfirmation(PlanCache.Entry entry, ServerPlayer player, ResourceLocation recipeId,
                                       Map<String, String> forced, @Nullable ResourceLocation dimension,
                                       @Nullable BlockPos position, int repeat, boolean infer, @Nullable ItemStack base,
                                       @Nullable ItemStack requested, OutputDestination destination,
                                       MachineSelectionMode machines, @Nullable StorageReference storage,
                                       Map<String, ItemStack> locks, PlanningPreferences preferences) {
        var proof = entry.patternProof();
        var snapshot = entry.snapshot();
        var anchor = snapshot.bindingAnchor();
        if (proof == null || requested == null || requested.isEmpty() || infer
                || base != null && !base.isEmpty() || !forced.isEmpty() || !locks.isEmpty()
                || destination != OutputDestination.RS_NETWORK || machines != MachineSelectionMode.AUTO
                || !recipeId.equals(snapshot.recipeId()) || repeat != entry.plan().repeatCount()
                || !proof.stamp().player().equals(player.getUUID()) || !proof.stamp().equals(snapshot.patternStamp())
                || !proof.stamp().reference().equals(storage) || !snapshot.preferences().equals(preferences)
                || anchor == null || !Objects.equals(anchor.position(), position)
                || proof.requestedCount() != requested.getCount()
                || !proof.requestedTarget().equals(PatternTarget.of(requested))) return false;
        var dim = dimension == null ? player.serverLevel().dimension() : ResourceKey.create(Registries.DIMENSION, dimension);
        return anchor.dimension().equals(dim);
    }

    private static boolean current(ServerPlayer player, PlanCache.Entry entry, PlanRequestService requests,
                                   long generation, long queuedNanos) {
        long timeout = Math.max(1, RSIntegrationConfig.serverInt(
                RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_QUEUE_TIMEOUT_MS)) * 1_000_000L;
        return CraftPlanningRuntime.planRequests() == requests && requests.isCurrent(player.getUUID(), generation)
                && System.nanoTime() - queuedNanos <= timeout && PatternExecutionGate.enabled(player)
                && CraftPlanningRevision.isCurrent(entry.snapshot().recipeRevision())
                && !player.hasDisconnected() && !player.isRemoved();
    }

    private static void finishFailure(ServerPlayer player, PlanRequestService requests, long generation, String key) {
        if (requests.complete(player.getUUID(), generation) && !player.hasDisconnected() && !player.isRemoved()) {
            CraftChatNotifier.sendError(player, key);
        }
    }

    private static void confirmOnAdmission(ServerPlayer player, PlanCache.Entry entry, PatternLeaf leaf,
                                           PlanRequestService requests, long generation, long previewId,
                                           @Nullable ResourceLocation dimension, @Nullable BlockPos position,
                                           long queuedNanos) {
        if (!current(player, entry, requests, generation, queuedNanos)) {
            finishFailure(player, requests, generation, STALE);
            return;
        }
        var snapshot = entry.snapshot();
        var proof = entry.patternProof();
        var rootRecipe = CraftRecipeResolver.resolve(player.serverLevel(), snapshot.recipeId());
        if (proof == null || rootRecipe == null || RecipeStageGate.isRecipeLocked(rootRecipe, player)
                || rootRecipe instanceof CraftingRecipe crafting && !CraftingGridOperations.isCraftingRecipeAvailable(crafting, player)
                || eligibleLeaf(player, entry.resolvedGraph(), snapshot.recipeRevision()) == null
                || !newlyProducedRoot(player, entry.resolvedGraph(), proof.output(), proof.outputCount(),
                entry.plan().repeatCount())) {
            finishFailure(player, requests, generation, STALE);
            return;
        }
        var endpoint = freshEndpoint(player, leaf);
        if (endpoint == null) {
            finishFailure(player, requests, generation, STALE);
            return;
        }
        boolean submitted = false;
        try (var sourceScope = SAME_NETWORK_ONLY.enter()) {
            var anchor = snapshot.bindingAnchor();
            BlockPos lookup = position == null ? player.blockPosition() : position;
            if (anchor == null || PlanningStateValidator.executionGraphState(player, snapshot, entry.resolvedGraph(),
                    anchor.dimension(), lookup, leaf.stamp().reference()) != PlanningStateValidator.ExecutionState.CURRENT) {
                finishFailure(player, requests, generation, STALE);
                return;
            }
            // 确认时重新计算同一精确原生需求，不使用预览 task，更不会提前 start。
            var request = PatternRequest.open(player, endpoint.session());
            long started = System.nanoTime();
            var fresh = request.preview(leaf.target(), leaf.amount());
            long elapsed = System.nanoTime() - started;
            if (elapsed > 50_000_000L) {
                RsiCore.LOGGER.warn("[RSI-pattern-confirm] native revalidation exceeded server tick preview={} elapsedMs={}",
                        previewId, elapsed / 1_000_000L);
            }
            if (!matchesNative(leaf, fresh) || !current(player, entry, requests, generation, queuedNanos)) {
                finishFailure(player, requests, generation, STALE);
                return;
            }
            var checked = PatternBatchStock.verify(proof.initial(), List.of(fresh),
                    request::readStock, types -> MaterialSources.countInventoryForTypes(player, types),
                    request::simulateStock);
            if (!sameNetworkOnly(proof.initial(), checked) || !checked.required().equals(proof.required())
                    || !checked.sameNetworkRsi().equals(proof.sameNetworkRsi())
                    || !current(player, entry, requests, generation, queuedNanos)) {
                finishFailure(player, requests, generation, STALE);
                return;
            }
            endpoint = freshEndpoint(player, leaf);
            if (endpoint == null) {
                finishFailure(player, requests, generation, STALE);
                return;
            }
            ItemStack output = proof.output().toStack();
            if (output.isEmpty()) {
                finishFailure(player, requests, generation, STALE);
                return;
            }
            if (!current(player, entry, requests, generation, queuedNanos)
                    || !requests.complete(player.getUUID(), generation)) {
                finishFailure(player, requests, generation, STALE);
                return;
            }
            submitted = true;
            output.setCount(proof.outputCount());
            // 只提交经过核验的同一 typed DAG。真实普通取料、native intent/start 和实物交付交给任务账户。
            CraftExecutionService.launchGraph(player, endpoint, entry.resolvedGraph(), snapshot.recipeId(), null,
                    output, OutputDestination.RS_NETWORK, MachineSelectionMode.AUTO, dimension, position,
                    Map.of(), Map.of(), previewId, ignored -> {});
        } catch (RuntimeException | LinkageError failure) {
            if (submitted) CraftChatNotifier.sendError(player, "rsi.progress.reason.internal_error");
            else finishFailure(player, requests, generation, STALE);
            RsiCore.LOGGER.warn("[RSI-pattern-confirm] Cannot submit certified pattern graph preview={}", previewId, failure);
        }
    }
}
