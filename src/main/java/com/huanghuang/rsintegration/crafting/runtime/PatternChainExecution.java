package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeAdmissionCoordinator;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StoragePermission;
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
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** 阶段三最小可证同源父图：只执行一个已核验原生叶及确定普通工作台后继。 */
public final class PatternChainExecution {
    public static final MaterialSourceSelection NETWORK_ONLY = new MaterialSourceSelection(false, true, false);

    private final UUID parent;
    private final UUID owner;
    private final MinecraftServer server;
    private final CraftStorageEndpoint endpoint;
    private final PatternLeaf leaf;
    private final RefinedStorageSession session;
    private final boolean graphSupported;
    private boolean attempted;
    @Nullable private PatternNodeWorker worker;

    private PatternChainExecution(UUID parent, UUID owner, MinecraftServer server,
                                  @Nullable CraftStorageEndpoint endpoint, PatternLeaf leaf, boolean graphSupported) {
        this.parent = parent;
        this.owner = owner;
        this.server = server;
        this.endpoint = endpoint;
        this.leaf = leaf;
        this.session = endpoint != null && endpoint.session() instanceof RefinedStorageSession rs ? rs : null;
        this.graphSupported = graphSupported;
    }

    @Nullable
    static PatternChainExecution create(UUID parent, UUID owner, MinecraftServer server,
                                       @Nullable CraftStorageEndpoint endpoint, CraftPlanGraph graph) {
        for (CraftNode node : graph.nodes()) {
            if (node.isPatternLeaf()) return new PatternChainExecution(parent, owner, server, endpoint,
                    node.patternLeaf(), supportedGraph(graph, server.overworld()));
        }
        return null;
    }

    /** 确认与真实执行共用形状限制，不能把未证分支交给普通配方解析或机器执行。 */
    public static boolean supportedGraph(CraftPlanGraph graph, ServerLevel level) {
        if (!graph.unresolvedDemands().isEmpty()) return false;
        int leaves = 0;
        try {
            for (CraftNode node : graph.nodes()) {
                if (node.isPatternLeaf()) {
                    if (++leaves != 1 || !node.patternLeaf().certified()) return false;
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
            return leaves == 1;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static boolean safeItem(ItemStack stack) {
        return stack != null && !stack.isEmpty() && !FluidTokenItem.isToken(stack)
                && !stack.isDamageableItem() && !stack.hasCraftingRemainingItem()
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
        return graphSupported && NETWORK_ONLY.equals(sources) && authorized(player)
                && (attempted || PatternExecutionGate.enabled(player)
                    && PatternConfigRevision.current() == leaf.stamp().configVersion());
    }

    boolean authorized(@Nullable ServerPlayer player) {
        if (session == null || player == null || !owner.equals(player.getUUID())
                || !owner.equals(leaf.stamp().player()) || !session.reference().equals(leaf.stamp().reference())) return false;
        try {
            return session.patternVersion(player) == leaf.stamp().version()
                    && session.hasPermission(player, StoragePermission.EXTRACT)
                    && session.hasPermission(player, StoragePermission.INSERT);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    @Nullable
    PatternNodeWorker start(CraftNode node, ServerPlayer player, NodeAdmissionCoordinator admissions,
                            OperationExecutionKernel kernel) {
        if (attempted || !node.isPatternLeaf() || !leaf.equals(node.patternLeaf())
                || !graphSupported || !authorized(player) || !PatternExecutionGate.enabled(player)) return null;
        attempted = true; // 包括拒绝/异常；原生任务从不走普通节点自动重派。
        var admission = admissions.tryAdmitClaimed(new NodeAdmissionCoordinator.Candidate(node.id(), List.of()));
        if (admission == null) return null;
        var operation = kernel.prepareLogical();
        boolean admissionCommitted = false;
        try {
            if (!operation.commit(() -> true)) {
                admissions.releaseMaterial(admission);
                operation.close();
                return null;
            }
            admissions.commit(admission); // 原生叶无初料；原生实际外料只由原生任务扣除。
            admissionCommitted = true;
            UUID nonce = UUID.nameUUIDFromBytes((parent + ":" + node.id().value()).getBytes(StandardCharsets.UTF_8));
            var ownerKey = new OwnedPatternTasks.OwnerKey(owner, parent, nonce, leaf.stamp().reference(),
                    leaf.target(), leaf.amount());
            OwnedPatternTasks.Claim[] started = new OwnedPatternTasks.Claim[1];
            if (!operation.tryStart(() -> {
                // 单原生组的联合余额就是该组精确外料，由原生 startPatternTask 在普通账户已入料后复验。
                started[0] = session.startPatternTask(player, leaf, ownerKey);
                return started[0] != null;
            })) {
                admissions.settleMaterialOnce(admission);
                operation.close();
                return null;
            }
            worker = new PatternNodeWorker(started[0], session, player, node.outputs().get(0),
                    admission, admissions, operation);
            return worker;
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.error("[RSI-Pattern] 原生委托启动结果不明，不自动重派: {}", parent, failure);
            // 仅结清空 broker 入参；原生归属意图由原生会话负责保留。
            try {
                if (admissionCommitted) admissions.settleMaterialOnce(admission);
                else admissions.releaseMaterial(admission);
            } finally { operation.close(); }
            return null;
        }
    }

    void stop() {
        if (worker != null) worker.cleanupFailure();
    }

    void parentSettled() {
        if (worker != null) worker.parentSettled();
    }

    /**
     * 只能向仍可证明的原网络执行授权写回。未知回执仅记对账证据，不能把原栈再作为实物退一次。
     * 已知拒收部分仍属于父图，调用方必须送原网专属托管，不得走个人恢复入口。
     */
    Optional<ItemStack> store(@Nullable ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty()) return Optional.of(ItemStack.EMPTY);
        if (!authorized(player)) return Optional.of(stack.copy());
        try {
            var receipt = CraftStorageEndpoint.insertInternal(endpoint, player, stack.copy(), false);
            if (receipt == null || receipt.kind() != StorageOperationResult.Kind.INSERT
                    || receipt.mode() != StorageOperationMode.PERFORM || receipt.requestedAmount() != stack.getCount()
                    || receipt.transferredAmount().isEmpty() || receipt.remainder().isEmpty()) {
                recordUnknown(stack, stack.getCount(), "原网写回回执不明");
                return Optional.empty();
            }
            ItemStack remainder = receipt.remainder().orElseThrow();
            long actual = receipt.transferredAmount().orElseThrow();
            if (actual < 0L || actual > stack.getCount() || actual + remainder.getCount() != stack.getCount()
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
        if (!NetworkOnlyEscrow.retain(server, leaf.stamp().reference(), parent, stack)) {
            recordUnknown(stack, stack.getCount(), "原网专属托管无法确认");
            throw new IllegalStateException("原网专属托管失败");
        }
    }

    void recordUnknown(@Nullable ItemStack stack, long amount, String reason) {
        ItemStack evidence = stack == null || stack.isEmpty() ? ItemStack.EMPTY
                : stack.copyWithCount((int) Math.min(Integer.MAX_VALUE, Math.max(1L, amount)));
        NetworkOnlyEscrow.unknown(server, leaf.stamp().reference(), parent, evidence,
                reason + "（数量=" + amount + "）");
    }
}
