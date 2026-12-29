package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageReferenceCodec;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.CraftingNode;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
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
    private static final class Registry {
        final Map<ICraftingTask, Claim> tasks = new IdentityHashMap<>();
        final Map<INetwork, Integer> tracked = new IdentityHashMap<>();
        final Map<INetwork, Set<Claim>> networks = new IdentityHashMap<>();
        final Map<INetwork, ArrayDeque<Claim>> refunds = new IdentityHashMap<>();
    }

    private OwnedPatternTasks() {}

    private static boolean marked(ICraftingTask task) {
        return task instanceof OwnedPatternMarker marker && marker.rsi$patternNonce() != null;
    }

    @Nullable private static Claim claim(ICraftingTask task) {
        Registry registry = REGISTRY.get();
        return registry == null ? null : registry.tasks.get(task);
    }

    /** 只接受原生适配器已重新计算并核准的标准 v6 任务；意图必须先落盘。 */
    @Nullable public static Claim prepare(OwnerKey key, ICraftingTask task, INetwork network) {
        if (!(network instanceof NativePatternHookMarker) || !NativePatternHookMarker.class.isAssignableFrom(CraftingNode.class)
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
        if (!(task instanceof OwnedPatternMarker marker) || marked(task) || !server.isSameThread()) return null;
        Claim claim = new Claim(key, task, network, server, journal);
        if (!journal.add(claim.taskId(), key.owner(), key.parent(), key.nonce(), claim::save, claim::receiptTag)) return null;
        if (!journal.persist(server)) {
            claim.abortBeforeStart();
            return null;
        }
        marker.rsi$setPatternNonce(key.nonce());
        Registry registry = REGISTRY.get();
        if (registry == null) {
            registry = new Registry();
            REGISTRY.set(registry);
        }
        registry.tasks.put(task, claim);
        registry.tracked.merge(network, 1, Integer::sum);
        registry.networks.computeIfAbsent(network, ignored ->
                Collections.newSetFromMap(new IdentityHashMap<>())).add(claim);
        return claim;
    }

    public static boolean matches(Claim claim, ICraftingTask task, INetwork network) {
        return claim != null && claim.owns(task, network);
    }

    /** updateTasks 在真实 active 登记后调用。无本功能标记时保持原语义。 */
    public static boolean beforeNativeUpdate(ICraftingTask task, INetwork network) {
        if (!marked(task)) return true;
        Claim claim = claim(task);
        if (claim == null || !claim.owns(task, network) || claim.unknown) return false;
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
        return claim != null && claim.owns(task, network) && claim.registered && !claim.unknown;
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
            for (var entry : outputs.entrySet()) {
                Claim claim = entry.getKey();
                Staged staged = entry.getValue();
                // 未能证明外层成功时，保留真实回件证据，但不让它进入父图。
                claim.held.addAll(staged.stacks);
                if (!success || claim.unknown) claim.freeze("根实物外层调用结果不明");
                else {
                    claim.confirmed = Math.addExact(claim.confirmed, staged.count);
                    claim.changed();
                }
            }
        }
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
        try {
            original.run();
            if (claim.unknown) { claim.journal.persist(claim.server); return; }
            claim.cancelled = true;
            claim.redirectHeld();
            // 成功返库的部分不在托管中；先确保真实拒收物可追溯，再允许管理器删除任务。
            if (!claim.journal.persist(claim.server)) claim.freeze("取消拒收物存档失败");
            else claim.scheduleRefund();
        } catch (RuntimeException | LinkageError failure) {
            claim.freeze("原生取消返库结果不明");
        }
    }

    public static void rejectedItem(ICraftingTask task, INetwork network, ItemStack offered, int sent,
                                    ItemStack remainder) {
        Claim claim = claim(task);
        if (claim == null || !claim.owns(task, network) || !claim.cancelAttempted) return;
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
        Claim claim = claim(task);
        if (claim == null || !claim.owns(task, network) || !claim.cancelAttempted) return;
        if (!remainder.isEmpty()) {
            claim.refundFluids.add(remainder.copy());
            if (remainder.getAmount() > sent || offered.getFluid() != remainder.getFluid()
                    || !Objects.equals(offered.getTag(), remainder.getTag())) claim.freeze("原生流体退款余量不合法");
            claim.changed();
        }
    }

    /** 绑定网络的实际退款每 tick 最多尝试一个分片，不访问玩家背包或其它网络。 */
    public static void tickRefunds(INetwork network) {
        Registry registry = REGISTRY.get();
        ArrayDeque<Claim> queue = registry == null ? null : registry.refunds.get(network);
        if (queue == null || queue.isEmpty() || !network.canRun()) return;
        Claim claim = queue.removeFirst();
        claim.refundQueued = false;
        claim.retryRefund();
        claim.scheduleRefund();
        if (queue.isEmpty()) registry.refunds.remove(network, queue);
    }

    /** 原网实例卸载：不能以同坐标重新授权新网的退款。 */
    public static void networkRemoved(INetwork network) {
        Registry registry = REGISTRY.get();
        Set<Claim> claims = registry == null ? null : registry.networks.remove(network);
        if (claims == null) return;
        for (Claim claim : List.copyOf(claims)) {
            if (!claim.settled()) claim.freeze("原网络实例已失联");
            claim.unregisterNative();
            claim.network = null;
            claim.refundQueued = false;
            claim.changed();
        }
        registry.refunds.remove(network);
    }

    public static final class Claim {
        private final OwnerKey key;
        private final UUID taskId;
        private final UUID lifetime = UUID.randomUUID();
        private final MinecraftServer server;
        private final OwnedPatternJournal journal;
        @Nullable private INetwork network;
        @Nullable private ICraftingTask task;
        private final Object manager;
        private final ArrayDeque<ItemStack> held = new ArrayDeque<>();
        private final ArrayDeque<ItemStack> refundItems = new ArrayDeque<>();
        private final ArrayDeque<FluidStack> refundFluids = new ArrayDeque<>();
        private boolean startAttempted, startReturned, registered;
        private boolean cancelRequested, cancelEnqueued, cancelAttempted, cancelled, nativeCompleted, unknown, aborted;
        private boolean moving, refundQueued, detached, parentDone;
        @Nullable private CompoundTag nativeEvidence;
        private int confirmed, published, returnedPublished;
        private int retryTick;
        private long updated = System.currentTimeMillis();
        private String detail = "";

        private Claim(OwnerKey key, ICraftingTask task, INetwork network,
                      MinecraftServer server, OwnedPatternJournal journal) {
            this.key = key; this.task = task; this.taskId = task.getId();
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
                    && net.getCraftingManager() == manager && candidate instanceof OwnedPatternMarker marker
                    && key.nonce().equals(marker.rsi$patternNonce());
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

        public void startThrew() { requireThread(); freeze("原生 start 结果不明"); }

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
            } finally { moving = false; }
        }

        /** 父账本在终止时仅移交仍实际持有的本组分片。 */
        public boolean returnPublished(ItemStack actual) {
            requireThread();
            if (detached || actual.isEmpty() || !key.target().equals(PatternTarget.of(actual))
                    || actual.getCount() > published - returnedPublished) return false;
            returnedPublished += actual.getCount();
            refundItems.add(actual.copy());
            changed();
            if (!unknown) scheduleRefund();
            return true;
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
            if (unknown || refundQueued || network == null
                    || refundItems.isEmpty() && refundFluids.isEmpty()) return;
            Registry registry = REGISTRY.get();
            if (registry == null) return;
            refundQueued = true;
            registry.refunds.computeIfAbsent(network, ignored -> new ArrayDeque<>()).addLast(this);
        }

        private void retryRefund() {
            if (unknown || network == null || !network.canRun() || server.getTickCount() < retryTick) return;
            if (network.getCraftingManager() != manager) { freeze("原网管理器实例已变化"); return; }
            retryTick = server.getTickCount() + 20;
            try {
                ItemStack item = refundItems.peekFirst();
                if (item != null) {
                    ItemStack rest = InternalStorageWrite.run(() ->
                            network.insertItem(item.copy(), item.getCount(), Action.PERFORM));
                    if (!rest.isEmpty() && (rest.getCount() > item.getCount()
                            || !Objects.equals(PatternTarget.of(rest), PatternTarget.of(item)))) {
                        freeze("原网退款物品回执不合法"); return;
                    }
                    refundItems.removeFirst();
                    if (!rest.isEmpty()) refundItems.addFirst(rest.copy());
                } else {
                    FluidStack fluid = refundFluids.peekFirst();
                    if (fluid == null) return;
                    FluidStack rest = InternalStorageWrite.run(() ->
                            network.insertFluid(fluid.copy(), fluid.getAmount(), Action.PERFORM));
                    if (!rest.isEmpty() && (rest.getAmount() > fluid.getAmount() || rest.getFluid() != fluid.getFluid()
                            || !Objects.equals(rest.getTag(), fluid.getTag()))) {
                        freeze("原网退款流体回执不合法"); return;
                    }
                    refundFluids.removeFirst();
                    if (!rest.isEmpty()) refundFluids.addFirst(rest.copy());
                }
                changed();
                retireIfSettled();
            } catch (RuntimeException | LinkageError failure) {
                freeze("原网退款真实写入结果不明");
            }
        }

        private void freeze(String reason) {
            if (!unknown) {
                unknown = true;
                detail = reason;
                if (task != null) {
                    try { nativeEvidence = task.writeToNbt(new CompoundTag()); }
                    catch (RuntimeException | LinkageError ignored) { /* 不猜测无法读取的私盘。 */ }
                }
                changed();
                RsiCore.LOGGER.warn("[RSI-Pattern] 自有原生任务 {} 暂停核对: {}", taskId, reason);
            }
        }

        private void changed() {
            updated = System.currentTimeMillis();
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
            return !unknown && (aborted || cancelled || nativeCompleted)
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

        /** 父图正常终止且所有交付责任已转移，释放注册记录；取消须先 returnPublished。 */
        public void parentSettled() {
            requireThread();
            parentDone = true;
            changed();
            retireIfSettled();
        }

        CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("task", taskId); tag.putUUID("owner", key.owner()); tag.putUUID("parent", key.parent());
            tag.putUUID("nonce", key.nonce()); tag.putUUID("lifetime", lifetime);
            tag.put("network", StorageReferenceCodec.encode(key.network()));
            tag.put("target", key.target().toStack().save(new CompoundTag()));
            tag.putInt("quantity", quantity()); tag.putInt("confirmed", confirmed); tag.putInt("published", published);
            tag.putInt("returned", returnedPublished);
            tag.putBoolean("startAttempted", startAttempted); tag.putBoolean("startReturned", startReturned);
            tag.putBoolean("registered", registered); tag.putBoolean("cancelRequested", cancelRequested);
            tag.putBoolean("cancelEnqueued", cancelEnqueued); tag.putBoolean("cancelAttempted", cancelAttempted); tag.putBoolean("cancelled", cancelled);
            tag.putBoolean("nativeCompleted", nativeCompleted); tag.putBoolean("unknown", unknown);
            tag.putBoolean("aborted", aborted); tag.putBoolean("moving", moving);
            tag.putBoolean("settled", detached && settled()); tag.putLong("updated", updated);
            tag.putString("detail", detail);
            if (nativeEvidence != null) tag.put("nativeEvidence", nativeEvidence.copy());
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
