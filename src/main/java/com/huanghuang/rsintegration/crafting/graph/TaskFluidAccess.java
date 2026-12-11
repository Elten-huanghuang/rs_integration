package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.NetworkFluidStock;
import com.huanghuang.rsintegration.crafting.TaskFluidKey;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageFluidKey;
import com.huanghuang.rsintegration.storage.StorageFluidOperationResult;
import com.huanghuang.rsintegration.storage.StorageFluidSnapshot;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.StoredFluid;
import com.huanghuang.rsintegration.storage.StoredItem;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 直接读取和交付任务账户中的类型化流体余额，不从公共库存补取。 */
public final class TaskFluidAccess {
    private static final StorageBackendId ACCOUNT = new StorageBackendId("task_account");
    private final MaterialAccountView account;
    private final boolean authorized;
    @Nullable private final Map<TaskFluidKey, Long> limits;
    @Nullable private final Map<TaskFluidKey, Long> remaining;
    private final List<StorageFluidKey> ports;

    private TaskFluidAccess(MaterialAccountView account, boolean authorized) {
        this(account, authorized, null, List.of());
    }

    private TaskFluidAccess(MaterialAccountView account, boolean authorized,
                            @Nullable Map<TaskFluidKey, Long> limits, List<StorageFluidKey> ports) {
        this.account = account;
        this.authorized = authorized;
        this.limits = limits;
        this.remaining = limits == null ? null : new LinkedHashMap<>(limits);
        this.ports = ports;
    }

    /** 仅没有任务账户时返回 null；身份不匹配或冻结的账户仍阻止回退到网络。 */
    @Nullable
    public static TaskFluidAccess capture(@Nullable MaterialAccountView account, ServerPlayer player,
                                   @Nullable CraftStorageEndpoint endpoint) {
        return account == null ? null : new TaskFluidAccess(account,
                account.belongsTo(player) && account.usesEndpoint(endpoint));
    }

    public boolean usable() { return authorized && account.usable(); }

    /** 节点只可领取 broker 已准入的份额；图内产物从 broker 交给任务账户。 */
    public static TaskFluidAccess admitNode(MaterialAccountView account, MaterialBroker.Checkout checkout,
                                     List<InputDemand> demands) {
        Map<TaskFluidKey, Long> amounts = new LinkedHashMap<>();
        for (var fragment : checkout.fragments()) {
            FluidStack fluid = FluidTokenItem.fluid(fragment.stack());
            amounts.merge(TaskFluidKey.of(fluid), (long) fluid.getAmount(), Math::addExact);
        }
        List<StorageFluidKey> ports = demands.stream()
                .filter(demand -> demand.slotBinding() != null)
                .sorted(Comparator.comparingInt(demand -> demand.id().index()))
                .map(InputDemand::displayHint).filter(FluidTokenItem::isToken)
                .map(FluidTokenItem::fluid).map(fluid -> StorageFluidKey.fromStack(ACCOUNT, fluid)).toList();
        for (ItemStack stack : checkout.producerStacks()) account.add(stack);
        return ports.isEmpty() ? new TaskFluidAccess(account, true)
                : new TaskFluidAccess(account, true, Map.copyOf(amounts), ports);
    }

    public boolean hasNodeAllocation() { return remaining != null; }

    @Nullable
    public StorageFluidKey portKey(int index) {
        return index < ports.size() ? ports.get(index) : null;
    }

    /** 同一端点的原生流体替换其物品视图中的内部凭据，不能叠加两份 mB。 */
    public static StorageSnapshotResult withNativeStock(CraftStorageEndpoint endpoint, ServerPlayer player,
            @Nullable Set<Item> types, StorageSnapshotResult items) {
        return NetworkFluidStock.withNativeStock(endpoint, player, types, items);
    }

    /** 在账本边界把原生流体回执映射成内部凭据，保留异常回执的恢复实物。 */
    public static StorageOperationResult extractNetwork(CraftStorageEndpoint endpoint, ServerPlayer player,
                                                  ItemStack template, int amount) {
        return NetworkFluidStock.extractNetwork(endpoint, player, template, amount);
    }

    public static StorageOperationResult refundNetwork(CraftStorageEndpoint endpoint, ServerPlayer player, ItemStack token) {
        return NetworkFluidStock.refundNetwork(endpoint, player, token);
    }

    public StorageFluidSnapshot snapshot() {
        List<StoredFluid> fluids = new ArrayList<>();
        if (usable()) account.heldFluids().forEach((key, amount) -> {
            long available = remaining == null ? amount : Math.min(amount, remaining.getOrDefault(key, 0L));
            FluidStack fluid = key.toStack(1);
            if (!fluid.isEmpty() && available > 0L) {
                fluids.add(new StoredFluid(StorageFluidKey.fromStack(ACCOUNT, fluid), available));
            }
        });
        return new StorageFluidSnapshot(ACCOUNT, fluids);
    }

    /** 同一身份可按 int 分片，但必须整份需求满足才扣减。模拟和失败均不改余额。 */
    public StorageFluidOperationResult extract(StorageFluidKey key, long amount, boolean simulate) {
        var mode = simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM;
        if (!usable() || amount <= 0L || key == null || !ACCOUNT.equals(key.backendId())) {
            return StorageFluidOperationResult.extracted(mode, Math.max(0L, amount), List.of());
        }
        FluidStack requested = key.toStack(1);
        if (requested.isEmpty()) return StorageFluidOperationResult.extracted(mode, amount, List.of());
        TaskFluidKey identity = TaskFluidKey.of(requested);
        if (remaining != null && remaining.getOrDefault(identity, 0L) < amount) {
            return StorageFluidOperationResult.extracted(mode, amount, List.of());
        }
        List<FluidStack> extracted = account.takeFluid(requested, amount, simulate);
        if (extracted.isEmpty()) return StorageFluidOperationResult.extracted(mode, amount, List.of());
        if (remaining != null && !simulate) remaining.computeIfPresent(identity, (ignored, left) -> left - amount);
        return StorageFluidOperationResult.extracted(mode, amount, extracted);
    }

    /** 已确认未交付或已从机器取回的实物回到原账户，不能依赖退款时的线程作用域。 */
    public void refund(List<FluidStack> fluids) {
        if (!authorized) throw new IllegalStateException("任务流体账户身份不匹配");
        for (FluidStack fluid : fluids) {
            if (fluid == null || fluid.isEmpty()) continue;
            if (remaining != null && limits != null) {
                TaskFluidKey key = TaskFluidKey.of(fluid);
                long unused = remaining.getOrDefault(key, 0L);
                if (limits.getOrDefault(key, 0L) - unused < fluid.getAmount()) {
                    throw new IllegalStateException("流体退款超过节点领取的份额");
                }
                remaining.put(key, unused + fluid.getAmount());
            }
            account.addFluid(fluid);
        }
    }

    public void markUncertain(FluidStack fluid, long amount, String reason) {
        if (!authorized) throw new IllegalStateException("任务流体账户身份不匹配");
        account.markTransferUncertain(fluid, amount, reason);
    }

    public void markUncertain(List<FluidStack> fluids, String reason) {
        if (!authorized) throw new IllegalStateException("任务流体账户身份不匹配");
        account.markTransfersUncertain(fluids, reason);
    }

    public void markUncertain(UUID transferId, List<FluidStack> fluids, String reason) {
        if (!authorized) throw new IllegalStateException("任务流体账户身份不匹配");
        account.markTransfersUncertain(transferId, fluids, reason);
    }

    public void markUncertain(long amount, String reason) {
        if (!authorized) throw new IllegalStateException("任务流体账户身份不匹配");
        account.markTransferUncertain(null, amount, reason);
    }

    public void markUncertain() { markUncertain(0L, "流体转移结果不明"); }
}
