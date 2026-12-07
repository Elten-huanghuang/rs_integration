package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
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
    private final RuntimeMaterialAccount account;
    private final boolean authorized;
    @Nullable private final Map<TaskFluidKey, Long> limits;
    @Nullable private final Map<TaskFluidKey, Long> remaining;
    private final List<StorageFluidKey> ports;

    private TaskFluidAccess(RuntimeMaterialAccount account, boolean authorized) {
        this(account, authorized, null, List.of());
    }

    private TaskFluidAccess(RuntimeMaterialAccount account, boolean authorized,
                            @Nullable Map<TaskFluidKey, Long> limits, List<StorageFluidKey> ports) {
        this.account = account;
        this.authorized = authorized;
        this.limits = limits;
        this.remaining = limits == null ? null : new LinkedHashMap<>(limits);
        this.ports = ports;
    }

    /** 仅没有任务账户时返回 null；身份不匹配或冻结的账户仍阻止回退到网络。 */
    @Nullable
    static TaskFluidAccess capture(@Nullable RuntimeMaterialAccount account, ServerPlayer player,
                                   @Nullable CraftStorageEndpoint endpoint) {
        return account == null ? null : new TaskFluidAccess(account,
                account.belongsTo(player) && account.usesEndpoint(endpoint));
    }

    public boolean usable() { return authorized && account.usable(); }

    /** 节点只可领取 broker 已准入的份额；图内产物从 broker 交给任务账户。 */
    static TaskFluidAccess admitNode(RuntimeMaterialAccount account, MaterialBroker.Checkout checkout,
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
    static StorageSnapshotResult withNativeStock(CraftStorageEndpoint endpoint, ServerPlayer player,
            @Nullable Set<Item> types, StorageSnapshotResult items) {
        if (!items.successful() || !ModItems.ALCHEMIST_INK_FLUID.isPresent()
                || types != null && !types.contains(ModItems.ALCHEMIST_INK_FLUID.get())
                || !endpoint.session().supports(StorageCapability.FLUID_STORAGE)) return items;
        var fluids = endpoint.session().snapshotFluids(player);
        if (!fluids.successful()) return StorageSnapshotResult.failure(fluids.status(), fluids.diagnosticCode());
        var snapshot = items.snapshot().orElseThrow();
        var fluidStock = fluids.snapshotValue().orElseThrow();
        if (!snapshot.backendId().equals(fluidStock.backendId())) {
            return StorageSnapshotResult.failure(
                    StorageSnapshotStatus.INVALID_RESPONSE,
                    StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
        }
        List<StoredItem> stock = new ArrayList<>();
        for (StoredItem item : snapshot.items()) {
            if (!FluidTokenItem.isToken(item.stack())) stock.add(item);
        }
        for (StoredFluid fluid : fluidStock.fluids()) {
            if (!fluidStock.infiniteFluids().contains(fluid.key())) {
                addNativeLot(endpoint, stock, fluid.key(), fluid.amount());
            }
        }
        for (StorageFluidKey key : fluidStock.infiniteFluids()) addNativeLot(endpoint, stock, key, Long.MAX_VALUE);
        return StorageSnapshotResult.success(new StorageSnapshot(snapshot.backendId(), stock, snapshot.revision()));
    }

    private static void addNativeLot(CraftStorageEndpoint endpoint, List<StoredItem> stock,
                                     StorageFluidKey key, long amount) {
        ItemStack token = FluidTokenItem.token(key.toStack(1));
        if (!token.isEmpty()) stock.add(new StoredItem(endpoint.session().itemKey(token), amount));
    }

    /** 在账本边界把原生流体回执映射成内部凭据，保留异常回执的恢复实物。 */
    static StorageOperationResult extractNetwork(CraftStorageEndpoint endpoint, ServerPlayer player,
                                                  ItemStack template, int amount) {
        if (!FluidTokenItem.isToken(template) || !endpoint.session().supports(StorageCapability.FLUID_STORAGE)) {
            return endpoint.extractExact(player, template, amount, false);
        }
        var fluid = FluidTokenItem.fluid(template);
        if (fluid.isEmpty()) return StorageOperationResult.extracted(StorageOperationMode.PERFORM, amount, List.of());
        var session = endpoint.session();
        var key = StorageFluidKey.fromStack(session.reference().backendId(), fluid);
        var receipt = session.extractFluidExact(player, key, amount, false);
        var extracted = receipt.transferredFluids().stream()
                .map(fragment -> FluidTokenItem.token(template.getItem(), fragment)).toList();
        var recovery = receipt.recoveryFluids().stream()
                .map(fragment -> FluidTokenItem.token(template.getItem(), fragment)).toList();
        if (receipt.kind() != StorageOperationResult.Kind.EXTRACT || receipt.mode() != StorageOperationMode.PERFORM
                || receipt.requestedAmount() != amount || !receipt.transferKnown()
                || receipt.transferredAmount() != extracted.stream().mapToLong(ItemStack::getCount).sum()
                || receipt.transferredAmount() > amount
                || extracted.stream().anyMatch(stack -> !FluidTokenItem.sameIdentity(template, stack))) {
            List<ItemStack> returned = new ArrayList<>(recovery);
            returned.addAll(extracted);
            return StorageOperationResult.indeterminateExtraction(amount, List.of(), returned,
                    StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
        }
        return switch (receipt.status()) {
            case SUCCESS, PARTIAL, NOT_FOUND -> recovery.isEmpty()
                    ? StorageOperationResult.extracted(StorageOperationMode.PERFORM, amount, extracted)
                    : StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, amount,
                            StorageOperationStatus.INVALID_RESPONSE, extracted, recovery,
                            StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            default -> StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, amount,
                    receipt.status(), extracted, recovery, receipt.diagnosticCode());
        };
    }

    static StorageOperationResult refundNetwork(CraftStorageEndpoint endpoint, ServerPlayer player, ItemStack token) {
        if (!endpoint.session().supports(StorageCapability.FLUID_STORAGE)) {
            return CraftStorageEndpoint.insertInternal(endpoint, player, token, false);
        }
        var fluid = FluidTokenItem.fluid(token);
        if (fluid.isEmpty()) return StorageOperationResult.inserted(StorageOperationMode.PERFORM, token, token);
        var receipt = CraftStorageEndpoint.insertFluidInternal(endpoint, player, fluid, false);
        var rest = receipt.remainder();
        if (!receipt.transferKnown() || receipt.kind() != StorageOperationResult.Kind.INSERT
                || receipt.mode() != StorageOperationMode.PERFORM || receipt.requestedAmount() != token.getCount()
                || rest == null || !receipt.transferredFluids().isEmpty() || !receipt.recoveryFluids().isEmpty()
                || receipt.transferredAmount() + rest.getAmount() != token.getCount()
                || !rest.isEmpty() && !fluid.isFluidEqual(rest)) {
            return StorageOperationResult.indeterminateInsert(token, StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
        }
        return StorageOperationResult.inserted(StorageOperationMode.PERFORM, token,
                FluidTokenItem.token(token.getItem(), rest), FluidTokenItem::sameIdentity);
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
