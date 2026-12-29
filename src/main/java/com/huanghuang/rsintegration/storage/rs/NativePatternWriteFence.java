package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.crafting.fluid.token.ExperienceFluidNormalization;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.AccessType;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 自有任务已存在的实物回写：只走原网实际且已证的标准盘；未知去向返回真实未写余量。 */
public final class NativePatternWriteFence {
    private static final ThreadLocal<Scope> ACTIVE = new ThreadLocal<>();
    private static final AtomicInteger ACTIVE_COUNT = new AtomicInteger();

    private NativePatternWriteFence() {}

    public static boolean supported(INetwork network) {
        try {
            return network instanceof NativePatternWriteHookMarker && NativePatternExtractionFence.supportedNetwork(network);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** 只查目的源元数据，不复制/枚举库存；以后源改变仍由实际写入时逐源验证。 */
    static boolean canWriteKnown(INetwork network, boolean needFluid) {
        if (!supported(network)) return false;
        try {
            if (!knownDestination(network.getItemStorageCache().getStorages(), ItemStack.EMPTY)) return false;
            return !needFluid || knownDestination(network.getFluidStorageCache().getStorages(), FluidStack.EMPTY);
        } catch (RuntimeException | LinkageError unknown) {
            return false;
        }
    }

    private static boolean knownDestination(Iterable<? extends IStorage<?>> storages, Object resource) {
        for (IStorage<?> candidate : storages) {
            if (NativePatternExtractionFence.physicalSource(candidate, resource) != null
                    && candidate.getAccessType() != AccessType.EXTRACT) return true;
        }
        return false;
    }

    /** 只可由已验证自有任务/原网托管调用；original 必须转发 offered 这个原对象。 */
    public static ItemStack item(INetwork network, ItemStack offered, int count, Action action,
                                 Supplier<ItemStack> original) {
        if (count == 0) return ItemStack.EMPTY;
        if (count < 0 || offered.isEmpty() || !offered.areCapsCompatible((CapabilityDispatcher) null)) {
            throw new IllegalStateException("原生回写物品身份不明");
        }
        // RSI 原有 Network.insertItem 会压平空标签。不能把成功但变体不同的写入视作已退还。
        if (offered.getTag() != null && offered.getTag().isEmpty() || !supported(network)) {
            return offered.copyWithCount(count);
        }
        return write(network, offered, offered.copyWithCount(1), count, action, original);
    }

    public static FluidStack fluid(INetwork network, FluidStack offered, int count, Action action,
                                    Supplier<FluidStack> original) {
        if (count == 0) return FluidStack.EMPTY;
        if (count < 0 || offered.isEmpty()) throw new IllegalStateException("原生回写流体身份不明");
        if (ExperienceFluidNormalization.canNormalize(offered)
                || offered.getTag() != null && offered.getTag().isEmpty() || !supported(network)) {
            FluidStack rest = offered.copy();
            rest.setAmount(count);
            return rest;
        }
        return write(network, offered, offered.copy(), count, action, original);
    }

    private static <T> T write(INetwork network, T offered, T template, int count, Action action,
                               Supplier<T> original) {
        if (ACTIVE.get() != null) throw new IllegalStateException("自有原生回写意外重入");
        Scope scope = new Scope(network, offered, template, count, action);
        ACTIVE.set(scope);
        ACTIVE_COUNT.incrementAndGet();
        try {
            T remainder = original.get();
            if (!scope.finished(remainder)) throw new IllegalStateException("原生回写最终回执无法核对");
            return remainder;
        } finally {
            ACTIVE.remove();
            ACTIVE_COUNT.decrementAndGet();
        }
    }

    /** 实际 Network 方法帧绑定原始对象。内部普通重入不属于自有回写。 */
    @Nullable
    public static Scope enter(INetwork network, Object resource, int count, Action action) {
        if (ACTIVE_COUNT.get() == 0) return null;
        Scope scope = ACTIVE.get();
        if (scope == null) return null;
        if (scope.depth == 0) {
            if (scope.entered || scope.network != network || scope.offered != resource
                    || count != scope.remaining || scope.action != action
                    || !NativePatternExtractionFence.exact(resource, scope.template)) {
                throw new IllegalStateException("原生回写入口对象或原网已变化");
            }
            scope.entered = true;
        }
        scope.depth++;
        return scope;
    }

    @Nullable
    public static Scope current(INetwork network) {
        if (ACTIVE_COUNT.get() == 0) return null;
        Scope scope = ACTIVE.get();
        return scope != null && scope.network == network && scope.entered && scope.depth == 1 ? scope : null;
    }

    public static final class Scope {
        private final INetwork network;
        private final Object offered;
        private final Object template;
        private final Action action;
        private int remaining;
        private int depth;
        private boolean entered;
        private boolean inSource;

        private Scope(INetwork network, Object offered, Object template, int count, Action action) {
            this.network = network;
            this.offered = offered;
            this.template = template;
            this.remaining = count;
            this.action = action;
        }

        public void leave() { depth--; }

        /** 先在 accessType 调用点排除未知目的源，避免在拒写后触发它的 cacheDelta 等方法。 */
        public boolean acceptsDestination(IStorage<?> source) {
            return NativePatternExtractionFence.physicalSource(source, template) != null;
        }

        public void beforeSource(IStorage<?> source, Object resource, int count, Action actualAction) {
            if (inSource || actualAction != action || count <= 0 || count != remaining
                    || !acceptsDestination(source) || !NativePatternExtractionFence.exact(resource, template)
                    || NativePatternExtractionFence.amount(resource) != count) {
                throw new IllegalStateException("原生回写来源、身份或剩余数量不一致");
            }
            inSource = true;
        }

        public void afterSource(Object remainder) {
            if (!inSource || !validRemainder(remainder, remaining)) {
                throw new IllegalStateException("实物目的盘真实回执非法");
            }
            inSource = false;
            remaining = NativePatternExtractionFence.amount(remainder);
        }

        private boolean validRemainder(Object value, int maximum) {
            boolean matchingType = template instanceof ItemStack && value instanceof ItemStack
                    || template instanceof FluidStack && value instanceof FluidStack;
            int amount = NativePatternExtractionFence.amount(value);
            return matchingType && amount >= 0 && amount <= maximum
                    && (amount == 0 ? NativePatternExtractionFence.empty(value)
                                    : !NativePatternExtractionFence.empty(value)
                                      && NativePatternExtractionFence.exact(value, template));
        }

        private boolean finished(Object remainder) {
            return entered && depth == 0 && !inSource
                    && NativePatternExtractionFence.exact(offered, template)
                    && validRemainder(remainder, remaining)
                    && NativePatternExtractionFence.amount(remainder) == remaining;
        }
    }
}
