package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageReferenceCodec;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternCheckpoint;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.API;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.nbt.Tag;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.CraftingNode;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 自有原生任务的真实收货与未完成交接。不参与计划库存查询或原生调度。 */
public final class OwnedPatternTasks {
    public record OwnerKey(UUID owner, UUID parent, UUID nonce, StorageReference network,
                           PatternTarget target, int quantity) {
        public OwnerKey {
            Objects.requireNonNull(owner); Objects.requireNonNull(parent); Objects.requireNonNull(nonce);
            Objects.requireNonNull(network); Objects.requireNonNull(target);
            if (quantity <= 0) throw new IllegalArgumentException("无效样板数量");
        }
    }

    private static final ThreadLocal<Registry> REGISTRY = new ThreadLocal<>();
    private static final ThreadLocal<Scope> SCOPE = new ThreadLocal<>();
    private record Cancellation(ICraftingTask task, INetwork network, Claim claim) {}
    private static final ThreadLocal<Cancellation> CANCELLING = new ThreadLocal<>();
    private static final ThreadLocal<INetwork> SERIALIZING = new ThreadLocal<>();
    private record Origin(UUID owner, UUID anchor, StorageReference reference, INetwork network) {}
    public record EscrowOrigin(UUID owner, UUID anchor, UUID runtime, boolean verified) {}
    private static final class Registry {
        final UUID runtime = UUID.randomUUID();
        final Map<UUID, Origin> origins = new HashMap<>();
        final Map<UUID, Integer> escrowRefillTick = new HashMap<>();
        final Map<ICraftingTask, Claim> tasks = new IdentityHashMap<>();
        final Map<INetwork, Integer> tracked = new IdentityHashMap<>();
        final Map<INetwork, Set<Claim>> networks = new IdentityHashMap<>();
        final Map<INetwork, ArrayDeque<Claim>> refunds = new IdentityHashMap<>();
        final Map<UUID, INetwork> anchors = new HashMap<>();
        final Set<UUID> conflicts = new HashSet<>();
        final Set<INetwork> recoveryChecked = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<UUID> unrecoverable = new HashSet<>();
        final Map<INetwork, PatternVerifiedSave> stoppingDisks = new IdentityHashMap<>();
        final Map<INetwork, PatternVerifiedSave> stoppingManagers = new IdentityHashMap<>();
        final Set<UUID> writtenNetworks = new HashSet<>();
        // 同一原网历史真实操作涉及的独立盘。拔盘或移动到另一网络也不得丢掉原水位依赖。
        final Map<UUID, Set<PatternDisk>> unifiedTouched = new HashMap<>();
        final Set<UUID> unifiedProofOverflow = new HashSet<>();
        Map<PatternDisk, PatternCheckpoint> stoppingUnified = Map.of();
        final List<Claim> stoppingClaims = new ArrayList<>();
        final Map<ICraftingTask, Claim> stoppingTasks = new IdentityHashMap<>();
        @Nullable UUID stopEpoch;
        @Nullable OwnedPatternJournal stoppingJournal;
    }

    private OwnedPatternTasks() {}

    private static Registry registry() {
        Registry current = REGISTRY.get();
        if (current == null) {
            current = new Registry();
            REGISTRY.set(current);
        }
        return current;
    }

    /** 读到已有网络标识即登记同一进程的活实例；冲突只能冻结，不能任选其一。 */
    public static void noteLoadedNetwork(INetwork network) {
        if (!(network instanceof PatternNetworkIdentity identity) || identity.rsi$patternAnchor() == null
                || network.getLevel() == null || network.getLevel().getServer() == null) return;
        MinecraftServer server = network.getLevel().getServer();
        if (server.isSameThread()) registerAnchor(network, identity.rsi$patternAnchor());
        else server.execute(() -> registerAnchor(network, identity.rsi$patternAnchor()));
    }

    private static boolean registerAnchor(INetwork network, @Nullable UUID anchor) {
        if (anchor == null) return false;
        Registry registry = registry();
        INetwork other = registry.anchors.putIfAbsent(anchor, network);
        if (other != null && other != network) {
            registry.conflicts.add(anchor);
            freezeNetworkClaims(registry, other);
            freezeNetworkClaims(registry, network);
        }
        return !registry.conflicts.contains(anchor);
    }

    private static void freezeNetworkClaims(Registry registry, INetwork network) {
        Set<Claim> claims = registry.networks.get(network);
        Claim frozen = null;
        if (claims != null) for (Claim claim : List.copyOf(claims)) {
            if (claim.freezeEvidence("原网身份出现重复活实例")) frozen = claim;
        }
        if (frozen != null) frozen.journal.persist(frozen.server);
    }

    private static boolean marked(ICraftingTask task) {
        return task instanceof OwnedPatternMarker marker && marker.rsi$patternNonce() != null;
    }

    @Nullable private static Claim claim(ICraftingTask task) {
        Registry registry = REGISTRY.get();
        return registry == null ? null : registry.tasks.get(task);
    }

    /**
     * 已通过实际挂载与资源身份的归墟源/目的，在真实 PERFORM 前记录原网独立存档依赖。
     * 不能因为复制了物理盘 UUID 或缓存中存在旧适配器便授予取用权限。
     */
    public static boolean noteUnifiedDiskUse(INetwork network, UUID worldId, UUID diskId) {
        if (!(network instanceof PatternNetworkIdentity identity) || network.getLevel() == null
                || worldId == null || diskId == null) return false;
        MinecraftServer server = network.getLevel().getServer();
        Registry registry = REGISTRY.get();
        UUID anchor = identity.rsi$patternAnchor();
        if (server == null || !server.isSameThread() || registry == null || registry.stopEpoch != null
                || anchor == null || registry.anchors.get(anchor) != network || registry.conflicts.contains(anchor)) return false;
        UnifiedDiskManager manager = UnifiedDiskManager.existing(server);
        PatternDisk disk = new PatternDisk(worldId, diskId);
        if (manager == null || !manager.ownsPatternDisk(disk)) return false;
        var touched = registry.unifiedTouched.computeIfAbsent(anchor, ignored -> new LinkedHashSet<>());
        if (registry.unifiedProofOverflow.contains(anchor)) return false;
        if (touched.contains(disk)) return true;
        // 父图可能在原生任务登记前领取普通物资；先消费原网旧的一次性正常关闭凭据，再允许副作用。
        var journal = OwnedPatternJournal.get(server);
        UUID epoch = journal.openRecovery(server, anchor, identity.rsi$patternCheckpoint());
        if (epoch != null) {
            rememberUnifiedRecovery(registry, anchor, journal.acceptedUnifiedCheckpoints(anchor));
        }
        if (registry.unifiedProofOverflow.contains(anchor)) return false;
        if (touched.contains(disk)) return true;
        if (touched.size() >= OwnedPatternJournal.MAX_UNIFIED_DISKS_PER_ANCHOR) return false;
        touched.add(disk);
        return true;
    }

    private static void rememberUnifiedRecovery(Registry registry, UUID anchor, List<PatternCheckpoint> proofs) {
        if (proofs.isEmpty()) return;
        var touched = registry.unifiedTouched.computeIfAbsent(anchor, ignored -> new LinkedHashSet<>());
        for (PatternCheckpoint proof : proofs) {
            if (!touched.contains(proof.disk()) && touched.size() >= OwnedPatternJournal.MAX_UNIFIED_DISKS_PER_ANCHOR) {
                registry.unifiedProofOverflow.add(anchor);
                return;
            }
            touched.add(proof.disk());
        }
    }

    /** 只接受原生适配器已重新计算并核准的标准 v6 任务；意图必须先落盘。 */
    @Nullable public static Claim prepare(OwnerKey key, ICraftingTask task, INetwork network) {
        if (!(network instanceof NativePatternHookMarker) || !(network instanceof PatternNetworkIdentity)
                || !NativePatternHookMarker.class.isAssignableFrom(CraftingNode.class)
                || !(network.getCraftingManager() instanceof PatternManagerGuard)
                || task == null || task.getClass() != CraftingTask.class
                || !(task instanceof OwnedPatternMarker marker) || marked(task)
                || network.getLevel() == null || task.getId() == null || task.getRequested() == null
                || task.getQuantity() != key.quantity()
                || !key.target().equals(PatternTarget.of(task.getRequested().getItem()))) return null;
        MinecraftServer server = network.getLevel().getServer();
        if (server == null || !server.isSameThread() || !network.canRun()
                || !key.network().equals(RefinedStorageReference.fromNetwork(network))) return null;
        return claimPrepared(key, task, network, server, OwnedPatternJournal.get(server));
    }

    /** 已由原生适配器验证的标准任务进入唯一所有权登记。 */
    @Nullable static Claim claimPrepared(OwnerKey key, ICraftingTask task, INetwork network,
                                         MinecraftServer server, OwnedPatternJournal journal) {

        if (!(task instanceof OwnedPatternMarker marker) || marked(task) || !server.isSameThread()
                || !(network instanceof PatternNetworkIdentity identity) || registry().stopEpoch != null) return null;
        UUID anchor = identity.rsi$ensurePatternAnchor();
        if (!registerAnchor(network, anchor)) return null;
        UUID accepted = journal.openRecovery(server, anchor, identity.rsi$patternCheckpoint());
        if (accepted != null) {
            rememberUnifiedRecovery(registry(), anchor, journal.acceptedUnifiedCheckpoints(anchor));
        }
        Claim claim = new Claim(key, task, task.getId(), anchor, network, server, journal);
        if (!journal.add(claim.taskId(), key.owner(), key.parent(), key.nonce(), claim::save, claim::receiptTag)) return null;
        if (!journal.persist(server)) {
            claim.abortBeforeStart();
            return null;
        }
        marker.rsi$setPatternOwnership(key.nonce(), key.owner(), key.parent(), anchor);
        registerLive(claim);
        return claim;
    }

    /** 先锁定原网归属，再允许父图第一次实取，不能依赖异步叶已经入队。 */
    static boolean registerParent(INetwork network, UUID owner, UUID parent, StorageReference reference) {
        if (!(network instanceof PatternNetworkIdentity identity) || registry().stopEpoch != null) return false;
        UUID anchor = identity.rsi$ensurePatternAnchor();
        if (!registerAnchor(network, anchor)) return false;
        Origin previous = registry().origins.putIfAbsent(parent, new Origin(owner, anchor, reference, network));
        return previous == null || previous.network() == network && previous.anchor().equals(anchor)
                && previous.owner().equals(owner) && previous.reference().equals(reference);
    }

    public static void releaseParent(UUID parent) {
        Registry registry = REGISTRY.get();
        if (registry != null) registry.origins.remove(parent);
    }

    private static void registerLive(Claim claim) {
        Registry registry = registry();
        if (!claim.parentDone) registry.origins.putIfAbsent(claim.key.parent(),
                new Origin(claim.key.owner(), claim.lifetime, claim.key.network(), claim.network));
        if (claim.task != null) {
            registry.tasks.put(claim.task, claim);
            registry.tracked.merge(claim.network, 1, Integer::sum);
        }
        registry.networks.computeIfAbsent(claim.network, ignored ->
                Collections.newSetFromMap(new IdentityHashMap<>())).add(claim);
    }

    /** 原网断开后仍保留归属用于通知，但不得授予自动返还资格。 */
    @Nullable public static EscrowOrigin escrowOrigin(MinecraftServer server, StorageReference reference, UUID parent) {
        Registry registry = REGISTRY.get();
        if (registry == null || !server.isSameThread()) return null;
        Origin origin = registry.origins.get(parent);
        if (origin == null || !reference.equals(origin.reference())) return null;
        boolean verified = !registry.conflicts.contains(origin.anchor())
                && registry.anchors.get(origin.anchor()) == origin.network() && matchesAnchor(origin.network(), origin.anchor());
        return new EscrowOrigin(origin.owner(), origin.anchor(), registry.runtime, verified);
    }

    /** 玩家重登只读本人未知记录的数量，不透露网络地址、库存或其他人。 */
    public static int pendingNotice(ServerPlayer player) {
        MinecraftServer server = player.server;
        if (!server.getWorldPath(LevelResource.ROOT).resolve("data")
                .resolve("rs_integration_owned_patterns.dat").toFile().isFile()) return 0;
        return OwnedPatternJournal.get(server).pendingNotice(player.getUUID());
    }

    public static boolean matches(Claim claim, ICraftingTask task, INetwork network) {
        return claim != null && claim.owns(task, network);
    }

    /** updateTasks 在真实 active 登记后调用。无本功能标记时保持原语义。 */
    public static boolean beforeNativeUpdate(ICraftingTask task, INetwork network) {
        if (!marked(task)) return true;
        Claim claim = claim(task);
        if (claim == null) {
            Registry current = registry();
            if (current.unrecoverable.contains(task.getId())) return false;
            claim = recoverNative(task, network);
            if (claim == null) current.unrecoverable.add(task.getId());
        }
        if (claim == null || claim.unknown) return false;
        if (!claim.owns(task, network)) { claim.freeze("当前原生任务或原网锚身份已经变化"); return false; }
        claim.registered();
        // 父图可能已经退出：原生先取消后登记的窗口必须在实际 active 后补排己有 UUID。
        if (claim.cancelRequested && claim.markCancelEnqueued()) {
            try { network.getCraftingManager().cancel(claim.taskId()); }
            catch (RuntimeException | LinkageError failure) { claim.cancelThrew(); }
        }
        return claim.isRegistered() && !claim.cancelRequested && !claim.cancelled && !claim.nativeCompleted;
    }

    /** 外部原生取消仍只影响原生本来的 UUID；已恢复但未核实的自有任务不整盘退料。 */
    public static boolean mayNativeCancel(ICraftingTask task, INetwork network) {
        if (!marked(task)) return true;
        Claim claim = claim(task);
        if (claim == null || claim.unknown) return false;
        if (!claim.owns(task, network)) { claim.freeze("当前原生任务或原网锚身份已经变化"); return false; }
        return claim.registered;
    }

    public static boolean mayRemoveCancelled(ICraftingTask task) {
        if (!marked(task)) return true;
        Claim claim = claim(task);
        if (claim == null || !claim.cancelled || claim.unknown) return false;
        claim.unregisterNative();
        claim.retireIfSettled();
        return true;
    }

    public static boolean canCancel(Claim claim) {
        return claim != null && claim.registered && claim.cancelRequested
                && !claim.cancelled && !claim.unknown && !claim.nativeCompleted && claim.task != null;
    }

    public static void requestCancel(Claim claim) { if (claim != null) claim.requestCancel(); }

    public record Receipt(UUID taskId, int confirmed, int published, boolean registered,
                          boolean nativeCompleted, boolean cancelled, boolean unknown) {}

    /** 仅内部审计：按确定的父任务/所有者读取自己的交接计数，不暴露网络资产。 */
    public static List<Receipt> receipts(MinecraftServer server, UUID owner, UUID parent) {
        if (!server.isSameThread()) throw new IllegalStateException("非服务器线程");
        return OwnedPatternJournal.get(server).receipts(owner, parent).stream()
                .map(tag -> new Receipt(tag.getUUID("task"), tag.getInt("confirmed"), tag.getInt("published"),
                        tag.getBoolean("registered"), tag.getBoolean("nativeCompleted"),
                        tag.getBoolean("cancelled"), tag.getBoolean("unknown"))).toList();
    }

    private static final class Staged {
        final List<ItemStack> stacks = new ArrayList<>();
        int count;
    }

    private static final class Scope {
        final INetwork network;
        @Nullable final Claim updating;
        final Map<Claim, Staged> outputs = new IdentityHashMap<>();
        boolean finished;
        Scope(INetwork network, @Nullable Claim updating) { this.network = network; this.updating = updating; }

        int claim(Claim claim, ItemStack actual, int amount) {
            Staged staged = outputs.computeIfAbsent(claim, ignored -> new Staged());
            int take = Math.min(amount, claim.quantity() - claim.confirmed - staged.count);
            if (take <= 0) return 0;
            ItemStack copy = actual.copyWithCount(take);
            if (!claim.key.target().equals(PatternTarget.of(copy))) return 0;
            staged.stacks.add(copy);
            staged.count += take;
            return take;
        }

        void finish(boolean success) {
            if (finished) return;
            finished = true;
            Claim frozen = null;
            for (var entry : outputs.entrySet()) {
                Claim claim = entry.getKey();
                Staged staged = entry.getValue();
                // 未能证明外层成功时，保留真实回件证据，但不让它进入父图。
                claim.held.addAll(staged.stacks);
                if (!success || claim.unknown) {
                    boolean newlyFrozen = claim.freezeEvidence("根实物外层调用结果不明");
                    // 外层调用可能经历原网卸载；实际拦截的回件仍须刷新已封存归属。
                    if (!newlyFrozen && staged.count > 0) claim.changed();
                    if (newlyFrozen || staged.count > 0) frozen = claim;
                } else {
                    claim.confirmed = Math.addExact(claim.confirmed, staged.count);
                    claim.changed();
                }
            }
            if (frozen != null) frozen.journal.persist(frozen.server);
        }
    }

    static boolean matchesAnchor(INetwork network, UUID anchor) {
        return network instanceof PatternNetworkIdentity identity && anchor != null && anchor.equals(identity.rsi$patternAnchor());
    }

    public static boolean canWriteOwned(ICraftingTask task, INetwork network) {
        Claim claim = claim(task);
        if (claim == null || claim.unknown) return false;
        if (!claim.owns(task, network)) { claim.freeze("当前原生任务或原网锚身份已经变化"); return false; }
        return claim.registered;
    }

    public static boolean hasTrackedOwners(INetwork network) {
        Registry registry = REGISTRY.get();
        return registry != null && registry.tracked.containsKey(network);
    }

    /** 原生 tracked 的完整真实调用返回后，才确认加工回件；普通网络无任何分配。 */
    public static <T> T trackedIngress(INetwork network, Supplier<T> original) {
        Registry registry = REGISTRY.get();
        if (registry == null || !registry.tracked.containsKey(network)) return original.get();
        Scope parent = SCOPE.get();
        if (parent != null && parent.network == network && parent.updating == null) return original.get();
        Scope scope = new Scope(network, null);
        SCOPE.set(scope);
        boolean success = false;
        try {
            T result = original.get();
            success = true;
            return result;
        } finally {
            try { scope.finish(success); }
            finally { if (parent == null) SCOPE.remove(); else SCOPE.set(parent); }
        }
    }

    /** 普通合成根只在其所属 task 的整个 native update 正常返回后确认。 */
    public static boolean nativeUpdate(ICraftingTask task, INetwork network, Supplier<Boolean> original) {
        if (!marked(task)) return original.get();
        if (!beforeNativeUpdate(task, network)) return false;
        Claim claim = claim(task);
        Scope parent = SCOPE.get();
        Scope scope = new Scope(network, claim);
        SCOPE.set(scope);
        try {
            boolean done = original.get();
            scope.finish(true);
            if (done) claim.nativeFinished();
            return done;
        } catch (RuntimeException | LinkageError failure) {
            scope.finish(false);
            claim.freeze("原生 update 抛出异常");
            return false;
        } finally {
            if (parent == null) SCOPE.remove(); else SCOPE.set(parent);
        }
    }

    /** 未证实归属的直接原生加工回调仍维持原生去向，不进入本单实收。 */
    public static int trackedItem(ICraftingTask task, int amount, Supplier<Integer> original) {
        if (!marked(task)) return original.get();
        Claim claim = claim(task);
        if (claim == null || claim.unknown || claim.cancelRequested || !claim.registered) return amount;
        try { return original.get(); }
        catch (RuntimeException | LinkageError failure) {
            claim.freeze("原生加工回件结果不明");
            throw failure;
        }
    }

    /** 唯一两个物品根网络写回调用点才允许调用；返回本单认领数量。 */
    public static int captureRoot(ICraftingTask task, INetwork network, ItemStack stack, int amount, Action action) {
        if (action != Action.PERFORM || amount <= 0 || !marked(task)) return 0;
        Claim claim = claim(task);
        Scope scope = SCOPE.get();
        if (claim == null || scope == null || scope.network != network || !claim.owns(task, network)
                || scope.updating != null && scope.updating != claim || !claim.registered
                || claim.cancelRequested || claim.unknown || !claim.key.target().equals(PatternTarget.of(stack))) return 0;
        return scope.claim(claim, stack, amount);
    }

    /** Native UI / 父单取消均经实际 onCancelled；执行到一半出错时禁止重放整盘。 */
    public static void nativeCancel(ICraftingTask task, INetwork network, Runnable original) {
        if (!marked(task)) {
            original.run();
            return;
        }
        Claim claim = claim(task);
        if (claim == null || !claim.owns(task, network) || !claim.registered
                || claim.unknown || claim.cancelAttempted || claim.cancelled) return;
        claim.cancelRequested = true;
        claim.cancelAttempted = true;
        claim.changed();
        Cancellation previous = CANCELLING.get();
        CANCELLING.set(new Cancellation(task, network, claim));
        try {
            original.run();
            if (claim.unknown) { claim.journal.persist(claim.server); return; }
            claim.cancelled = true;
            claim.redirectHeld();
            // 成功返库的部分不在托管中；先确保真实拒收物可追溯，再允许管理器删除任务。
            if (!claim.journal.persist(claim.server)) claim.freeze("取消拒收物存档失败");
            else claim.scheduleRefund();
        } catch (RuntimeException | LinkageError failure) {
            // 若同步取消中途已冻结，仍要持久确认其后真实形成的拒收余量。
            if (claim.freezeEvidence("原生取消返库结果不明") || claim.journal.isDirty()) {
                claim.journal.persist(claim.server);
            }
        } finally {
            if (previous == null) CANCELLING.remove(); else CANCELLING.set(previous);
        }
    }

    /** 只接受此前已证明归属的 onCancelled 同步调用栈；失联后的回执仍归旧任务且保持 UNKNOWN。 */
    @Nullable private static Claim cancellationClaim(ICraftingTask task, INetwork network) {
        Cancellation active = CANCELLING.get();
        if (active == null || active.task() != task || active.network() != network) return null;
        Claim claim = active.claim();
        if (!claim.cancelAttempted) return null;
        if (!claim.unknown && !claim.owns(task, network)) claim.freezeEvidence("原生取消期间原网身份失联");
        return claim;
    }

    public static void rejectedItem(ICraftingTask task, INetwork network, ItemStack offered, int sent,
                                    ItemStack remainder) {
        Claim claim = cancellationClaim(task, network);
        if (claim == null) return;
        if (!remainder.isEmpty()) {
            claim.refundItems.add(remainder.copy());
            if (remainder.getCount() > sent || !Objects.equals(PatternTarget.of(offered), PatternTarget.of(remainder))) {
                claim.freeze("原生物品退款余量不合法");
            }
            claim.changed();
        }
    }

    public static void rejectedFluid(ICraftingTask task, INetwork network, FluidStack offered, int sent,
                                     FluidStack remainder) {
        Claim claim = cancellationClaim(task, network);
        if (claim == null) return;
        if (!remainder.isEmpty()) {
            claim.refundFluids.add(remainder.copy());
            if (remainder.getAmount() > sent || offered.getFluid() != remainder.getFluid()
                    || !Objects.equals(offered.getTag(), remainder.getTag())) claim.freeze("原生流体退款余量不合法");
            claim.changed();
        }
    }

    /** 记录确实随原生网络序列化的本单任务，不另行枚举原生任务表。 */
    public static CompoundTag serializeNetwork(INetwork network, Supplier<CompoundTag> original) {
        Registry registry = REGISTRY.get();
        if (registry == null || registry.stopEpoch == null || !registry.stoppingDisks.containsKey(network)) {
            return original.get();
        }
        INetwork previous = SERIALIZING.get();
        SERIALIZING.set(network);
        try { return original.get(); }
        finally { if (previous == null) SERIALIZING.remove(); else SERIALIZING.set(previous); }
    }

    public static void recordNetworkCheckpoint(INetwork network, @Nullable UUID checkpoint) {
        Registry registry = REGISTRY.get();
        if (registry != null && checkpoint != null && checkpoint.equals(registry.stopEpoch)
                && registry.stoppingDisks.containsKey(network) && network instanceof PatternNetworkIdentity identity
                && identity.rsi$patternAnchor() != null) registry.writtenNetworks.add(identity.rsi$patternAnchor());
    }

    public static void recordTaskCheckpoint(ICraftingTask task, INetwork network, CompoundTag actual) {
        if (SERIALIZING.get() != network) return;
        Registry registry = REGISTRY.get();
        Claim claim = registry == null ? null : registry.stoppingTasks.get(task);
        if (claim != null && claim.checkpointNetwork == network && claim.checkpoint != null && !claim.unknown) {
            claim.nativeCheckpoint = actual.copy();
            claim.changed();
        }
    }

    // server stopping 的监听在普通父任务退料/终止之后注册。
    private static final Map<MinecraftServer, Registry> STOPPING = new ConcurrentHashMap<>();

    public static void beginNormalStop(MinecraftServer server) {
        Registry registry = REGISTRY.get();
        if (registry == null || !server.isSameThread()) return;
        if (registry.anchors.isEmpty()) { REGISTRY.remove(); return; }
        registry.stopEpoch = UUID.randomUUID();
        registry.stoppingJournal = OwnedPatternJournal.get(server);
        STOPPING.put(server, registry);
        Set<INetwork> targets = Collections.newSetFromMap(new IdentityHashMap<>());
        targets.addAll(registry.networks.keySet());
        for (var entry : registry.anchors.entrySet()) {
            if (!registry.stoppingJournal.hasUnopenedCheckpoint(entry.getKey())
                    && registry.stoppingJournal.hasAnchoredEscrow(entry.getKey())) targets.add(entry.getValue());
        }
        // 父任务退料已完成且新受保护归墟操作被 stopEpoch 禁止。只冻结涉及实际归属的薄盘身份。
        Set<PatternDisk> disks = new HashSet<>();
        for (INetwork network : targets) {
            if (network instanceof PatternNetworkIdentity identity && identity.rsi$patternAnchor() != null) {
                disks.addAll(registry.unifiedTouched.getOrDefault(identity.rsi$patternAnchor(), Set.of()));
            }
        }
        registry.stoppingUnified = UnifiedDiskManager.capturePatternCheckpoints(server, disks);
        for (INetwork network : targets) {
            if (!(network instanceof PatternNetworkIdentity identity)
                    || identity.rsi$patternAnchor() == null || registry.conflicts.contains(identity.rsi$patternAnchor())
                    || !(network.getLevel() instanceof ServerLevel level)) continue;
            Object disk;
            Object manager;
            try {
                disk = API.instance().getStorageDiskManager(level);
                manager = API.instance().getNetworkManager(level);
            }
            catch (RuntimeException | LinkageError failure) { freezeNetworkClaims(registry, network); continue; }
            if (!(disk instanceof PatternVerifiedSave proof) || !(manager instanceof PatternVerifiedSave networks)) continue;
            proof.rsi$requirePatternSave();
            networks.rsi$requirePatternSave();
            registry.stoppingManagers.put(network, networks);
            registry.stoppingDisks.put(network, proof);
            identity.rsi$setPatternCheckpoint(registry.stopEpoch);
            for (Claim claim : List.copyOf(registry.networks.getOrDefault(network, Set.of()))) {
                if (claim.unknown || !claim.parentDone || claim.moving || !claim.startReturned || claim.aborted) continue;
                claim.cancelRequested = true;
                claim.checkpoint = registry.stopEpoch;
                claim.checkpointNetwork = network;
                claim.checkpointNativeRequired = claim.task != null;
                if (claim.task != null && network.getCraftingManager().getTask(claim.taskId()) != claim.task) {
                    // 待入队仍不在原生任务存档中。保留可核对证据，不复活或推测已注册。
                    claim.freeze("正常关闭时原生任务尚未进入可持久登记");
                    continue;
                }
                registry.stoppingClaims.add(claim);
                if (claim.task != null) registry.stoppingTasks.put(claim.task, claim);
                claim.changed();
            }
        }
    }

    /** 只有实际原生网络保存、任务快照及RS盘校验写都获得回执，才建立可消费的正常关闭凭据。 */
    public static void finishNormalStop(MinecraftServer server) {
        Registry registry = STOPPING.remove(server);
        try {
            if (registry != null && registry.stoppingJournal != null) finishVerifiedStop(server, registry);
        } finally {
            UnifiedDiskManager.releasePatternStopWitness(server);
            REGISTRY.remove();
            SERIALIZING.remove();
            SCOPE.remove();
            CANCELLING.remove();
        }
    }

    private static void finishVerifiedStop(MinecraftServer server, Registry registry) {
        Set<UUID> verified = new HashSet<>();
        Map<UUID, List<PatternCheckpoint>> unifiedByAnchor = new HashMap<>();
        // 不依赖归墟 ServerStopped 监听先后。每个独立盘只做一次实际 current+页面验证。
        Set<PatternDisk> verifiedDisks = new HashSet<>();
        long unifiedStarted = System.nanoTime();
        for (var entry : registry.stoppingUnified.entrySet()) {
            if (UnifiedDiskManager.verifyPatternCheckpoints(server, List.of(entry.getValue()), true)) {
                verifiedDisks.add(entry.getKey());
            }
        }
        long unifiedMillis = (System.nanoTime() - unifiedStarted) / 1_000_000L;
        for (INetwork network : registry.stoppingDisks.keySet()) {
            if (!(network instanceof PatternNetworkIdentity identity) || identity.rsi$patternAnchor() == null) continue;
            UUID anchor = identity.rsi$patternAnchor();
            Set<PatternDisk> needed = registry.unifiedTouched.getOrDefault(anchor, Set.of());
            if (registry.unifiedProofOverflow.contains(anchor) || !verifiedDisks.containsAll(needed)) continue;
            unifiedByAnchor.put(anchor, needed.stream().map(registry.stoppingUnified::get).toList());
        }
        int eligible = 0;
        for (Claim claim : registry.stoppingClaims) {
            PatternVerifiedSave storage = registry.stoppingDisks.get(claim.checkpointNetwork);
            claim.checkpointUnifiedRequired = !registry.unifiedTouched.getOrDefault(claim.lifetime, Set.of()).isEmpty()
                    || registry.unifiedProofOverflow.contains(claim.lifetime);
            claim.checkpointReady = !claim.unknown && claim.parentDone && !claim.moving
                    && unifiedByAnchor.containsKey(claim.lifetime)
                    && registry.writtenNetworks.contains(claim.lifetime)
                    && storage != null && storage.rsi$patternSaveVerified()
                    && registry.stoppingManagers.get(claim.checkpointNetwork).rsi$patternSaveVerified()
                    && (!claim.checkpointNativeRequired || claim.nativeCheckpoint != null);
            if (!claim.checkpointReady) claim.freeze(unifiedByAnchor.containsKey(claim.lifetime)
                    ? "正常关闭未取得全部真实保存凭据" : "正常关闭未取得归墟盘当前检查点凭据");
            else eligible++;
            claim.changed();
        }
        for (var entry : registry.stoppingDisks.entrySet()) {
            if (entry.getKey() instanceof PatternNetworkIdentity identity
                    && identity.rsi$patternAnchor() != null && registry.writtenNetworks.contains(identity.rsi$patternAnchor())
                    && unifiedByAnchor.containsKey(identity.rsi$patternAnchor())
                    && entry.getValue().rsi$patternSaveVerified()
                    && registry.stoppingManagers.get(entry.getKey()).rsi$patternSaveVerified()) {
                verified.add(identity.rsi$patternAnchor());
                registry.stoppingJournal.checkpointEscrow(identity.rsi$patternAnchor(), registry.runtime, registry.stopEpoch,
                        !unifiedByAnchor.get(identity.rsi$patternAnchor()).isEmpty());
            }
        }
        registry.stoppingJournal.sealCleanCheckpoint(server, verified, registry.stopEpoch, unifiedByAnchor);
        RsiCore.LOGGER.info("[RSI-Pattern] 正常关闭归属凭据：候选={}，可结算={}，实际网络保存={}，归墟校验={}/{}，归墟核验毫秒={}",
                registry.stoppingClaims.size(), eligible, registry.writtenNetworks.size(), verifiedDisks.size(),
                registry.stoppingUnified.size(), unifiedMillis);
    }

    @Nullable private static UUID recoveryEpoch(INetwork network, OwnedPatternJournal journal, MinecraftServer server) {
        if (!(network instanceof PatternNetworkIdentity identity) || !registerAnchor(network, identity.rsi$patternAnchor())) return null;
        UUID anchor = identity.rsi$patternAnchor();
        UUID accepted = journal.openRecovery(server, anchor, identity.rsi$patternCheckpoint());
        if (accepted == null) return null;
        rememberUnifiedRecovery(registry(), anchor, journal.acceptedUnifiedCheckpoints(anchor));
        return accepted;
    }

    /** 已有同一任务和实际正常保存证据才重挂取消责任；从未调用 create/start，也不恢复父图。 */
    @Nullable private static Claim recoverNative(ICraftingTask task, INetwork network) {
        if (!(task instanceof OwnedPatternMarker marker) || !(network instanceof PatternNetworkIdentity identity)
                || marker.rsi$patternOwner() == null || marker.rsi$patternParent() == null
                || !Objects.equals(marker.rsi$patternNetwork(), identity.rsi$patternAnchor())
                || network.getLevel() == null || network.getCraftingManager().getTask(task.getId()) != task) return null;
        var server = network.getLevel().getServer();
        if (server == null || !server.isSameThread()) return null;
        var journal = OwnedPatternJournal.get(server);
        UUID epoch = recoveryEpoch(network, journal, server);
        if (epoch == null) return null;
        CompoundTag saved = journal.recoveryRecord(task.getId(), identity.rsi$patternAnchor(), epoch);
        if (saved == null || saved.getBoolean("cancelled") || saved.getBoolean("nativeCompleted")
                || !saved.hasUUID("nonce") || !saved.hasUUID("owner") || !saved.hasUUID("parent")
                || !marker.rsi$patternNonce().equals(saved.getUUID("nonce"))
                || !marker.rsi$patternOwner().equals(saved.getUUID("owner"))
                || !marker.rsi$patternParent().equals(saved.getUUID("parent"))
                || !saved.contains("nativeCheckpoint", Tag.TAG_COMPOUND)) return null;
        try {
            // 读取本方当前实际任务的标准 v6 快照，与实际正常保存时的同一任务快照逐字段核对。
            if (!NativePatternCheckpoint.matches(saved.getCompound("nativeCheckpoint"), task.writeToNbt(new CompoundTag()))) {
                RsiCore.LOGGER.warn("[RSI-Pattern] 已保存任务自身状态不一致，等待核对: {}", task.getId());
                return null;
            }
            Claim restored = restoreClaim(saved, task, network, server, journal);
            if (restored == null) return null;
            if (!journal.reattach(restored.taskId(), restored.key.owner(), restored.key.nonce(),
                    restored::save, restored::receiptTag)) return null;
            registerLive(restored);
            return restored;
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.warn("[RSI-Pattern] 已保存原生任务仍待核对：{}", task.getId(), failure);
            return null;
        }
    }

    /** 无活动原生任务的真实拒收实物只能在原网正常凭据一致时恢复原网托管。 */
    private static void recoverEscrow(INetwork network) {
        if (!(network instanceof PatternNetworkIdentity identity) || identity.rsi$patternAnchor() == null
                || network.getLevel() == null) return;
        Registry registry = registry();
        if (!registerAnchor(network, identity.rsi$patternAnchor()) || !registry.recoveryChecked.add(network)) return;
        MinecraftServer server = network.getLevel().getServer();
        if (server == null || !server.isSameThread()) return;
        var journal = OwnedPatternJournal.get(server);
        UUID epoch = recoveryEpoch(network, journal, server);
        if (epoch == null) return;
        for (UUID taskId : journal.recoveryTasks(identity.rsi$patternAnchor())) {
            CompoundTag saved = journal.recoveryRecord(taskId, identity.rsi$patternAnchor(), epoch);
            if (saved == null || !saved.getBoolean("cancelled") && !saved.getBoolean("nativeCompleted")
                    || network.getCraftingManager().getTask(taskId) != null) continue;
            try {
                Claim restored = restoreClaim(saved, null, network, server, journal);
                if (restored == null || !journal.reattach(taskId, restored.key.owner(), restored.key.nonce(),
                        restored::save, restored::receiptTag)) continue;
                registerLive(restored);
                restored.scheduleRefund();
                restored.retireIfSettled();
            } catch (RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.warn("[RSI-Pattern] 已保存原网实物仍待核对：{}", taskId, failure);
            }
        }
    }

    @Nullable private static Claim restoreClaim(CompoundTag saved, @Nullable ICraftingTask task, INetwork network,
                                                MinecraftServer server, OwnedPatternJournal journal) {
        if (!saved.getBoolean("parentDone") || saved.getBoolean("moving")
                || !saved.getBoolean("startReturned") || saved.getBoolean("aborted")) return null;
        StorageReference reference = StorageReferenceCodec.decode(saved.getCompound("network")).orElseThrow();
        if (!reference.equals(RefinedStorageReference.fromNetwork(network))) return null;
        ItemStack target = readItem(saved.getCompound("target"), 1);
        var key = new OwnerKey(saved.getUUID("owner"), saved.getUUID("parent"), saved.getUUID("nonce"), reference,
                Objects.requireNonNull(PatternTarget.of(target)), saved.getInt("quantity"));
        if (task != null && (!key.target().equals(PatternTarget.of(task.getRequested().getItem()))
                || task.getQuantity() != key.quantity())) return null;
        Claim restored = new Claim(key, task, saved.getUUID("task"), saved.getUUID("lifetime"), network, server, journal);
        restored.startAttempted = true;
        restored.startReturned = true;
        restored.registered = task != null || saved.getBoolean("registered");
        restored.cancelRequested = true; // 只结算，不续父图。
        restored.cancelled = saved.getBoolean("cancelled");
        restored.nativeCompleted = saved.getBoolean("nativeCompleted");
        restored.parentDone = true;
        restored.refundManual = saved.getBoolean("refundManual");
        restored.checkpointUnifiedRequired = saved.getBoolean("checkpointUnifiedRequired");
        restored.preferFluidRefund = saved.getBoolean("preferFluidRefund");
        restored.confirmed = saved.getInt("confirmed");
        restored.published = saved.getInt("published");
        restored.returnedPublished = saved.getInt("returned");
        if (restored.confirmed < 0 || restored.confirmed > key.quantity() || restored.published < 0
                || restored.published > restored.confirmed || restored.returnedPublished < 0
                || restored.returnedPublished > restored.published) return null;
        for (Tag raw : saved.getList("held", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            restored.refundItems.add(readItem(entry.getCompound("stack"), entry.getInt("amount")));
        }
        for (Tag raw : saved.getList("refundItems", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            restored.refundItems.add(readItem(entry.getCompound("stack"), entry.getInt("amount")));
        }
        for (Tag raw : saved.getList("refundFluids", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            FluidStack fluid = FluidStack.loadFluidStackFromNBT(entry.copy());
            if (fluid.isEmpty() || fluid.getAmount() != entry.getInt("Amount")) return null;
            fluid.setTag(entry.contains("Tag", Tag.TAG_COMPOUND) ? entry.getCompound("Tag").copy() : null);
            restored.refundFluids.add(fluid);
        }
        return restored;
    }

    private static ItemStack readItem(CompoundTag raw, int amount) {
        ItemStack stack = ItemStack.of(raw.copy());
        if (stack.isEmpty() || amount <= 0) throw new IllegalArgumentException("持久实物无法准确解析");
        stack.setTag(raw.contains("tag", Tag.TAG_COMPOUND) ? raw.getCompound("tag").copy() : null);
        stack.setCount(amount);
        return stack;
    }


    /** 绑定网络的实际退款每 tick 最多尝试一个分片，不访问玩家背包或其它网络。 */
    public static void tickRefunds(INetwork network) {
        if (!(network instanceof PatternNetworkIdentity identity) || identity.rsi$patternAnchor() == null
                || network.getLevel() == null || !network.canRun()) return;
        recoverEscrow(network);
        Registry registry = registry();
        if (registry.stopEpoch != null || !registerAnchor(network, identity.rsi$patternAnchor())) return;
        ArrayDeque<Claim> queue = registry.refunds.get(network);
        MinecraftServer server = network.getLevel().getServer();
        if (server == null) return;
        // 两种专属实际托管轮转；每网每tick至多一次真实退回。
        if ((queue == null || queue.isEmpty() || (server.getTickCount() & 1) != 0)
                && retryParentEscrow(server, registry, network, identity.rsi$patternAnchor())) return;
        if (queue == null || queue.isEmpty()) return;
        Claim claim = queue.removeFirst();
        claim.refundQueued = false;
        claim.retryRefund();
        claim.scheduleRefund();
        if (queue.isEmpty()) registry.refunds.remove(network, queue);
    }

    private static boolean retryParentEscrow(MinecraftServer server, Registry registry, INetwork network, UUID anchor) {
        var journal = OwnedPatternJournal.get(server);
        if (!journal.hasAnchoredEscrow(anchor)
                || server.getTickCount() < registry.escrowRefillTick.getOrDefault(anchor, 0)) return false;
        UUID checkpoint = recoveryEpoch(network, journal, server);
        CompoundTag entry = journal.nextEscrow(anchor, registry.runtime, checkpoint);
        if (entry == null) return false;
        int accepted = 0;
        boolean unknown = false;
        try {
            if (!RefinedStorageReference.fromNetwork(network).equals(StorageReferenceCodec.decode(
                    entry.getCompound("network")).orElseThrow())) throw new IllegalStateException("已保存原网不匹配");
            ItemStack actual = readItem(entry.getCompound("stack"), entry.getInt("amount"));
            if (FluidTokenItem.isToken(actual) || actual.getTag() != null && actual.getTag().isEmpty()) {
                journal.sealKnownEscrow(anchor, entry.getUUID("receipt"), "原始身份暂无法安全归还");
                return true;
            }
            ItemStack offered = actual.copy();
            ItemStack rest = NativePatternWriteFence.item(network, offered, offered.getCount(), Action.PERFORM,
                    OwnedPatternTasks::noteUnifiedDiskUse,
                    () -> InternalStorageWrite.run(() -> network.insertItem(offered, offered.getCount(), Action.PERFORM)));
            if (!rest.isEmpty() && (rest.getCount() > actual.getCount()
                    || !Objects.equals(PatternTarget.of(rest), PatternTarget.of(actual)))) {
                throw new IllegalStateException("原网真实退款回执无效");
            }
            accepted = actual.getCount() - rest.getCount();
        } catch (RuntimeException | LinkageError failure) {
            unknown = true;
            RsiCore.LOGGER.warn("[RSI-Pattern] 原网专属托管恢复结果不明: {}", entry.getUUID("receipt"), failure);
        }
        journal.finishEscrow(anchor, entry.getUUID("receipt"), accepted, unknown);
        registry.escrowRefillTick.put(anchor, server.getTickCount() + (accepted > 0 && !unknown ? 1 : 20));
        return true;
    }

    /** 原网实例卸载：不能以同坐标重新授权新网的退款。 */
    public static void networkRemoved(INetwork network) {
        Registry registry = REGISTRY.get();
        if (registry == null) return;
        Set<Claim> claims = registry.networks.remove(network);
        Claim frozen = null;
        if (claims != null) for (Claim claim : List.copyOf(claims)) {
            if (!claim.settled() && (registry.stopEpoch == null || !registry.stopEpoch.equals(claim.checkpoint))) {
                claim.freezeEvidence("原网络实例已失联");
            }
            claim.unregisterNative();
            claim.network = null;
            claim.manager = null;
            claim.refundQueued = false;
            claim.changed();
            if (claim.unknown) {
                // 未知归属禁止恢复或重派，只保存纯 NBT；不能让账本继续持有已卸载的网络对象。
                try {
                    claim.detached = claim.journal.detach(claim.taskId, claim.key.nonce());
                } catch (RuntimeException | LinkageError failure) {
                    // 无法生成快照时保留原记录（网络引用已断开）、脏标记及重试机会。
                    RsiCore.LOGGER.warn("[RSI-Pattern] 失联归属暂不能转存: {}", claim.taskId, failure);
                }
                frozen = claim;
            }
        }
        // 同一服务器的卸载回调只需一次全量持久确认；未知记录已经在内存全部冻结。
        if (frozen != null) frozen.journal.persist(frozen.server);
        registry.refunds.remove(network);
        registry.recoveryChecked.remove(network);
        if (network instanceof PatternNetworkIdentity identity) {
            registry.anchors.remove(identity.rsi$patternAnchor(), network);
        }
    }

    public static final class Claim {
        private final OwnerKey key;
        private final UUID taskId;
        private final UUID lifetime;
        private final MinecraftServer server;
        private final OwnedPatternJournal journal;
        @Nullable private INetwork network;
        @Nullable private ICraftingTask task;
        @Nullable private Object manager;
        private final ArrayDeque<ItemStack> held = new ArrayDeque<>();
        private final ArrayDeque<ItemStack> refundItems = new ArrayDeque<>();
        private final ArrayDeque<FluidStack> refundFluids = new ArrayDeque<>();
        private boolean startAttempted, startReturned, registered;
        private boolean cancelRequested, cancelEnqueued, cancelAttempted, cancelled, nativeCompleted, unknown, aborted;
        private boolean moving, refundQueued, detached, parentDone, refundManual;
        private boolean preferFluidRefund;
        @Nullable private UUID checkpoint;
        @Nullable private CompoundTag nativeCheckpoint;
        private boolean checkpointReady, checkpointNativeRequired, checkpointUnifiedRequired;
        @Nullable private INetwork checkpointNetwork;
        @Nullable private CompoundTag nativeEvidence;
        @Nullable private CompoundTag sourceEvidence;
        @Nullable private ListTag additionalSourceEvidence;
        private int confirmed, published, returnedPublished;
        private int retryTick;
        private long updated = System.currentTimeMillis();
        private String detail = "";

        private Claim(OwnerKey key, @Nullable ICraftingTask task, UUID taskId, UUID lifetime,
                      INetwork network, MinecraftServer server, OwnedPatternJournal journal) {
            this.key = key; this.task = task; this.taskId = taskId; this.lifetime = lifetime;
            this.network = network; this.manager = network.getCraftingManager();
            this.server = server; this.journal = journal;
        }

        public OwnerKey key() { return key; }
        public UUID taskId() { return taskId; }
        public int quantity() { return key.quantity(); }
        public int confirmed() { return confirmed; }
        public int published() { return published; }
        public boolean isRegistered() { return registered; }
        public boolean cancelRequested() { return cancelRequested; }
        public boolean cancelEnqueued() { return cancelEnqueued; }
        public boolean nativeCompleted() { return nativeCompleted; }
        public boolean unknown() { return unknown; }
        public boolean cancelled() { return cancelled || aborted; }
        private CompoundTag receiptTag() {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("task", taskId);
            tag.putInt("confirmed", confirmed); tag.putInt("published", published);
            tag.putBoolean("registered", registered); tag.putBoolean("nativeCompleted", nativeCompleted);
            tag.putBoolean("cancelled", cancelled()); tag.putBoolean("unknown", unknown);
            tag.putBoolean("refundManual", refundManual);
            tag.putBoolean("refundPending", !refundItems.isEmpty() || !refundFluids.isEmpty());
            return tag;
        }
        public boolean hasPending() { return !unknown && !cancelRequested && !cancelled && !held.isEmpty(); }

        public boolean markCancelEnqueued() {
            requireThread();
            if (cancelEnqueued || !canCancel(this)) return false;
            cancelEnqueued = true;
            changed();
            return true;
        }

        public void cancelThrew() { requireThread(); freeze("原生取消入队结果不明"); }

        private void requireThread() {
            if (!server.isSameThread()) throw new IllegalStateException("原生归属只允许服务器线程操作");
        }

        private boolean owns(ICraftingTask candidate, INetwork net) {
            return candidate != null && net != null && task == candidate && network == net
                    && matchesAnchor(net, lifetime) && net.getCraftingManager() == manager
                    && REGISTRY.get() != null && REGISTRY.get().anchors.get(lifetime) == net
                    && !REGISTRY.get().conflicts.contains(lifetime) && candidate instanceof OwnedPatternMarker marker
                    && key.nonce().equals(marker.rsi$patternNonce())
                    && key.owner().equals(marker.rsi$patternOwner()) && key.parent().equals(marker.rsi$patternParent())
                    && lifetime.equals(marker.rsi$patternNetwork());
        }

        public boolean markStartAttempted() {
            requireThread();
            if (startAttempted || unknown || aborted || cancelRequested) return false;
            startAttempted = true;
            changed();
            if (!journal.persist(server)) { freeze("启动意图存档失败"); return false; }
            return true;
        }

        public void abortBeforeStart() {
            requireThread();
            if (startAttempted || aborted) return;
            aborted = true;
            changed();
            unregisterNative();
            retireIfSettled();
        }

        public void startReturned(boolean fullInitialExtraction) {
            requireThread();
            if (!startAttempted || startReturned || unknown) return;
            startReturned = true;
            if (!fullInitialExtraction) cancelRequested = true;
            changed();
        }

        public void startThrew() { startThrew(null); }

        /** 原生源回执异常仅保留对账证据，永远不自动生成可退款物。 */
        public void startThrew(@Nullable CompoundTag observedEvidence) {
            requireThread();
            if (observedEvidence != null) {
                if (sourceEvidence == null) {
                    sourceEvidence = observedEvidence.copy();
                    changed();
                } else if (!sourceEvidence.equals(observedEvidence)
                        && (additionalSourceEvidence == null || !additionalSourceEvidence.contains(observedEvidence))) {
                    if (additionalSourceEvidence == null) additionalSourceEvidence = new ListTag();
                    additionalSourceEvidence.add(observedEvidence.copy());
                    changed();
                }
            }
            // 先固定新增证据再落盘。首次失败仍保留原有第二次写入机会，成功就不再重复。
            boolean newlyFrozen = freezeEvidence("原生 start 结果不明");
            if (journal.isDirty() && !journal.persist(server) && newlyFrozen) journal.persist(server);
        }

        /** 已经记录可能尝试的副作用时，保守封存，绝不释放原 UUID 的安全栅栏。 */
        public void abortBeforeEffect() {
            requireThread();
            if (startAttempted) startThrew();
            else abortBeforeStart();
        }

        public void registered() {
            requireThread();
            if (!startReturned || registered || unknown || network == null
                    || network.getCraftingManager().getTask(taskId) != task) return;
            registered = true;
            changed();
        }

        public void requestCancel() {
            requireThread();
            if (cancelRequested || aborted || unknown) return;
            cancelRequested = true;
            if (!startAttempted) { abortBeforeStart(); return; }
            if (nativeCompleted || cancelled) {
                redirectHeld();
                scheduleRefund();
            }
            changed();
        }

        public boolean publishNext(Consumer<ItemStack> publish) {
            requireThread();
            if (!hasPending() || moving) return false;
            ItemStack actual = held.peekFirst();
            if (actual == null || actual.isEmpty()) return false;
            moving = true;
            changed();
            try {
                publish.accept(actual.copy());
                held.removeFirst();
                published = Math.addExact(published, actual.getCount());
                changed();
                retireIfSettled();
                return true;
            } catch (RuntimeException | LinkageError failure) {
                freeze("父图接收实物结果不明");
                return false;
            } finally { moving = false; changed(); retireIfSettled(); }
        }

        private void nativeFinished() {
            nativeCompleted = true;
            if (confirmed != quantity() || cancelRequested) {
                cancelRequested = true;
                redirectHeld();
                scheduleRefund();
            }
            unregisterNative();
            changed();
            retireIfSettled();
        }

        private void redirectHeld() {
            while (!held.isEmpty()) refundItems.addLast(held.removeFirst());
        }

        private void scheduleRefund() {
            if (unknown || refundManual || refundQueued || network == null
                    || refundItems.isEmpty() && refundFluids.isEmpty()) return;
            Registry registry = REGISTRY.get();
            if (registry == null) return;
            refundQueued = true;
            registry.refunds.computeIfAbsent(network, ignored -> new ArrayDeque<>()).addLast(this);
        }

        private void retryRefund() {
            if (unknown || moving || refundManual || network == null || !network.canRun() || server.getTickCount() < retryTick) return;
            Registry registry = REGISTRY.get();
            if (network.getCraftingManager() != manager || !matchesAnchor(network, lifetime) || registry == null
                    || registry.anchors.get(lifetime) != network || registry.conflicts.contains(lifetime)
                    || !key.network().equals(RefinedStorageReference.fromNetwork(network))) {
                freeze("原网活身份已变化"); return;
            }
            retryTick = server.getTickCount() + 20;
            try {
                ItemStack item = refundItems.peekFirst();
                if (item != null && (!preferFluidRefund || refundFluids.isEmpty())) {
                    preferFluidRefund = true;
                    if (item.getTag() != null && item.getTag().isEmpty()) {
                        refundManual = true; detail = "空标签原始实物待核对"; changed(); return;
                    }
                    ItemStack offered = item.copy();
                    moving = true; changed();
                    ItemStack rest = NativePatternWriteFence.item(network, offered, offered.getCount(), Action.PERFORM,
                            OwnedPatternTasks::noteUnifiedDiskUse,
                            () -> InternalStorageWrite.run(() -> network.insertItem(offered, offered.getCount(), Action.PERFORM)));
                    if (!rest.isEmpty() && (rest.getCount() > item.getCount()
                            || !Objects.equals(PatternTarget.of(rest), PatternTarget.of(item)))) {
                        freeze("原网退款物品回执不合法"); return;
                    }
                    if (rest.getCount() < item.getCount()) retryTick = server.getTickCount() + 1;
                    refundItems.removeFirst();
                    if (!rest.isEmpty()) refundItems.addLast(rest.copy());
                } else {
                    FluidStack fluid = refundFluids.peekFirst();
                    if (fluid == null) return;
                    preferFluidRefund = false;
                    if (fluid.getTag() != null && fluid.getTag().isEmpty()) {
                        refundManual = true; detail = "空标签原始流体待核对"; changed(); return;
                    }
                    FluidStack offered = fluid.copy();
                    moving = true; changed();
                    FluidStack rest = NativePatternWriteFence.fluid(network, offered, offered.getAmount(), Action.PERFORM,
                            OwnedPatternTasks::noteUnifiedDiskUse,
                            () -> InternalStorageWrite.run(() -> network.insertFluid(offered, offered.getAmount(), Action.PERFORM)));
                    if (!rest.isEmpty() && (rest.getAmount() > fluid.getAmount() || rest.getFluid() != fluid.getFluid()
                            || !Objects.equals(rest.getTag(), fluid.getTag()))) {
                        freeze("原网退款流体回执不合法"); return;
                    }
                    if (rest.getAmount() < fluid.getAmount()) retryTick = server.getTickCount() + 1;
                    refundFluids.removeFirst();
                    if (!rest.isEmpty()) refundFluids.addLast(rest.copy());
                }
                changed();

            } catch (RuntimeException | LinkageError failure) {
                freeze("原网退款真实写入结果不明");
            } finally {
                if (moving) { moving = false; changed(); }
                retireIfSettled();
            }
        }

        private void freeze(String reason) {
            if (freezeEvidence(reason)) journal.persist(server);
        }

        /** 捕获实际证据与冻结状态，批量卸载时由调用方统一持久确认。 */
        private boolean freezeEvidence(String reason) {
            if (unknown) return false;
            unknown = true;
            checkpointReady = false;
            detail = reason;
            if (task != null) {
                try { nativeEvidence = task.writeToNbt(new CompoundTag()); }
                catch (RuntimeException | LinkageError ignored) { /* 不猜测无法读取的私盘。 */ }
            }
            changed();
            RsiCore.LOGGER.warn("[RSI-Pattern] 自有原生任务 {} 暂停核对: {}", taskId, reason);
            return true;
        }

        private void changed() {
            updated = System.currentTimeMillis();
            if (detached && unknown) {
                // 卸载可能发生在原生同步回调中，后续实际异常回执也必须进入已封存记录。
                journal.refreshFrozen(taskId, key.nonce(), this::save);
            }
            journal.setDirty();
        }

        private void unregisterNative() {
            Registry registry = REGISTRY.get();
            if (registry != null && task != null && registry.tasks.remove(task, this)) {
                registry.tracked.computeIfPresent(network, (net, count) -> count <= 1 ? null : count - 1);
            }
            task = null;
        }

        private boolean settled() {
            return !unknown && !moving && (aborted || cancelled || nativeCompleted)
                    && held.isEmpty() && refundItems.isEmpty() && refundFluids.isEmpty();
        }

        private void retireIfSettled() {
            // 父任务仍可能取消并退还已交付但尚未消费的分片；父侧持有 Claim 时不能退休归属。
            if (!settled() || task != null || !parentDone && published != returnedPublished || detached) return;
            Registry registry = REGISTRY.get();
            if (registry != null && network != null) {
                Set<Claim> claims = registry.networks.get(network);
                if (claims != null) {
                    claims.remove(this);
                    if (claims.isEmpty()) registry.networks.remove(network);
                }
            }
            detached = true;
            journal.detach(taskId, key.nonce());
        }

        /** 父图正常终止且所有交付责任已转移，释放注册记录。 */
        public void parentSettled() {
            requireThread();
            parentDone = true;
            Registry registry = REGISTRY.get();
            if (registry != null) registry.origins.remove(key.parent());
            changed();
            retireIfSettled();
        }

        CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("task", taskId); tag.putUUID("owner", key.owner()); tag.putUUID("parent", key.parent());
            tag.putUUID("nonce", key.nonce()); tag.putUUID("lifetime", lifetime);
            tag.put("network", StorageReferenceCodec.encode(key.network()));
            ItemStack target = key.target().toStack();
            CompoundTag rawTarget = target.save(new CompoundTag());
            if (target.getTag() != null) rawTarget.put("tag", target.getTag().copy()); else rawTarget.remove("tag");
            tag.put("target", rawTarget);
            tag.putInt("quantity", quantity()); tag.putInt("confirmed", confirmed); tag.putInt("published", published);
            tag.putInt("returned", returnedPublished);
            tag.putBoolean("startAttempted", startAttempted); tag.putBoolean("startReturned", startReturned);
            tag.putBoolean("registered", registered); tag.putBoolean("cancelRequested", cancelRequested);
            tag.putBoolean("cancelEnqueued", cancelEnqueued); tag.putBoolean("cancelAttempted", cancelAttempted); tag.putBoolean("cancelled", cancelled);
            tag.putBoolean("nativeCompleted", nativeCompleted); tag.putBoolean("unknown", unknown);
            tag.putBoolean("aborted", aborted); tag.putBoolean("moving", moving);
            tag.putBoolean("parentDone", parentDone); tag.putBoolean("checkpointReady", checkpointReady);
            tag.putBoolean("checkpointUnifiedRequired", checkpointUnifiedRequired);
            tag.putBoolean("refundManual", refundManual);
            tag.putBoolean("preferFluidRefund", preferFluidRefund);
            if (checkpoint != null) tag.putUUID("checkpoint", checkpoint);
            if (nativeCheckpoint != null) tag.put("nativeCheckpoint", nativeCheckpoint.copy());
            tag.putBoolean("settled", detached && settled()); tag.putLong("updated", updated);
            tag.putString("detail", detail);
            if (nativeEvidence != null) tag.put("nativeEvidence", nativeEvidence.copy());
            if (sourceEvidence != null) tag.put("sourceEvidence", sourceEvidence.copy());
            if (additionalSourceEvidence != null) tag.put("additionalSourceEvidence", additionalSourceEvidence.copy());
            tag.put("held", items(held)); tag.put("refundItems", items(refundItems));
            ListTag fluids = new ListTag();
            refundFluids.forEach(stack -> fluids.add(stack.writeToNBT(new CompoundTag())));
            tag.put("refundFluids", fluids);
            return tag;
        }

        private static ListTag items(Iterable<ItemStack> stacks) {
            ListTag list = new ListTag();
            for (ItemStack stack : stacks) {
                CompoundTag entry = new CompoundTag();
                CompoundTag raw = stack.copyWithCount(1).save(new CompoundTag());
                if (stack.getTag() != null) raw.put("tag", stack.getTag().copy()); else raw.remove("tag");
                entry.put("stack", raw);
                entry.putInt("amount", stack.getCount());
                list.add(entry);
            }
            return list;
        }
    }
}
