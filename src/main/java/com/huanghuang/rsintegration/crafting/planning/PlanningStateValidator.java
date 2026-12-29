package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponseDraft;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import com.huanghuang.rsintegration.crafting.graph.InitialMaterialPlan;

/** 在服务端线程校验缓存和后台规划的结果。 */
public final class PlanningStateValidator {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** 旧后台回调不得先使用新代际的缓存捷径。 */
    public static boolean callbackStateCurrent(ServerPlayer player, PlanningSnapshot snapshot,
                                               @Nullable CraftStorageEndpoint endpoint) {
        return CraftPlanningRevision.isCurrent(snapshot.recipeRevision())
                && patternStateCurrent(player, snapshot, endpoint);
    }

    public static boolean patternStateCurrent(ServerPlayer player, PlanningSnapshot snapshot,
                                              @Nullable CraftStorageEndpoint endpoint) {
        if (snapshot.patternStamp().mode() == PatternStamp.Mode.INDETERMINATE) return false;
        if (snapshot.patternStamp().equals(PatternStamp.DISABLED)) {
            return !PatternRequest.enabled();
        }
        return PatternRequest.isCurrent(player, endpoint == null ? null : endpoint.session(),
                snapshot.patternStamp());
    }

    public enum ExecutionState { CURRENT, STALE, STOCK_UNAVAILABLE, QUOTE_CHANGED }

    private PlanningStateValidator() {}

    public static boolean revalidate(ServerPlayer player, PlanningSnapshot snapshot,
                                     ResourceKey<Level> dimension, BlockPos lookupPos,
                                     RequestGenerationGate requests) {
        return revalidate(player, snapshot, dimension, lookupPos, requests, null);
    }

    public static boolean revalidate(ServerPlayer player, PlanningSnapshot snapshot,
                                     ResourceKey<Level> dimension, BlockPos lookupPos,
                                     RequestGenerationGate requests,
                                     @Nullable StorageReference selectedReference) {
        if (player.hasDisconnected() || player.isRemoved()
                || !CraftPlanningRevision.isCurrent(snapshot.recipeRevision())
                || !requests.isCurrent(player.getUUID(), snapshot.requestGeneration())) {
            return false;
        }
        CraftStorageEndpoint currentEndpoint = selectedReference == null
                ? CraftEndpointSelection.resolveEndpointForCraft(player, dimension, lookupPos)
                .orElse(null)
                : null;
        Map<StackKey, Long> currentAvailable;
        if (selectedReference != null) {
            var endpoint = CraftStorageEndpoints
                    .resolve(selectedReference, player);
            if (!patternStateCurrent(player, snapshot, endpoint.orElse(null))) return false;
            currentAvailable = endpoint.isPresent()
                    ? MaterialSources.listAllAvailable(player, endpoint.orElseThrow())
                    : Map.of();
        } else {
            if (!patternStateCurrent(player, snapshot, currentEndpoint)) return false;
            currentAvailable = MaterialSources.listAllAvailable(player, currentEndpoint);
        }
        String fingerprint = selectedReference == null
                ? networkFingerprint(reference(currentEndpoint), currentAvailable)
                : networkFingerprint(selectedReference, currentAvailable);
        return snapshot.networkFingerprint().equals(fingerprint)
                && snapshot.bindingFingerprint().equals(currentBinding(player, snapshot, dimension, lookupPos));
    }

    /** 执行前复核网络、配方、绑定及本计划要用的库存，无关物品变动不影响执行。 */
    public static boolean revalidateForExecution(ServerPlayer player, PlanningSnapshot snapshot,
                                                 @Nullable PlanResponse plan,
                                                 ResourceKey<Level> dimension, BlockPos lookupPos,
                                                 @Nullable StorageReference selectedReference) {
        return revalidateGraphForExecution(player, snapshot, plan == null ? null : plan.graph(),
                dimension, lookupPos, selectedReference);
    }

    /** 后台纯规划与缓存执行共用同一份实际初始供料核验。 */
    public static boolean revalidateGraphForExecution(
            ServerPlayer player, PlanningSnapshot snapshot, @Nullable PlanGraphView graph,
            ResourceKey<Level> dimension, BlockPos lookupPos,
            @Nullable StorageReference selectedReference) {
        return executionState(player, snapshot, graph, dimension, lookupPos, selectedReference) == ExecutionState.CURRENT;
    }

    public static ExecutionState executionState(ServerPlayer player, PlanningSnapshot snapshot,
            @Nullable PlanGraphView graph, ResourceKey<Level> dimension, BlockPos lookupPos,
            @Nullable StorageReference selectedReference) {
        return validateExecution(player, snapshot, dimension, lookupPos, selectedReference,
                endpoint -> graph == null ? ExecutionState.CURRENT
                        : revalidateInitialSupply(player, snapshot, endpoint, graph));
    }

    /** 提交时只拒绝可以确认已失效的计划；正式取料仍由任务账本处理。 */
    public static ExecutionState executionGraphState(ServerPlayer player, PlanningSnapshot snapshot,
            CraftPlanGraph graph, ResourceKey<Level> dimension, BlockPos lookupPos,
            @Nullable StorageReference selectedReference) {
        return executionGraphState(player, snapshot, graph, dimension, lookupPos, selectedReference, false, null);
    }

    public static ExecutionState executionGraphState(ServerPlayer player, PlanningSnapshot snapshot,
            CraftPlanGraph graph, ResourceKey<Level> dimension, BlockPos lookupPos,
            @Nullable StorageReference selectedReference, boolean playerInventoryOnly,
            @Nullable PlanGraphView quotedGraph) {
        return validateExecution(player, snapshot, dimension, lookupPos, selectedReference, playerInventoryOnly, endpoint -> {
            if (!graph.unresolvedDemands().isEmpty()
                    || graph.rootDemands().stream().anyMatch(root -> root.unresolvedQuantity() > 0)) {
                return rejectState(snapshot, true, "unresolved-plan", "resolved", "unresolved");
            }
            if (quotedGraph != null) return revalidateInitialSupply(player, snapshot, endpoint, quotedGraph);
            var shortage = InitialMaterialPlan.describeKnownInitialShortage(
                    player, endpoint, graph, snapshot.preferences().materialSources());
            if (shortage.isEmpty()) return ExecutionState.CURRENT;
            LOGGER.debug("[RSI-PlanValidation] 初始库存不足 recipe={} player={} {}",
                    snapshot.recipeId(), snapshot.playerId(), shortage.get());
            return ExecutionState.STALE;
        });
    }

    private static ExecutionState validateExecution(ServerPlayer player, PlanningSnapshot snapshot,
            ResourceKey<Level> dimension, BlockPos lookupPos, @Nullable StorageReference selectedReference,
            Function<CraftStorageEndpoint, ExecutionState> checkSupply) {
        return validateExecution(player, snapshot, dimension, lookupPos, selectedReference, false, checkSupply);
    }

    private static ExecutionState validateExecution(ServerPlayer player, PlanningSnapshot snapshot,
            ResourceKey<Level> dimension, BlockPos lookupPos, @Nullable StorageReference selectedReference,
            boolean playerInventoryOnly, Function<CraftStorageEndpoint, ExecutionState> checkSupply) {
        if (player.hasDisconnected() || player.isRemoved()) {
            return rejectState(snapshot, true, "player-unavailable", "connected", "unavailable");
        }
        if (!CraftPlanningRevision.isCurrent(snapshot.recipeRevision())) {
            return rejectState(snapshot, true, "recipe-revision-changed",
                    snapshot.recipeRevision(), CraftPlanningRevision.current());
        }
        return revalidateContext(player, snapshot, dimension, lookupPos, selectedReference, true,
                playerInventoryOnly, checkSupply);
    }

    private static ExecutionState revalidateContext(ServerPlayer player, PlanningSnapshot snapshot,
                                                   ResourceKey<Level> dimension, BlockPos lookupPos,
                                                   @Nullable StorageReference selectedReference,
                                                   boolean execution,
                                                   boolean playerInventoryOnly,
                                                   Function<CraftStorageEndpoint, ExecutionState> checkSupply) {
        CraftStorageEndpoint endpoint = selectedReference == null && !playerInventoryOnly
                ? CraftEndpointSelection.resolveEndpointForCraft(player, dimension, lookupPos)
                .orElse(null)
                : null;
        if (selectedReference != null) {
            var resolved = CraftStorageEndpoints.resolve(selectedReference, player);
            if (resolved.isEmpty()) {
                return rejectState(snapshot, execution, "storage-unavailable", selectedReference, "unavailable");
            }
            endpoint = resolved.orElseThrow();
        }
        if (!patternStateCurrent(player, snapshot, endpoint)) {
            return rejectState(snapshot, execution, "pattern-state-changed", snapshot.patternStamp(), "changed");
        }
        String fingerprint = selectedReference == null
                ? networkFingerprint(reference(endpoint), Map.of())
                : networkFingerprint(selectedReference, Map.of());
        if (!networkIdentity(snapshot.networkFingerprint()).equals(networkIdentity(fingerprint))) {
            return rejectState(snapshot, execution, "storage-changed",
                    networkIdentity(snapshot.networkFingerprint()), networkIdentity(fingerprint));
        }
        String currentBinding = currentBinding(player, snapshot, dimension, lookupPos);
        if (!snapshot.bindingFingerprint().equals(currentBinding)) {
            return rejectState(snapshot, execution, "binding-changed", snapshot.bindingFingerprint(), currentBinding);
        }
        return checkSupply.apply(endpoint);
    }

    private static ExecutionState revalidateInitialSupply(ServerPlayer player, PlanningSnapshot snapshot,
            @Nullable CraftStorageEndpoint endpoint, PlanGraphView graph) {
        if (!graph.unresolved().isEmpty()) {
            return rejectState(snapshot, true, "unresolved-plan", 0, graph.unresolved().size());
        }
        var required = requiredInitialSupply(graph);
        Set<Item> types = itemTypes(required);
        var physical = MaterialSources.readAvailableForTypes(
                player, endpoint, types, snapshot.preferences().materialSources());
        var currentAvailable = physical.counts();
        var shares = extensionShares(graph);
        if (shares.isEmpty() && hasRequiredInitialSupply(required, currentAvailable)) return ExecutionState.CURRENT;
        if (!physical.snapshotSuccessful()) return ExecutionState.STOCK_UNAVAILABLE;
        var extension = captureExtensionStock(player, snapshot, endpoint, types,
                RSICraftingMaterialSources.Phase.REVALIDATE);
        if (extension.matchesAllocation(required, currentAvailable, shares)
                && sameQuoteTerms(snapshot, extension, shares)) return ExecutionState.CURRENT;
        if (!shares.isEmpty() || extension.covers(required, currentAvailable)) {
            LOGGER.debug("[RSI-PlanValidation] Material allocation changed for {} ({})", snapshot.recipeId(), snapshot.playerId());
            return ExecutionState.QUOTE_CHANGED;
        }
        for (Map.Entry<StackKey, Long> entry : required.entrySet()) {
            long available = currentAvailable.getOrDefault(entry.getKey(), 0L);
            if (available < entry.getValue()) {
                StackKey material = entry.getKey();
                LOGGER.debug("[RSI-PlanValidation] 初始库存不足 recipe={} player={} material={} nbt={} required={} available={}",
                        snapshot.recipeId(), snapshot.playerId(), BuiltInRegistries.ITEM.getKey(material.item()),
                        material.tag(), entry.getValue(), available);
                return ExecutionState.STALE;
            }
        }
        return ExecutionState.CURRENT;
    }

    private static ExecutionState rejectState(PlanningSnapshot snapshot, boolean execution,
                                        String reason, Object expected, Object actual) {
        // 确认失败必须在普通日志中留下原因；预览轮询仍保持安静。
        if (execution) {
            LOGGER.warn("[RSI-PlanValidation] execution rejected recipe={} player={} reason={} expected={} actual={}",
                    snapshot.recipeId(), snapshot.playerId(), reason, expected, actual);
        }
        return ExecutionState.STALE;
    }

    /**
     * 校验预览的请求、网络和绑定。库存变化由预览刷新策略处理，不作为取消原因；
     * 执行仍通过 revalidateForExecution 严格复验初始供料。
     */
    public static boolean revalidatePreview(ServerPlayer player, PlanningSnapshot snapshot,
                                            PlanResponseDraft draft,
                                            ResourceKey<Level> dimension, BlockPos lookupPos,
                                            RequestGenerationGate requests,
                                            @Nullable StorageReference selectedReference) {
        if (player.hasDisconnected() || player.isRemoved()
                || !CraftPlanningRevision.isCurrent(snapshot.recipeRevision())
                || !requests.isCurrent(player.getUUID(), snapshot.requestGeneration())) {
            return false;
        }
        return revalidateContext(player, snapshot, dimension, lookupPos, selectedReference,
                false, false, endpoint -> ExecutionState.CURRENT) == ExecutionState.CURRENT;
    }

    /** 只读本次计划相关物品的新鲜库存，不复用同 tick 的完整库存缓存。 */
    public static boolean previewInventoryChanged(ServerPlayer player, PlanningSnapshot snapshot,
                                                   PlanResponse plan, ResourceKey<Level> dimension,
                                                   BlockPos lookupPos,
                                                   @Nullable StorageReference selectedReference) {
        Set<Item> types = previewItemTypes(snapshot, plan);
        if (types.isEmpty()) return false;
        CraftStorageEndpoint endpoint = selectedReference == null
                ? CraftEndpointSelection.resolveEndpointForCraft(player, dimension, lookupPos).orElse(null)
                : CraftStorageEndpoints.resolve(selectedReference, player).orElse(null);
        if (selectedReference != null && endpoint == null) return false;
        var stock = MaterialSources.readAvailableForTypes(player, endpoint, types, snapshot.preferences().materialSources());
        if (!stock.snapshotSuccessful()) return false;
        var physical = stock.counts();
        if (plan.success() && plan.graph() != null) {
            var required = requiredInitialSupply(plan.graph());
            var shares = extensionShares(plan.graph());
            if (shares.isEmpty()) return !hasRequiredInitialSupply(required, physical);
            var extension = captureExtensionStock(player, snapshot, endpoint, types, RSICraftingMaterialSources.Phase.PLAN);
            return !extension.matchesAllocation(required, physical, shares)
                    || !sameQuoteTerms(snapshot, extension, shares);
        }
        if (snapshot.capturedExtensionStock() != null) {
            var extension = captureExtensionStock(player, snapshot, endpoint, Set.of(), RSICraftingMaterialSources.Phase.PLAN);
            if (!snapshot.extensionStock().equals(extension)) return true;
        }
        return previewNeedsRefresh(snapshot, plan, physical);
    }

    private static boolean sameQuoteTerms(PlanningSnapshot snapshot, RegisteredMaterialSources.StockSnapshot current,
                                          List<RegisteredMaterialSources.Share> shares) {
        return snapshot.capturedExtensionStock() == null || shares.stream().allMatch(
                share -> snapshot.extensionStock().hasSameTerms(current, share));
    }

    private static RegisteredMaterialSources.StockSnapshot captureExtensionStock(ServerPlayer player,
            PlanningSnapshot snapshot, @Nullable CraftStorageEndpoint endpoint, Set<Item> types,
            RSICraftingMaterialSources.Phase phase) {
        return RegisteredMaterialSources.capture(player, endpoint, snapshot.preferences().materialSources(),
                types, phase, new RSICraftingMaterialSources.Plan(snapshot.recipeId(), snapshot.requestGeneration()), null);
    }

    private static Set<Item> previewItemTypes(PlanningSnapshot snapshot, PlanResponse plan) {
        if (plan.success() && plan.graph() != null) return itemTypes(requiredInitialSupply(plan.graph()));
        if (plan.outcome() != PlanOutcome.MISSING_INPUTS) return Set.of();
        Set<Item> types = new HashSet<>(dependencyItemTypes(snapshot.recipeGraph()));
        plan.materials().keySet().forEach(key -> types.add(key.item()));
        return types;
    }

    /** 数量变化只有影响可行性时才刷新：足量区间的抖动不触发重算。 */
    static boolean previewNeedsRefresh(PlanningSnapshot snapshot, PlanResponse plan,
                                        Map<StackKey, Long> current) {
        if (plan.success()) {
            return plan.graph() != null && !hasRequiredInitialSupply(plan, current);
        }
        Set<Item> types = previewItemTypes(snapshot, plan);
        if (types.isEmpty()) return false;
        // 缺料期间补入原料、中间产物或可替代变体，都可能打开新的生产路径。
        // 只比较依赖范围；管道搬运无关物品不会重启缺料计算。
        for (Map.Entry<StackKey, Long> entry : current.entrySet()) {
            if (types.contains(entry.getKey().item()) && entry.getValue() != null
                    && entry.getValue() > snapshot.availableItems().getOrDefault(entry.getKey(), 0L)) return true;
        }
        return false;
    }

    public static boolean sameState(PlanningSnapshot left, PlanningSnapshot right) {
        return left.patternStamp().equals(right.patternStamp())
                && left.recipeRevision() == right.recipeRevision()
                && left.recipeId().equals(right.recipeId())
                && left.availableItems().equals(right.availableItems())
                && left.networkStockReadable() == right.networkStockReadable()
                && left.extensionPlanning() == right.extensionPlanning()
                && left.extensionStock().equals(right.extensionStock())
                && left.forcedRecipes().equals(right.forcedRecipes())
                && left.preferences().equals(right.preferences())
                && left.networkFingerprint().equals(right.networkFingerprint())
                && left.bindingFingerprint().equals(right.bindingFingerprint())
                && Objects.equals(left.frozenTerminal(), right.frozenTerminal());
    }

    /** 缓存预览只有在原计划的初始材料仍能满足时才可复用；执行前会再核验。 */
    public static boolean sameRelevantState(PlanningSnapshot cached, PlanningSnapshot current,
                                            PlanResponse plan) {
        if (!cached.patternStamp().equals(current.patternStamp())
                || cached.recipeRevision() != current.recipeRevision()
                || cached.networkStockReadable() != current.networkStockReadable()
                || cached.extensionPlanning() != current.extensionPlanning()
                || !cached.recipeId().equals(current.recipeId())
                || !cached.forcedRecipes().equals(current.forcedRecipes())
                || !cached.preferences().equals(current.preferences())
                || !cached.bindingFingerprint().equals(current.bindingFingerprint())
                || !Objects.equals(cached.frozenTerminal(), current.frozenTerminal())
                || !networkIdentity(cached.networkFingerprint())
                .equals(networkIdentity(current.networkFingerprint()))) {
            return false;
        }
        if (cached.availableItems().equals(current.availableItems())
                && cached.extensionStock().equals(current.extensionStock())) return true;
        if (plan == null || !plan.success()) return false;
        if (plan.graph() == null) return true;
        var shares = extensionShares(plan.graph());
        return !plan.graph().hasUnresolvedDemands()
                && current.extensionStock().matchesAllocation(
                        requiredInitialSupply(plan.graph()), current.availableItems(), shares)
                && sameQuoteTerms(cached, current.extensionStock(), shares);
    }

    private static List<RegisteredMaterialSources.Share> extensionShares(PlanGraphView graph) {
        var shares = new ArrayList<RegisteredMaterialSources.Share>();
        graph.visitExtensionAllocations((source, stack, count) ->
                shares.add(new RegisteredMaterialSources.Share(source, StackKey.of(stack, true), count)));
        return shares;
    }

    static boolean hasRequiredInitialSupply(PlanResponse plan,
                                            Map<StackKey, Long> available) {
        PlanGraphView graph = plan.graph();
        if (graph == null) {
            // 旧响应或失败预览可能没有图；展示材料表不能充当初始供料清单。
            return true;
        }
        return graph.unresolved().isEmpty()
                && hasRequiredInitialSupply(requiredInitialSupply(graph), available);
    }

    public static Map<StackKey, Long> requiredInitialSupply(PlanGraphView graph) {
        if (graph == null) return Map.of();
        Map<StackKey, Long> required = new LinkedHashMap<>();
        graph.visitInitialAllocations((stack, count) -> mergeRequirement(required, stack, count));
        return Collections.unmodifiableMap(required);
    }

    private static boolean hasRequiredInitialSupply(Map<StackKey, Long> required,
                                                    Map<StackKey, Long> available) {
        for (Map.Entry<StackKey, Long> entry : required.entrySet()) {
            if (available.getOrDefault(entry.getKey(), 0L) < entry.getValue()) return false;
        }
        return true;
    }

    private static Set<Item> itemTypes(Map<StackKey, Long> required) {
        Set<Item> result = new HashSet<>();
        for (StackKey key : required.keySet()) result.add(key.item());
        return Set.copyOf(result);
    }

    private static Set<Item> dependencyItemTypes(
            ImmutableRecipeGraph graph) {
        if (graph == null || graph.recipesById().isEmpty()) return Set.of();
        Set<Item> result = new HashSet<>();
        for (ImmutableRecipeGraph.RecipeNode recipe : graph.recipesById().values()) {
            Item output = BuiltInRegistries.ITEM
                    .get(recipe.output().itemId());
            if (output != null && output != Items.AIR) result.add(output);
            for (ImmutableRecipeGraph.IngredientRef input : recipe.inputs()) {
                for (ImmutableRecipeGraph.MaterialRef alternative : input.alternatives()) {
                    Item item = BuiltInRegistries.ITEM
                            .get(alternative.itemId());
                    if (item != null && item != Items.AIR) result.add(item);
                }
            }
        }
        return Set.copyOf(result);
    }

    static boolean sameRelevantInventory(Map<StackKey, Long> previous,
                                         Map<StackKey, Long> current,
                                         Set<Item> itemTypes) {
        if (itemTypes == null || itemTypes.isEmpty()) return false;
        Map<StackKey, Long> expected = new HashMap<>();
        previous.forEach((key, count) -> {
            if (itemTypes.contains(key.item()) && count != null && count > 0) {
                expected.put(key, count);
            }
        });
        Map<StackKey, Long> actual = new HashMap<>();
        current.forEach((key, count) -> {
            if (itemTypes.contains(key.item()) && count != null && count > 0) {
                actual.put(key, count);
            }
        });
        return expected.equals(actual);
    }

    private static void mergeRequirement(Map<StackKey, Long> required,
                                         ItemStack stack, long quantity) {
        if (stack == null || stack.isEmpty() || quantity <= 0L) return;
        required.merge(StackKey.of(stack, true), quantity, SaturatingLongMath::add);
    }

    static String networkIdentity(String fingerprint) {
        // 网络 id 本身可含维度命名空间和坐标分隔符，只有最后一段是库存摘要。
        int separator = fingerprint == null ? -1 : fingerprint.lastIndexOf(':');
        return separator < 0 ? String.valueOf(fingerprint) : fingerprint.substring(0, separator);
    }

    /** 生成所选存储网络的指纹，与后端实现无关；使用顺序无关双累积混合哈希，避免 O(N log N) 排序与 toString。 */
    public static String networkFingerprint(@Nullable StorageReference reference,
                                             Map<StackKey, Long> available) {
        long sum = 0L;
        long xor = 0L;
        int count = 0;
        for (Map.Entry<StackKey, Long> entry : available.entrySet()) {
            long value = entry.getValue() == null ? 0L : entry.getValue();
            long h = mix64(((long) entry.getKey().hashCode() << 32) ^ (value * 0x9E3779B97F4A7C15L));
            sum += h;
            xor ^= h;
            count++;
        }
        long combined = mix64(sum ^ Long.rotateLeft(xor, 19) ^ ((long) count * 0xBF58476D1CE4E5B9L));
        return (reference == null ? "none" : reference.backendId().value() + "@" + reference.networkId())
                + ':' + Long.toHexString(combined);
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    @Nullable
    private static StorageReference reference(@Nullable CraftStorageEndpoint endpoint) {
        if (endpoint == null) return null;
        try {
            return endpoint.session().reference();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static String currentBinding(ServerPlayer player, PlanningSnapshot snapshot,
                                         ResourceKey<Level> dimension, BlockPos lookupPos) {
        var anchor = snapshot.bindingAnchor();
        return anchor == null ? bindingFingerprint(player, dimension, lookupPos)
                : bindingFingerprint(player, anchor.dimension(), anchor.position());
    }

    public static String bindingFingerprint(ServerPlayer player, ResourceKey<Level> dimension,
                                            @Nullable BlockPos pos) {
        String site = "auto";
        if (pos != null) {
            ServerLevel level = player.getServer().getLevel(dimension);
            if (level == null || !level.hasChunkAt(pos)) return "missing";
            var blockEntity = level.getBlockEntity(pos);
            String type = blockEntity == null ? "none" : blockEntity.getType().toString();
            var persisted = AltarBindingRegistry.findBindingEntry(player, dimension.location(), pos);
            site = pos.asLong() + ":" + type + ':' + level.getBlockState(pos).getBlock() + ':'
                    + (persisted == null ? "none" : persisted.blockKey());
        }
        long blockedHash = 0x9E3779B97F4A7C15L;
        var preferences = MachineFavoritesSavedData.get(player.server);
        for (MachineFavoriteKey blocked : preferences.getBlocked(player.getUUID())) {
            blockedHash = blockedHash * 31 + blocked.dimension().hashCode();
            blockedHash = blockedHash * 31 + blocked.pos().asLong();
            blockedHash = blockedHash * 31 + blocked.blockKey().hashCode();
        }
        return dimension.location() + ":" + site + ":blocked=" + Long.toHexString(blockedHash)
                + ":priority=" + Integer.toHexString(preferences.priorityFingerprint(player.getUUID()))
                + ":catalysts=" + Integer.toHexString(virtualCatalystMask(player));
    }

    /**
     * 虚拟配方（Lychee 原液/岩浆块等）的「占位催化剂」放在共鸣盘里，不是机器绑定，
     * 所以必须单独计入指纹：玩家把空桶拿走之后旧计划不能再算有效，否则预览树会继续
     * 展示一个执行侧已经判定不可用的配方来源（例如树里是 Lychee、实际却走 Embers）。
     */
    private static int virtualCatalystMask(ServerPlayer player) {
        return VirtualCatalystHooks.combinedMask(player);
    }
}
