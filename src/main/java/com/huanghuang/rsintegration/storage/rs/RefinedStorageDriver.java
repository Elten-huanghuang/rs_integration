package com.huanghuang.rsintegration.storage.rs;

import java.util.UUID;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.Claim;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.OwnerKey;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.StorageOutputReception;
import java.util.Map;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import java.util.Set;
import net.minecraft.world.item.Item;

import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import javax.annotation.Nullable;
import java.util.Optional;
import java.util.List;

/** Replaceable boundary around native RS calls. This interface deliberately exposes no RS types. */
public interface RefinedStorageDriver {
    boolean isAvailable();

    default boolean isPatternDirectoryKnownEmpty() { return false; }

    /** 正数为当前网络样板代次，0 为明确无权，负数为不可用、不支持或未知。 */
    default long patternVersion(ServerPlayer player) { return -1; }

    /** 已验证网络上的精确样板点查，null 表示不能可靠判断。 */
    @Nullable
    default Boolean probePattern(ItemStack target) { return null; }

    default NativePatternPreview previewPattern(ItemStack target, long amount) {
        return NativePatternPreview.failure(NativePatternPreview.Status.UNSUPPORTED);
    }

    default NativePatternPreview previewPattern(ItemStack target, long amount, boolean captureRoutes) {
        return previewPattern(target, amount);
    }

    @Nullable
    default Map<FrozenKey, Long> readPatternStock(Set<FrozenKey> keys) { return null; }

    @Nullable
    default Map<FrozenKey, Long> simulatePatternStock(Map<FrozenKey, Long> required) { return null; }

    default boolean registerPatternParent(ServerPlayer player, UUID parent, StorageReference reference, long version) { return false; }

    /** 仅在明确确认后，由统一执行账户的原生委托阶段调用。 */
    @Nullable
    default Claim startPatternTask(ServerPlayer player, PatternLeaf leaf, OwnerKey key) { return null; }

    default boolean cancelPatternTask(ServerPlayer player, Claim claim) { return false; }

    /** 自有父图专用；非原生实现只能明确拒绝，不借普通接口完成真实写入。 */
    @Nullable
    default ItemStack returnPatternItem(ServerPlayer player, StorageReference original, ItemStack exact,
                                        long expectedPatternVersion) { return exact.copy(); }

    default StorageOperationResult takePatternItem(ServerPlayer player, StorageReference original, ItemStack exact,
                                                  int amount, long expectedPatternVersion) {
        return StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, amount,
                StorageOperationStatus.UNAVAILABLE, List.of(), List.of());
    }
    default void bindOutputReception(StorageOutputReception reception) {}

    RefinedStorageSnapshotRead snapshotItems();

    default List<FluidStack> snapshotFluids() {
        return List.of();
    }

    @FunctionalInterface
    interface FluidSnapshotConsumer {
        void accept(FluidStack stack, long exactAmount);
    }

    /** 单遍枚举流体与精确数量；默认委托给 snapshotFluids + exactStoredFluidAmount 以兼容测试驱动。 */
    default void forEachSnapshotFluid(FluidSnapshotConsumer consumer) {
        for (FluidStack stack : snapshotFluids()) {
            if (stack == null || stack.isEmpty()) continue;
            long amount = exactStoredFluidAmount(stack, stack.getAmount());
            if (amount > 0L) consumer.accept(stack, amount);
        }
    }

    default List<FluidStack> infiniteFluids() {
        return List.of();
    }

    default Optional<StorageItemSubscription> subscribeItemChanges(StorageItemChangeListener listener) {
        return Optional.empty();
    }

    /** Optional candidate filter. Drivers may return a superset; matching remains authoritative. */
    default RefinedStorageSnapshotRead snapshotItems(Set<Item> itemTypes) {
        return snapshotItems();
    }

    /** 返回同一 Key 在宽库存后端上的精确数量；原生 RS 不足时由驱动补充。 */
    default long exactStoredAmount(ItemStack stack, long nativeAmount) {
        return nativeAmount;
    }

    /** 返回流体的精确 long 库存，避免被原生 FluidStack 的 int 数量截断。 */
    default long exactStoredFluidAmount(FluidStack stack, long nativeAmount) {
        return nativeAmount;
    }

    boolean hasPermission(ServerPlayer player, StoragePermission permission);

    ItemStack extract(ItemStack template, int amount, boolean simulate);

    ItemStack insert(ItemStack stack, boolean simulate);

    /** 已拥有实物的内部写回，不经过网络可用性或玩家权限探测。 */
    default ItemStack insertInternal(ItemStack stack, boolean simulate) {
        return insert(stack, simulate);
    }

    default FluidStack extractFluid(
            FluidStack template,
            int amount,
            boolean simulate
    ) {
        return FluidStack.EMPTY;
    }

    default FluidStack insertFluid(
            FluidStack stack,
            boolean simulate
    ) {
        return stack;
    }

    default void recordFluidInsertion(
            ServerPlayer player,
            FluidStack accepted
    ) {}

    /** Records the preflight accepted amount for RS change tracking; never use it for settlement. */
    void recordInsertion(ServerPlayer player, ItemStack accepted);
}
