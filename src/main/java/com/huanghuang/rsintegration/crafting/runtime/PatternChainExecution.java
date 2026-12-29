package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.PatternGraphBudget;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeAdmissionCoordinator;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternNativeAdmission;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageSession;
import com.huanghuang.rsintegration.storage.rs.NetworkOnlyEscrow;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** 同源父图的真实样板委托：已核验叶独立拥有原生任务，并与既有工作台 DAG 共用实际产物。 */
public final class PatternChainExecution {
    public static final MaterialSourceSelection NETWORK_ONLY = new MaterialSourceSelection(false, true, false);

    private final UUID parent;
    private final UUID owner;
    private final MinecraftServer server;
    private final CraftStorageEndpoint endpoint;
    private final PatternStamp stamp;
    private final Map<NodeId, PatternLeaf> leaves;
    private final RefinedStorageSession session;
    private final boolean graphSupported;
    // 这里只记录尚未启动的原生外料净额，不是实物库存或物料所有权账本。
    private final Map<FrozenKey, Long> pendingExternal = new LinkedHashMap<>();
    private final Map<NodeId, PatternNodeWorker> workers = new LinkedHashMap<>();
    private boolean checkedInitialUnion;
    private boolean budgetInvalid;

    private PatternChainExecution(UUID parent, UUID owner, MinecraftServer server,
                                  @Nullable CraftStorageEndpoint endpoint, Map<NodeId, PatternLeaf> leaves,
                                  boolean graphSupported) {
        this.parent = parent;
        this.owner = owner;
        this.server = server;
        this.endpoint = endpoint;
        this.leaves = Map.copyOf(leaves);
        this.stamp = leaves.values().iterator().next().stamp();
        this.session = endpoint != null && endpoint.session() instanceof RefinedStorageSession rs ? rs : null;
        this.graphSupported = graphSupported;
        try {
            for (var leaf : leaves.values()) {
                if (!stamp.equals(leaf.stamp())) budgetInvalid = true;
                for (var entry : leaf.external().entrySet()) {
                    long total = pendingExternal.merge(entry.getKey(), entry.getValue(), Math::addExact);
                    if (total > Integer.MAX_VALUE) budgetInvalid = true;
                }
            }
        } catch (ArithmeticException overflow) {
            budgetInvalid = true;
        }
    }

    @Nullable
    static PatternChainExecution create(UUID parent, UUID owner, MinecraftServer server,
                                       @Nullable CraftStorageEndpoint endpoint, CraftPlanGraph graph) {
        Map<NodeId, PatternLeaf> leaves = new LinkedHashMap<>();
        for (CraftNode node : graph.nodes()) {
            if (node.isPatternLeaf()) leaves.put(node.id(), node.patternLeaf());
        }
        if (leaves.isEmpty()) return null;
        return new PatternChainExecution(parent, owner, server, endpoint, leaves,
                supportedGraph(graph, server.overworld()));
    }

    /** 确认与真实执行共用形状限制，不能把未证分支交给普通配方解析或机器执行。 */
    public static boolean supportedGraph(CraftPlanGraph graph, ServerLevel level) {
        if (!graph.unresolvedDemands().isEmpty()) return false;
        int leaves = 0;
        PatternStamp stamp = null;
        Set<PatternTarget> targets = new LinkedHashSet<>();
        try {
            for (CraftNode node : graph.nodes()) {
                if (node.isPatternLeaf()) {
                    if (++leaves > PatternGraphBudget.MAX_PATTERN_GROUPS || !node.patternLeaf().certified()
                            || node.patternLeaf().target().tagKind() == PatternTarget.TagKind.EMPTY
                            || !targets.add(node.patternLeaf().target())) return false;
                    if (stamp == null) stamp = node.patternLeaf().stamp();
                    else if (!stamp.equals(node.patternLeaf().stamp())) return false;
                    continue;
                }
                if (!ModType.GENERIC.id().equals(node.modTypeId()) || node.inferMode()
                        || !"minecraft".equals(node.recipeId().getNamespace())
                        || node.physicalRun() != null || !node.magicCosts().isEmpty()
                        || !node.alternativeIds().isEmpty() || !node.alternativeModTypeIds().isEmpty()
                        || node.syntheticInput() != null || node.syntheticOutput() != null
                        || node.outputs().size() != 1) return false;
                var recipe = level.getRecipeManager().byKey(node.recipeId()).orElse(null);
                if (recipe == null || (recipe.getClass() != ShapedRecipe.class
                        && recipe.getClass() != ShapelessRecipe.class)) return false;
                var output = node.outputs().get(0);
                ItemStack result = recipe.getResultItem(level.registryAccess());
                if (!safeItem(result) || output.kind() != OutputKind.PRIMARY || output.dynamicIdentity()
                        || output.targetProducing() || output.sourceInput() != null
                        || !output.probability().isGuaranteed()
                        || output.minimumQuantity() != output.quantity() || output.maximumQuantity() != output.quantity()
                        || !MaterialKey.of(result).equals(output.material())
                        || Math.multiplyExact((long) result.getCount(), node.executions()) != output.quantity()) return false;
                for (var input : node.inputs()) {
                    if (input.role() != DemandRole.CONSUMED || input.slotBinding() != null
                            || !safeItem(input.displayHint())) return false;
                }
            }
            for (var allocation : graph.allocations()) {
                if (allocation.source() instanceof MaterialSource.InitialPool pool && pool.extensionId() != null) return false;
                if (!safeItem(allocation.material().toStack(1))) return false;
            }
            for (var root : graph.rootDemands()) {
                if (root.role() != DemandRole.CONSUMED || root.slotBinding() != null
                        || root.unresolvedQuantity() != 0L) return false;
                for (var allocation : root.allocations()) {
                    if (allocation.source() instanceof MaterialSource.InitialPool pool && pool.extensionId() != null) return false;
                    if (!safeItem(allocation.material().toStack(1))) return false;
                }
            }
            return leaves > 0;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static boolean safeItem(ItemStack stack) {
        return stack != null && !stack.isEmpty() && !FluidTokenItem.isToken(stack)
                && !stack.isDamageableItem() && !stack.hasCraftingRemainingItem()
                && (stack.getTag() == null || !stack.getTag().isEmpty())
                && stack.areCapsCompatible((CapabilityDispatcher) null);
    }

    /** 普通初料实际到手后再次证明原始身份，不能让归一化库存键吞掉空 Tag 或能力数据。 */
    boolean acceptedOrdinary(ItemStack stack) {
        if (!safeItem(stack)) return false;
        ItemStack expected = MaterialKey.of(stack).toStack(1);
        return !expected.isEmpty() && ItemStack.isSameItemSameTags(stack, expected)
                && Objects.equals(stack.getTag(), expected.getTag());
    }

    boolean mayAdvance(@Nullable ServerPlayer player, MaterialSourceSelection sources) {
        return graphSupported && (!budgetInvalid || !workers.isEmpty()) && NETWORK_ONLY.equals(sources) && authorized(player)
                && (!workers.isEmpty() || PatternExecutionGate.enabled(player)
                    && PatternConfigRevision.current() == stamp.configVersion());
    }

    boolean authorized(@Nullable ServerPlayer player) {
        if (session == null || player == null || player.hasDisconnected() || player.isRemoved()
                || !owner.equals(player.getUUID())
                || !owner.equals(stamp.player()) || !session.reference().equals(stamp.reference())
                || server.getPlayerList().getPlayer(owner) != player) return false;
        try {
            return session.patternVersion(player) == stamp.version()
                    && session.hasPermission(player, StoragePermission.EXTRACT)
                    && session.hasPermission(player, StoragePermission.INSERT);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    ConcurrentNodeExecutor.StartResult start(CraftNode node, ServerPlayer player, NodeAdmissionCoordinator admissions,
                                             OperationExecutionKernel kernel, BooleanSupplier stillCurrent) {
        PatternLeaf leaf = leaves.get(node.id());
        if (leaf == null || !leaf.equals(node.patternLeaf()) || workers.containsKey(node.id())
                || !graphSupported || budgetInvalid || !authorized(player) || !PatternExecutionGate.enabled(player)
                || PatternConfigRevision.current() != stamp.configVersion()) {
            return ConcurrentNodeExecutor.StartResult.failed();
        }
        var admission = admissions.tryAdmitClaimed(new NodeAdmissionCoordinator.Candidate(node.id(), List.of()));
        if (admission == null) return ConcurrentNodeExecutor.StartResult.failed();
        var operation = kernel.prepareLogical();
        UUID nonce = UUID.nameUUIDFromBytes((parent + ":" + node.id().value()).getBytes(StandardCharsets.UTF_8));
        var worker = new PatternNodeWorker(() -> startClaim(leaf, nonce, server.getPlayerList().getPlayer(owner)), session, player, leaf, node.outputs().get(0),
                admission, admissions, operation, nonce, stillCurrent);
        workers.put(node.id(), worker);
        PatternNativeAdmission.Handle handle;
        try {
            handle = PatternNativeAdmission.enqueue(owner, nonce, worker::admitted, worker::discarded);
        } catch (RuntimeException | LinkageError unavailable) {
            // 即使准入基础设施异常也关闭该等待句柄，迟来的回调不得启动。
            worker.discarded();
            return ConcurrentNodeExecutor.StartResult.failed();
        }
        if (handle == null) {
            // 未进入共享队列、未提交任何原生任务：仅这种情况允许之后再次请求准入。
            workers.remove(node.id());
            worker.discarded();
            return ConcurrentNodeExecutor.StartResult.retry();
        }
        worker.waiting(handle);
        return ConcurrentNodeExecutor.StartResult.started(worker);
    }

    @Nullable
    OwnedPatternTasks.Claim startClaim(PatternLeaf leaf, UUID nonce, ServerPlayer player) {
        if (budgetInvalid || !graphSupported || !authorized(player) || !PatternExecutionGate.enabled(player)
                || PatternConfigRevision.current() != stamp.configVersion()) return null;
        // 首组前证明全部组当下能取齐；此后只验证本组涉及键的未启动总量。
        // 不反复遍历整份原生树，也不把已由原生取走的部分再计入新请求。
        if (leaves.size() > 1) {
            Map<FrozenKey, Long> required;
            if (!checkedInitialUnion) required = Map.copyOf(pendingExternal);
            else {
                Map<FrozenKey, Long> relevant = new LinkedHashMap<>();
                for (FrozenKey key : leaf.external().keySet()) {
                    Long remaining = pendingExternal.get(key);
                    if (remaining == null || remaining < leaf.external().get(key)) {
                        budgetInvalid = true;
                        return null;
                    }
                    relevant.put(key, remaining);
                }
                required = Map.copyOf(relevant);
            }
            if (!required.isEmpty()) {
                var simulated = session.simulatePatternStock(player, required, stamp.version());
                if (!required.equals(simulated)) {
                    budgetInvalid = true;
                    return null;
                }
            }
            checkedInitialUnion = true;
        }
        var ownerKey = new OwnedPatternTasks.OwnerKey(owner, parent, nonce, stamp.reference(),
                leaf.target(), leaf.amount());
        try {
            var claim = session.startPatternTask(player, leaf, ownerKey);
            if (claim == null || claim.unknown() || claim.cancelRequested() || claim.cancelled()) {
                // 包括真正未开始、部分取料和未知转移。后续任何叶不得继续开始。
                budgetInvalid = true;
                return claim;
            }
            for (var entry : leaf.external().entrySet()) {
                long amount = pendingExternal.getOrDefault(entry.getKey(), 0L) - entry.getValue();
                if (amount < 0L) {
                    budgetInvalid = true;
                    claim.requestCancel();
                    return claim;
                }
                if (amount == 0L) pendingExternal.remove(entry.getKey());
                else pendingExternal.put(entry.getKey(), amount);
            }
            return claim;
        } catch (RuntimeException | LinkageError failure) {
            budgetInvalid = true;
            RsiCore.LOGGER.error("[RSI-Pattern] 原生委托启动结果不明，不自动重派: {}", parent, failure);
            return null;
        }
    }

    @Nullable PatternNodeWorker worker(NodeId nodeId) { return workers.get(nodeId); }

    void stop() {
        for (var entry : workers.entrySet()) {
            try {
                entry.getValue().cleanupFailure();
            } catch (RuntimeException | LinkageError failure) {
                // 单组取消异常不能跳过其它本父单的已排队或已启动归属。
                RsiCore.LOGGER.error("[RSI-Pattern] 原生组取消结算异常: parent={} node={}", parent, entry.getKey(), failure);
            }
        }
    }

    void parentSettled() {
        OwnedPatternTasks.releaseParent(parent);
        for (var entry : workers.entrySet()) {
            try {
                entry.getValue().parentSettled();
            } catch (RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.error("[RSI-Pattern] 原生组父单终态记录异常: parent={} node={}", parent, entry.getKey(), failure);
            }
        }
    }

    /** 普通父图初料也通过同一原生实物来源见证，保留现有账本实际回执及其回滚。 */
    StorageOperationResult take(ServerPlayer player, ItemStack requested) {
        int amount = requested.getCount();
        if (!authorized(player) || !acceptedOrdinary(requested)
                || !session.registerPatternParent(player, parent, stamp.version())) {
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, amount, List.of());
        }
        return session.takePatternItem(player, requested.copy(), amount, stamp.version());
    }

    /**
     * 只能向仍可证明的原网络执行授权写回。未知回执仅记对账证据，不能把原栈再作为实物退一次。
     * 已知拒收部分仍属于父图，调用方必须送原网专属托管，不得走个人恢复入口。
     */
    Optional<ItemStack> store(@Nullable ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty()) return Optional.of(ItemStack.EMPTY);
        if (!authorized(player)) return Optional.of(stack.copy());
        try {
            ItemStack remainder = session.returnPatternItem(player, stack.copy(), stamp.version());
            if (remainder == null) {
                recordUnknown(stack, stack.getCount(), "原网写回回执不明");
                return Optional.empty();
            }
            if (remainder.getCount() < 0 || remainder.getCount() > stack.getCount()
                    || !remainder.isEmpty() && (!ItemStack.isSameItemSameTags(stack, remainder)
                    || !Objects.equals(stack.getTag(), remainder.getTag()))) {
                recordUnknown(stack, stack.getCount(), "原网写回身份或数量不明");
                return Optional.empty();
            }
            return Optional.of(remainder);
        } catch (RuntimeException | LinkageError failure) {
            recordUnknown(stack, stack.getCount(), "原网写回异常：" + failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    void returnOwned(ItemStack stack) {
        if (stack.isEmpty()) return;
        ServerPlayer originalOwner = server.getPlayerList().getPlayer(owner);
        store(originalOwner, stack).ifPresent(this::escrowOwned);
    }

    void escrowOwned(ItemStack stack) {
        if (stack.isEmpty()) return;
        if (!NetworkOnlyEscrow.retain(server, stamp.reference(), parent, stack)) {
            recordUnknown(stack, stack.getCount(), "原网专属托管无法确认");
            throw new IllegalStateException("原网专属托管失败");
        }
    }

    void recordUnknown(@Nullable ItemStack stack, long amount, String reason) {
        ItemStack evidence = stack == null || stack.isEmpty() ? ItemStack.EMPTY
                : stack.copyWithCount((int) Math.min(Integer.MAX_VALUE, Math.max(1L, amount)));
        NetworkOnlyEscrow.unknown(server, stamp.reference(), parent, evidence,
                reason + "（数量=" + amount + "）");
    }
}
