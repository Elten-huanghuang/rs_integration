package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternFluidWrapperAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternItemWrapperAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternTaskAccessor;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.apiimpl.network.Network;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskdrive.ItemDriveWrapperStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskdrive.FluidDriveWrapperStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.network.node.storage.FluidStorageWrapperStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.network.node.storage.ItemStorageWrapperStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.FluidStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.ItemStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.util.Comparer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** 唯一原生来源取料见证。普通提取没有 scope，不改变原生行为。 */
public final class NativePatternExtractionFence {
    private static final ThreadLocal<Scope> ACTIVE = new ThreadLocal<>();
    private static final AtomicInteger ACTIVE_COUNT = new AtomicInteger();
    private static final int MAX_EVIDENCE_TAG_BYTES = 64 * 1024;
    private static final int MAX_EVIDENCE_TOTAL_BYTES = 1024 * 1024;
    private static final int MAX_NONEMPTY_SOURCES = 16384;

    private NativePatternExtractionFence() {}

    static boolean supportedNetwork(INetwork network) {
        return network.getClass() == Network.class && network instanceof NativePatternSourceHookMarker
                && API.instance().getComparer().getClass() == Comparer.class
                && ModList.get().getModContainerById("refinedstorage")
                        .map(mod -> supportedVersion(mod.getModInfo().getVersion().toString())).orElse(false);
    }

    // 真实 Forge 1.20.1 两版的网络/盘/比较器及 v6 归属钩子契约相同；
    // 其它版本的原始物资和保存语义未验证，不能仅凭版本范围或同名类放行。
    static boolean supportedVersion(String version) {
        return "1.12.3".equals(version) || "1.12.4".equals(version);
    }

    @Nullable
    static Scope open(INetwork network, Action action) {
        return open(network, action, null);
    }

    @Nullable
    static Scope open(INetwork network, Action action, @Nullable NativePatternDiskUse diskUse) {
        if (ACTIVE.get() != null || !supportedNetwork(network)) return null;
        Scope scope = new Scope(network, action, diskUse);
        ACTIVE.set(scope);
        ACTIVE_COUNT.incrementAndGet();
        return scope;
    }

    /** 实体请求对象来自标准 v6 两张初始表；同网络的无关原生回调不能混入本单。 */
    @Nullable
    static Scope initial(INetwork network, PatternTaskAccessor task, Map<FrozenKey, Long> expected,
                         @Nullable NativePatternDiskUse diskUse) {
        Scope scope = open(network, Action.PERFORM, diskUse);
        if (scope == null) return null;
        boolean ready = false;
        try {
            var remaining = new HashSet<>(expected.keySet());
            for (var entry : task.rsi$getToExtractInitial().getStacks()) {
                var stack = entry.getStack();
                FrozenKey key = FrozenKey.ephemeralQueryItem(stack);
                int count = stack.getCount();
                if (!remaining.remove(key) || !Objects.equals(expected.get(key), (long) count)
                        || !scope.expect(stack, count)) return null;
            }
            for (var entry : task.rsi$getToExtractInitialFluids().getStacks()) {
                var stack = entry.getStack();
                FrozenKey key = FrozenKey.ephemeralQueryFluid(stack);
                int count = stack.getAmount();
                if (!remaining.remove(key) || !Objects.equals(expected.get(key), (long) count)
                        || !scope.expect(stack, count)) return null;
            }
            ready = remaining.isEmpty();
            return ready ? scope : null;
        } finally {
            if (!ready) scope.close();
        }
    }

    /** 现有来源 wrapper 的快速门：没有本方取料时一次无锁读，不创建对象。 */
    @Nullable
    public static Scope current(INetwork network, Object resource) {
        if (ACTIVE_COUNT.get() == 0) return null;
        Scope scope = ACTIVE.get();
        return scope != null && scope.network == network && scope.requests.containsKey(resource) ? scope : null;
    }

    /** 旧标准盘探测入口；归墟必须另有精确的原网实例，不能仅凭包装类放行。 */
    @Nullable
    static IStorage<?> physicalSource(IStorage<?> storage, Object resource) {
        return physicalSource(null, storage, resource);
    }

    /** 只验证标准实际父盘，或具备当前唯一物理挂载证明的归墟有限账本。 */
    @Nullable
    static IStorage<?> physicalSource(@Nullable INetwork network, IStorage<?> storage, Object resource) {
        UnifiedBoundDisk<?> unified = unifiedDriveParent(storage, resource);
        if (unified != null) {
            // EMPTY 单例只用于查询目的盘元数据；对实际资源不允许有损空 tag 或能力身份。
            if (resource instanceof ItemStack item && !item.isEmpty()
                    && (!item.areCapsCompatible((CapabilityDispatcher) null)
                    || item.getTag() != null && item.getTag().isEmpty())) return null;
            if (resource instanceof FluidStack fluid && !fluid.isEmpty()
                    && fluid.getTag() != null && fluid.getTag().isEmpty()) return null;
            FrozenKey.Kind kind = resource instanceof ItemStack ? FrozenKey.Kind.ITEM : FrozenKey.Kind.FLUID;
            return unified.verifiedPatternMount(network, storage, kind) ? unified : null;
        }
        if (resource instanceof ItemStack) {
            if (storage.getClass() == ItemStorageDisk.class) return storage;
            if ((storage.getClass() == ItemStorageWrapperStorageDisk.class
                    || storage.getClass() == ItemDriveWrapperStorageDisk.class)
                    && storage instanceof PatternItemWrapperAccessor access) {
                var parent = access.rsi$getPatternParent();
                if (parent != null && parent.getClass() == ItemStorageDisk.class) return parent;
            }
        }
        if (resource instanceof FluidStack) {
            if (storage.getClass() == FluidStorageDisk.class) return storage;
            if ((storage.getClass() == FluidStorageWrapperStorageDisk.class
                    || storage.getClass() == FluidDriveWrapperStorageDisk.class)
                    && storage instanceof PatternFluidWrapperAccessor access) {
                var parent = access.rsi$getPatternParent();
                if (parent != null && parent.getClass() == FluidStorageDisk.class) return parent;
            }
        }
        return null;
    }

    @Nullable private static UnifiedBoundDisk<?> unifiedDriveParent(IStorage<?> storage, Object resource) {
        if (resource instanceof ItemStack && storage.getClass() == ItemDriveWrapperStorageDisk.class
                && storage instanceof PatternItemWrapperAccessor access
                && access.rsi$getPatternParent() instanceof UnifiedBoundDisk<?> unified) return unified;
        if (resource instanceof FluidStack && storage.getClass() == FluidDriveWrapperStorageDisk.class
                && storage instanceof PatternFluidWrapperAccessor access
                && access.rsi$getPatternParent() instanceof UnifiedBoundDisk<?> unified) return unified;
        return null;
    }

    /** 仅已证明的真实来源写入后调用；返回单个归墟源的饱和投影，不替换整个网络库存。 */
    @Nullable public static Integer verifiedUnifiedRemaining(INetwork network, IStorage<?> storage, Object resource) {
        var parent = unifiedDriveParent(storage, resource);
        if (parent == null) return null;
        if (physicalSource(network, storage, resource) != parent) {
            throw new IllegalStateException("实物转移后归墟挂载身份已变化");
        }
        long amount = parent.patternAmount(resource);
        // 只修正原有客户端缓存的归一化展示投影。旧空 tag 条目仍可能存在，
        // 其余额不计入上面的真实精确转移见证，也绝不作为可消费的无 tag 来源。
        if (resource instanceof ItemStack item && item.getTag() == null) {
            ItemStack alias = item.copyWithCount(1);
            alias.setTag(new CompoundTag());
            amount = Math.min(Integer.MAX_VALUE, Math.min(amount, Integer.MAX_VALUE)
                    + Math.min(parent.patternRawEmptyTagAmount(alias), Integer.MAX_VALUE));
        }
        return (int) Math.min(Integer.MAX_VALUE, amount);
    }

    static boolean exact(Object left, Object right) {
        if (left instanceof ItemStack a && right instanceof ItemStack b) {
            return a.getItem() == b.getItem() && Objects.equals(a.getTag(), b.getTag())
                    && a.areCapsCompatible((CapabilityDispatcher) null)
                    && b.areCapsCompatible((CapabilityDispatcher) null);
        }
        if (left instanceof FluidStack a && right instanceof FluidStack b) {
            return a.getFluid() == b.getFluid() && Objects.equals(a.getTag(), b.getTag());
        }
        return false;
    }

    static int amount(Object resource) {
        return resource instanceof ItemStack item ? item.getCount()
                : resource instanceof FluidStack fluid ? fluid.getAmount() : -1;
    }

    static boolean empty(Object resource) {
        return resource instanceof ItemStack item ? item.isEmpty()
                : resource instanceof FluidStack fluid && fluid.isEmpty();
    }

    public static Object emptyResult(Object resource) {
        return resource instanceof ItemStack ? ItemStack.EMPTY : FluidStack.EMPTY;
    }

    private static final class Request {
        final Object exactTemplate;
        final int quantity;
        int observed;
        boolean inSource;
        boolean skipped;
        long unifiedBefore;
        @Nullable IStorage<?> activeSource;
        @Nullable IStorage<?> firstNonempty;
        @Nullable Set<IStorage<?>> moreNonempty;

        boolean seen(IStorage<?> source) {
            return source == firstNonempty || moreNonempty != null && moreNonempty.contains(source);
        }

        void observe(IStorage<?> source) {
            if (firstNonempty == null) firstNonempty = source;
            else {
                if (moreNonempty == null) moreNonempty = Collections.newSetFromMap(new IdentityHashMap<>());
                moreNonempty.add(source);
            }
        }

        Request(Object template, int quantity) {
            this.exactTemplate = template;
            this.quantity = quantity;
        }
    }

    /** scope 只在原生同步调用栈内生存，资源身份依赖原始请求对象而不是同类物品。 */
    public static final class Scope implements AutoCloseable {
        private final INetwork network;
        private final Action action;
        @Nullable private final NativePatternDiskUse diskUse;
        private final Map<Object, Request> requests = new IdentityHashMap<>();
        private int nonemptySources;
        private boolean stopped;
        private boolean uncertain;
        private CompoundTag firstIssue;
        private CompoundTag firstSkipped;

        // 包内仅供没有真实提取权限的确定性见证测试；实际 hook 必须由 open 注册。
        Scope(INetwork network, Action action) {
            this(network, action, null);
        }

        private Scope(INetwork network, Action action, @Nullable NativePatternDiskUse diskUse) {
            this.diskUse = diskUse;
            this.network = network;
            this.action = action;
        }

        boolean expect(Object resource, int count) {
            if (stopped || count <= 0 || empty(resource) || requests.containsKey(resource)) return false;
            Object template = resource instanceof ItemStack item ? item.copyWithCount(1)
                    : resource instanceof FluidStack fluid ? fluid.copy() : null;
            if (template == null || !exact(resource, template)) return false;
            requests.put(resource, new Request(template, count));
            return true;
        }

        /** 在原生读取候选 accessType 前过滤未证明源，不调用它的任何真实存储方法。 */
        public boolean acceptsSource(IStorage<?> storage, Object resource) {
            Request request = requests.get(resource);
            if (stopped || request == null) return false;
            try {
                var parent = physicalSource(network, storage, resource);
                if (parent != null && !request.seen(parent)) return true;
                skip(request, parent == null ? "物料来源无法证明" : "同一实物来源重复计量", storage);
            } catch (RuntimeException | LinkageError unavailable) {
                skip(request, "无法读取原生盘来源", storage);
            }
            return false;
        }

        private void skip(Request request, String reason, IStorage<?> storage) {
            request.skipped = true;
            if (firstSkipped == null) {
                firstSkipped = new CompoundTag();
                firstSkipped.putString("detail", reason);
                firstSkipped.putString("source", storage.getClass().getName());
                firstSkipped.putInt("requested", request.quantity - request.observed);
            }
        }

        /** 不可信源在任何真正调用前拒绝；不把拒绝误认为已消费。 */
        public boolean beforeSource(IStorage<?> storage, Object resource, int count, int flags, Action actualAction) {
            Request request = requests.get(resource);
            if (stopped) return false;
            if (request == null || request.inSource || actualAction != action
                    || flags != IComparer.COMPARE_NBT || count <= 0
                    || count != request.quantity - request.observed || !exact(resource, request.exactTemplate)) {
                issue("原生取料请求/重入不一致", storage, resource, count, null, request != null && request.inSource);
                return false;
            }
            try {
                var parent = physicalSource(network, storage, resource);
                if (parent == null || request.seen(parent)) {
                    skip(request, parent == null ? "物料来源无法证明" : "同一实物来源重复计量", storage);
                    return false;
                }
                if (parent instanceof UnifiedBoundDisk<?> unified) {
                    request.unifiedBefore = unified.patternAmount(resource);
                    // 明确精确余额为零的源无真实副作用，不加入恢复依赖。
                    if (request.unifiedBefore == 0) return false;
                    if (action == Action.PERFORM && (diskUse == null || !diskUse.record(network,
                            unified.patternWorldId(), unified.patternDiskId()))) {
                        issue("归墟实际取料前原网归属无法记录", storage, resource, count, null, false);
                        return false;
                    }
                }
                request.activeSource = parent;
            } catch (RuntimeException | LinkageError invalidSource) {
                issue("无法读取原生盘来源", storage, resource, count, null, false);
                return false;
            }
            request.inSource = true;
            return true;
        }

        /** 每个实际盘返回独立验证；错货不会被 Network 以首个源的资源身份合并。 */
        public boolean afterSource(IStorage<?> storage, Object resource, int count, @Nullable Object actual) {
            Request request = requests.get(resource);
            if (request == null || !request.inSource) {
                issue("原生来源见证缺失", storage, resource, count, actual, true);
                return false;
            }
            request.inSource = false;
            int got = amount(actual);
            boolean matchingType = resource instanceof ItemStack && actual instanceof ItemStack
                    || resource instanceof FluidStack && actual instanceof FluidStack;
            if (!matchingType || got < 0 || got > count || got > request.quantity - request.observed
                    || !exact(resource, request.exactTemplate)
                    || (got == 0 ? !empty(actual) : empty(actual) || !exact(actual, request.exactTemplate))) {
                issue("原生来源真实返回身份或数量不符", storage, resource, count, actual, true);
                return false;
            }
            if (request.activeSource instanceof UnifiedBoundDisk<?> unified) {
                try {
                    long expected = action == Action.PERFORM ? request.unifiedBefore - got : request.unifiedBefore;
                    if (got > request.unifiedBefore || physicalSource(network, storage, resource) != unified
                            || unified.patternAmount(resource) != expected) {
                        issue("归墟实际长数量或挂载回执不一致", storage, resource, count, actual, true);
                        return false;
                    }
                } catch (RuntimeException | LinkageError failure) {
                    issue("归墟取料后账本无法核对", storage, resource, count, actual, true);
                    return false;
                }
            }
            request.observed += got;
            if (got > 0) {
                if (++nonemptySources > MAX_NONEMPTY_SOURCES) {
                    issue("实物来源回执数量超过上限", storage, resource, count, actual, false);
                } else if (request.activeSource != null) request.observe(request.activeSource);
            }
            request.activeSource = null;
            return true;
        }

        public void sourceThrew(IStorage<?> storage, Object resource, int count) {
            Request request = requests.get(resource);
            if (request != null) {
                request.inSource = false;
                request.activeSource = null;
            }
            issue("原生来源调用结果不明", storage, resource, count, null, true);
        }

        public void bookkeepingThrew(IStorage<?> storage, Object resource, int count, Object actual) {
            issue("原生来源取出后库存记账不明", storage, resource, count, actual, true);
        }

        private void issue(String reason, IStorage<?> storage, Object resource, int count,
                           @Nullable Object actual, boolean mayHaveEffect) {
            stopped = true;
            uncertain |= mayHaveEffect && action == Action.PERFORM;
            if (firstIssue != null) return;
            firstIssue = new CompoundTag();
            firstIssue.putString("detail", reason);
            firstIssue.putString("source", storage.getClass().getName());
            firstIssue.putInt("requested", count);
            putRaw(firstIssue, "request", resource, MAX_EVIDENCE_TAG_BYTES);
            if (actual != null) putRaw(firstIssue, "returned", actual, MAX_EVIDENCE_TAG_BYTES);
        }

        /** SIMULATE允许真实部分，不允许聚合结果掩盖漏见证或未知来源。 */
        boolean simulated(Object resource, int result) {
            Request request = requests.remove(resource);
            return !stopped && request != null && !request.inSource && result == request.observed
                    && (!request.skipped || result == request.quantity);
        }

        /** 父图直接领取只承认实际 Network 最终返回且等于逐来源精确累计的栈。 */
        boolean returned(Object resource, @Nullable Object actual) {
            Request request = requests.get(resource);
            boolean matchingType = resource instanceof ItemStack && actual instanceof ItemStack
                    || resource instanceof FluidStack && actual instanceof FluidStack;
            int count = amount(actual);
            return request != null && !request.inSource && matchingType && count >= 0
                    && count == request.observed && exact(resource, request.exactTemplate)
                    && (count == 0 ? empty(actual) : !empty(actual) && exact(actual, request.exactTemplate));
        }

        boolean stopped() { return stopped; }
        boolean complete() {
            if (stopped) return false;
            for (Request request : requests.values()) {
                if (request.inSource || request.observed != request.quantity) return false;
            }
            return true;
        }

        /** 私盘只能含真实逐来源已见证量（包括已知短取）；不能把未观察到的结果安全退货。 */
        boolean holdingMatches(Map<FrozenKey, Long> holding) {
            int count = 0;
            for (Request request : requests.values()) {
                if (request.observed == 0) continue;
                FrozenKey key = request.exactTemplate instanceof ItemStack item ? FrozenKey.ephemeralQueryItem(item)
                        : FrozenKey.ephemeralQueryFluid((FluidStack) request.exactTemplate);
                if (!Objects.equals(holding.get(key), (long) request.observed)) return false;
                count++;
            }
            return holding.size() == count;
        }

        boolean uncertain() {
            if (uncertain) return true;
            for (Request request : requests.values()) if (request.inSource) return true;
            return false;
        }

        /** 失败日志只含有限来源类别和数量，不含方块坐标、资源 NBT 或玩家身份。 */
        String failureSummary() {
            CompoundTag issue = firstIssue != null ? firstIssue : firstSkipped;
            if (issue == null) return "原生聚合回执与逐源累计不一致";
            String source = issue.getString("source");
            int separator = source.lastIndexOf('.');
            if (separator >= 0) source = source.substring(separator + 1);
            if (source.length() > 96) source = source.substring(0, 96);
            return issue.getString("detail") + " / " + source + " / requested=" + issue.getInt("requested");
        }

        /** 非可消费/不可自动退款的实际回执证据；未知时仅供对账。 */
        CompoundTag evidence() {
            CompoundTag result = firstIssue == null ? new CompoundTag() : firstIssue.copy();
            if (firstSkipped != null) result.put("skipped", firstSkipped.copy());
            result.putString("action", action.name());
            ListTag observed = new ListTag();
            int bytes = result.sizeInBytes();
            for (Request request : requests.values()) {
                if (request.observed <= 0) continue;
                CompoundTag entry = new CompoundTag();
                entry.putInt("observed", request.observed);
                entry.putInt("expected", request.quantity);
                putRaw(entry, "resource", request.exactTemplate,
                        Math.min(MAX_EVIDENCE_TAG_BYTES, MAX_EVIDENCE_TOTAL_BYTES - bytes));
                int size = entry.sizeInBytes();
                if (size < 0 || size > MAX_EVIDENCE_TOTAL_BYTES - bytes) {
                    result.putBoolean("observationsOmitted", true);
                    break;
                }
                observed.add(entry);
                bytes += size;
            }
            result.put("observed", observed);
            return result;
        }

        @Override
        public void close() {
            if (ACTIVE.get() != this) return;
            ACTIVE.remove();
            ACTIVE_COUNT.decrementAndGet();
        }
    }

    private static void putRaw(CompoundTag destination, String name, Object stack, int tagBudget) {
        CompoundTag raw = new CompoundTag();
        try {
            CompoundTag tag;
            if (stack instanceof ItemStack item) {
                var id = ForgeRegistries.ITEMS.getKey(item.getItem());
                if (id != null) raw.putString("id", id.toString());
                raw.putBoolean("capability", !item.areCapsCompatible((CapabilityDispatcher) null));
                tag = item.getTag();
            } else if (stack instanceof FluidStack fluid) {
                var id = ForgeRegistries.FLUIDS.getKey(fluid.getFluid());
                if (id != null) raw.putString("id", id.toString());
                raw.putBoolean("fluid", true);
                tag = fluid.getTag();
            } else {
                raw.putBoolean("unrecognized", true);
                destination.put(name, raw);
                return;
            }
            raw.putInt("quantity", amount(stack));
            raw.putBoolean("tagPresent", tag != null);
            if (tag != null) {
                int bytes = tag.sizeInBytes();
                if (bytes >= 0 && bytes <= tagBudget) raw.put("tag", tag.copy());
                else raw.putBoolean("tagOmitted", true);
            }
        } catch (RuntimeException | LinkageError invalid) {
            raw.putBoolean("unavailable", true);
        }
        destination.put(name, raw);
    }
}
