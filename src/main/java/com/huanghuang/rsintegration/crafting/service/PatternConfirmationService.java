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
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
                || batch.incomplete() || batch.entries().isEmpty()
                || batch.entries().size() > PatternGraphBudget.MAX_PATTERN_GROUPS
                || batch.stock().status() != PatternBatchStock.Status.VERIFIED
                || !SAME_NETWORK_ONLY.equals(snapshot.preferences().materialSources())
                || !snapshot.forcedRecipes().isEmpty() || !noRouteChoices(snapshot.preferences())
                || snapshot.extensionPlanning() || !snapshot.extensionStock().isEmpty()
                || snapshot.bindingAnchor() == null
                || !CraftPlanningRevision.isCurrent(snapshot.recipeRevision())
                || !CraftPlanningRuntime.planRequests().isCurrent(player.getUUID(), snapshot.requestGeneration())) {
            return false;
        }
        var leaves = eligibleLeaves(player, certified, snapshot.recipeRevision());
        var initial = batch.initialUse();
        if (leaves.isEmpty() || initial == null || !sameNetworkOnly(initial, batch.stock())
                || leaves.size() != batch.entries().size()
                || !snapshot.patternStamp().equals(initial.stamp())
                || !player.getUUID().equals(snapshot.patternStamp().player())
                || !matchesBatch(leaves, batch)
                || ready.baseItem() != null && !ready.baseItem().isEmpty()) return false;
        var leaf = leaves.get(0);
        if (!leaf.stamp().equals(snapshot.patternStamp())) return false;
        var requested = ready.clickedOutput() == null || ready.clickedOutput().isEmpty()
                ? ready.targetResult() : ready.clickedOutput();
        var requestedTarget = PatternTarget.of(requested);
        var output = PatternTarget.of(ready.targetResult());
        if (requestedTarget == null || output == null
                || !newlyProducedRoot(player, certified, output, ready.targetResult().getCount(), ready.repeatCount())
                || freshEndpoint(player, leaf) == null) return false;
        var proof = new PatternExecutionProof(leaf.stamp(), requestedTarget, requested.getCount(),
                output, ready.targetResult().getCount(), initial, batch.stock().required(), batch.stock().sameNetworkRsi());
        long requestId = CraftPlanningRuntime.planRequests().requestIdForGeneration(
                player.getUUID(), snapshot.requestGeneration());
        if (!PatternPreviewRuntime.fitsConfirmation(ready, certified, proof, snapshot, batch)
                || !CraftPlanningRuntime.planCache().putCertifiedPattern(key, ready, snapshot, certified, proof,
                        requestId, System.nanoTime())) {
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

    static boolean matchesBatch(List<PatternLeaf> leaves, PatternPreviewBatch batch) {
        if (batch.incomplete() || batch.stock().status() != PatternBatchStock.Status.VERIFIED
                || !batch.stock().deficits().isEmpty() || leaves.isEmpty() || leaves.size() != batch.entries().size()
                || leaves.size() > PatternGraphBudget.MAX_PATTERN_GROUPS) return false;
        var entries = new HashMap<PatternTarget, PatternPreviewBatch.Entry>();
        for (var entry : batch.entries()) {
            if (entries.put(entry.target(), entry) != null) return false;
        }
        Map<FrozenKey, Long> required = new HashMap<>(batch.stock().sameNetworkRsi());
        try {
            for (var leaf : leaves) {
                var entry = entries.remove(leaf.target());
                if (entry == null || leaf.amount() != entry.amount() || !matchesNative(leaf, entry.preview())) return false;
                leaf.external().forEach((material, quantity) -> required.merge(material, quantity, Math::addExact));
            }
            return entries.isEmpty() && required.equals(batch.stock().required());
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static List<PatternLeaf> eligibleLeaves(ServerPlayer player, CraftPlanGraph graph, long revision) {
        if (!PatternGraphBudget.supports(graph) || graph.planningRevision() != revision
                || !PatternChainExecution.supportedGraph(graph, player.serverLevel())) return List.of();
        List<PatternLeaf> leaves = new ArrayList<>();
        var targets = new HashSet<PatternTarget>();
        PatternStamp stamp = null;
        try {
            CraftPlanValidator.validate(graph);
            for (var node : graph.nodes()) {
                if (node.patternLeaf() != null) {
                    var leaf = node.patternLeaf();
                    if (leaves.size() >= PatternGraphBudget.MAX_PATTERN_GROUPS || !leaf.certified()
                            || !targets.add(leaf.target()) || stamp != null && !stamp.equals(leaf.stamp())) {
                        return List.of();
                    }
                    stamp = leaf.stamp();
                    leaves.add(leaf);
                    continue;
                }
                var recipe = CraftRecipeResolver.resolve(player.serverLevel(), node.recipeId());
                if (!(recipe instanceof CraftingRecipe crafting)
                        || !"minecraft".equals(node.recipeId().getNamespace())
                        || RecipeStageGate.isRecipeLocked(recipe, player)
                        || !CraftingGridOperations.isCraftingRecipeAvailable(crafting, player)
                        || !StableRecipeBatch.isEligible(player.serverLevel(), ExecutionEquivalence.projectStep(node),
                        null, Map.of())) return List.of();
            }
            return List.copyOf(leaves);
        } catch (RuntimeException | LinkageError invalid) {
            return List.of();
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
        var leaves = eligibleLeaves(player, entry.resolvedGraph(), entry.snapshot().recipeRevision());
        if (leaves.isEmpty() || freshEndpoint(player, leaves.get(0)) == null) {
            CraftChatNotifier.sendError(player, STALE);
            return true;
        }

        // 先通过所有不耗原生计算的检查，再领取同一请求服务中的一个短复验代数。
        PlanRequestService requests = CraftPlanningRuntime.planRequests();
        long generation = requests.begin(playerId, previewId);
        if (generation == 0L) {
            CraftChatNotifier.sendError(player, BUSY);
            return true;
        }
        var reservation = PatternPreviewRuntime.reserveConfirmation(playerId, generation, entry);
        if (reservation == null) {
            requests.complete(playerId, generation);
            CraftChatNotifier.sendError(player, BUSY);
            return true;
        }
        if (!cache.consumeCertifiedPattern(playerId, previewId, entry, System.nanoTime())) {
            reservation.release();
            requests.complete(playerId, generation);
            CraftChatNotifier.sendError(player, STALE);
            return true;
        }
        new ConfirmationWork(player, entry, leaves, requests, generation, previewId, dimension, position,
                reservation, CraftPlanningRuntime.typedPreviewRequests(), System.nanoTime()).enqueue();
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

    /** 每轮排入同一原生 FIFO；取消、截止、重复包和预算释放共用一次性确认代次。 */
    private record ConfirmationWork(ServerPlayer player, PlanCache.Entry entry, List<PatternLeaf> leaves,
                                    PlanRequestService requests, long generation, long previewId,
                                    @Nullable ResourceLocation dimension, @Nullable BlockPos position,
                                    PatternPreviewRuntime.Reservation reservation, TypedPreviewAdmissionQueue queue,
                                    long queuedNanos, List<NativePatternPreview> results) {

        ConfirmationWork(ServerPlayer player, PlanCache.Entry entry, List<PatternLeaf> leaves,
                         PlanRequestService requests, long generation, long previewId,
                         @Nullable ResourceLocation dimension, @Nullable BlockPos position,
                         PatternPreviewRuntime.Reservation reservation, TypedPreviewAdmissionQueue queue,
                         long queuedNanos) {
            this(player, entry, leaves, requests, generation, previewId, dimension, position,
                    reservation, queue, queuedNanos, new ArrayList<>());
        }

        void enqueue() {
            if (!current()) {
                finishFailure(STALE);
                return;
            }
            var offered = queue.offer(new TypedPreviewAdmissionQueue.Request(player.getUUID(), generation, queuedNanos,
                    this::confirmOne, () -> finishFailure(BUSY), failure -> finishFailure(STALE), true,
                    this::discard));
            if (offered == TypedPreviewAdmissionQueue.OfferResult.FULL) finishFailure(BUSY);
        }

        private boolean current() {
            long timeout = Math.max(1, RSIntegrationConfig.serverInt(
                    RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_QUEUE_TIMEOUT_MS)) * 1_000_000L;
            return reservation.active() && CraftPlanningRuntime.planRequests() == requests
                    && requests.isCurrent(player.getUUID(), generation)
                    && System.nanoTime() - queuedNanos <= timeout && PatternExecutionGate.enabled(player)
                    && CraftPlanningRevision.isCurrent(entry.snapshot().recipeRevision())
                    && !player.hasDisconnected() && !player.isRemoved();
        }

        private void discard() {
            finishFailure(STALE);
        }

        private void finishFailure(String key) {
            reservation.release();
            if (requests.complete(player.getUUID(), generation) && !player.hasDisconnected() && !player.isRemoved()) {
                CraftChatNotifier.sendError(player, key);
            }
        }

        private void confirmOne() {
            if (!current()) {
                finishFailure(STALE);
                return;
            }
            var snapshot = entry.snapshot();
            var proof = entry.patternProof();
            var rootRecipe = CraftRecipeResolver.resolve(player.serverLevel(), snapshot.recipeId());
            if (proof == null || rootRecipe == null || RecipeStageGate.isRecipeLocked(rootRecipe, player)
                    || rootRecipe instanceof CraftingRecipe crafting && !CraftingGridOperations.isCraftingRecipeAvailable(crafting, player)
                    || eligibleLeaves(player, entry.resolvedGraph(), snapshot.recipeRevision()).isEmpty()
                    || !newlyProducedRoot(player, entry.resolvedGraph(), proof.output(), proof.outputCount(),
                    entry.plan().repeatCount())) {
                finishFailure(STALE);
                return;
            }
            var leaf = leaves.get(results.size());
            var endpoint = freshEndpoint(player, leaf);
            if (endpoint == null) {
                finishFailure(STALE);
                return;
            }
            boolean submitted = false;
            try (var sourceScope = SAME_NETWORK_ONLY.enter()) {
                var anchor = snapshot.bindingAnchor();
                BlockPos lookup = position == null ? player.blockPosition() : position;
                if (anchor == null || PlanningStateValidator.executionGraphState(player, snapshot, entry.resolvedGraph(),
                        anchor.dimension(), lookup, leaf.stamp().reference()) != PlanningStateValidator.ExecutionState.CURRENT) {
                    finishFailure(STALE);
                    return;
                }
                var request = PatternRequest.open(player, endpoint.session());
                long started = System.nanoTime();
                var fresh = request.preview(leaf.target(), leaf.amount());
                long elapsed = System.nanoTime() - started;
                if (!matchesNative(leaf, fresh) || !current()) {
                    finishFailure(STALE);
                    return;
                }
                if (!reservation.retain(fresh)) {
                    finishFailure(BUSY);
                    return;
                }
                results.add(fresh);
                if (results.size() < leaves.size()) {
                    // 同步原生计算不能抢占；首次超出整 tick 就停止重算其它组，不提前执行任何部分。
                    if (elapsed > 50_000_000L) finishFailure(BUSY);
                    else enqueue();
                    return;
                }
                var checked = PatternBatchStock.verify(proof.initial(), results,
                        request::readStock, types -> MaterialSources.countInventoryForTypes(player, types),
                        request::simulateStock);
                if (!sameNetworkOnly(proof.initial(), checked) || !checked.required().equals(proof.required())
                        || !checked.sameNetworkRsi().equals(proof.sameNetworkRsi()) || !current()) {
                    finishFailure(STALE);
                    return;
                }
                endpoint = freshEndpoint(player, leaf);
                if (endpoint == null) {
                    finishFailure(STALE);
                    return;
                }
                ItemStack output = proof.output().toStack();
                if (output.isEmpty() || !current() || !requests.complete(player.getUUID(), generation)) {
                    finishFailure(STALE);
                    return;
                }
                submitted = true;
                output.setCount(proof.outputCount());
                // 确认不派原生单；原图工作者再次进入同队列并在普通实物已经入账后才创建 native task。
                CraftExecutionService.launchGraph(player, endpoint, entry.resolvedGraph(), snapshot.recipeId(), null,
                        output, OutputDestination.RS_NETWORK, MachineSelectionMode.AUTO, dimension, position,
                        Map.of(), Map.of(), previewId, ignored -> {});
            } catch (RuntimeException | LinkageError failure) {
                if (submitted) CraftChatNotifier.sendError(player, "rsi.progress.reason.internal_error");
                else finishFailure(STALE);
                RsiCore.LOGGER.warn("[RSI-pattern-confirm] Cannot submit certified pattern graph preview={}", previewId, failure);
            } finally {
                // 成功提交已由既有父链接管；其他失败路径亦幂等释放。
                if (submitted) reservation.release();
            }
        }
    }
}
