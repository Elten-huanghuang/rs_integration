package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.MaterialSources;

import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 节点和委托显式持有的取料来源。外部端点始终只代表公共存储。 */
public final class MaterialAccess {
    public static final MaterialAccess EXTERNAL = new MaterialAccess(null);
    @Nullable private final MaterialAccountView account;

    public MaterialAccess(@Nullable MaterialAccountView account) { this.account = account; }

    public ExtractionLedger newLedger() { return new ExtractionLedger(account); }

    private boolean authorized(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint) {
        return account != null && account.belongsTo(player) && account.usesEndpoint(endpoint);
    }

    public Map<StackKey, Long> available(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint) {
        if (account == null) return MaterialSources.listAllAvailable(player, endpoint);
        return authorized(player, endpoint) && account.usable() ? account.available(player) : Map.of();
    }

    public StorageSnapshotResult snapshot(ServerPlayer player, CraftStorageEndpoint endpoint) {
        if (account != null && (!authorized(player, endpoint) || !account.usable())) {
            return StorageSnapshotResult.failure(StorageSnapshotStatus.UNAVAILABLE);
        }
        var external = endpoint.snapshot(player);
        if (account == null || !external.successful()) return external;
        var snapshot = external.snapshot().orElseThrow();
        List<StoredItem> items = new ArrayList<>(snapshot.items());
        account.heldMaterials().forEach((key, amount) ->
                items.add(new StoredItem(endpoint.session().itemKey(key.toStack()), amount)));
        return StorageSnapshotResult.success(new StorageSnapshot(snapshot.backendId(), items));
    }

    public StorageOperationResult extractExact(ServerPlayer player, CraftStorageEndpoint endpoint,
                                             ItemStack stack, long amount, boolean simulate) {
        return account == null ? endpoint.extractExact(player, stack, amount, simulate)
                : extract(player, endpoint, Ingredient.of(stack), stack, amount, simulate);
    }

    public StorageOperationResult extractMatching(ServerPlayer player, CraftStorageEndpoint endpoint,
                                                 Ingredient ingredient, long amount, boolean simulate) {
        return account == null ? endpoint.extractMatching(player, ingredient, amount, simulate)
                : extract(player, endpoint, ingredient, null, amount, simulate);
    }

    private StorageOperationResult extract(ServerPlayer player, CraftStorageEndpoint endpoint,
                                           Ingredient ingredient, @Nullable ItemStack exact, long amount, boolean simulate) {
        if (!authorized(player, endpoint) || !account.usable()) return StorageOperationResult.extracted(
                simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM, amount, List.of());
        return ExtractionLedger.takeFromAccount(account, player, ingredient, exact, amount, simulate);
    }

    public StorageOperationResult refund(ServerPlayer player, CraftStorageEndpoint endpoint, ItemStack stack) {
        if (account == null) return CraftStorageEndpoint.insertInternal(endpoint, player, stack, false);
        if (!authorized(player, endpoint)) throw new IllegalStateException("材料退款账户身份不符");
        account.add(stack);
        return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
    }

    @Nullable
    public TaskFluidAccess fluids(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint) {
        return TaskFluidAccess.capture(account, player, endpoint);
    }

    /** 从玩家主背包汇总提取指定数量材料；先检查总数充足再扣除。 */
    private static ItemStack extractFromPlayerInventoryAggregated(ServerPlayer player, Ingredient ingredient, int count) {
        int total = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (IngredientMatcher.test(ingredient, stack) && stack.getCount() > 0) {
                total += stack.getCount();
                if (total >= count) break;
            }
        }
        if (total < count) return ItemStack.EMPTY;

        ItemStack aggregated = ItemStack.EMPTY;
        int stillNeeded = count;
        for (ItemStack stack : player.getInventory().items) {
            if (IngredientMatcher.test(ingredient, stack) && stack.getCount() > 0) {
                int take = Math.min(stillNeeded, stack.getCount());
                if (aggregated.isEmpty()) {
                    aggregated = stack.split(take);
                } else {
                    stack.shrink(take);
                    aggregated.grow(take);
                }
                stillNeeded -= take;
                if (stillNeeded <= 0) {
                    player.getInventory().setChanged();
                    PlayerUtils.broadcastInventoryChanges(player);
                    return aggregated;
                }
            }
        }
        return ItemStack.EMPTY;
    }

    /** 带账本时只预留现货；任务账本只能领取节点已分配的材料。 */
    public static ItemStack ensureMaterialAvailable(ServerPlayer player, ResourceKey<Level> altarDim,
                                                     BlockPos altarPos, Ingredient ingredient, int count,
                                                     @Nullable ExtractionLedger ledger) {
        return ensureMaterialAvailable(player, altarDim, altarPos, ingredient, count, ledger, null);
    }

    /** 复用规划阶段选定的存储端点执行取料或账本预留，避免重新解析丢失无线终端上下文。 */
    public static ItemStack ensureMaterialAvailable(ServerPlayer player, ResourceKey<Level> altarDim,
                                                     BlockPos altarPos, Ingredient ingredient, int count,
                                                     @Nullable ExtractionLedger ledger,
                                                     @Nullable CraftStorageEndpoint preferredEndpoint) {
        if (ledger != null) {
            CraftStorageEndpoint endpoint = preferredEndpoint != null
                    ? preferredEndpoint : ledger.storageEndpoint();
            if (ledger.usesTaskAccount()) return ledger.reserveAssigned(ingredient, count, player, endpoint);
            List<CraftStorageEndpoint> candidates = new ArrayList<>();
            if (endpoint != null) {
                ItemStack preferred = ledger.reserve(
                        ingredient, count, endpoint, player, altarDim, altarPos);
                if (!preferred.isEmpty()) return preferred;
                candidates.add(endpoint);
            }
            for (CraftStorageEndpoint resolved :
                    CraftEndpointSelection.resolveEndpointCandidatesForCraft(player, altarDim, altarPos)) {
                boolean duplicate = candidates.stream().anyMatch(existing ->
                        endpointEquals(existing, resolved));
                if (!duplicate) candidates.add(resolved);
            }
            if (candidates.isEmpty()) {
                return ledger.reserve(ingredient, count, (CraftStorageEndpoint) null, player, altarDim, altarPos);
            }
            int firstUntried = endpoint == null ? 0 : 1;
            for (int i = firstUntried; i < candidates.size(); i++) {
                ItemStack reserved = ledger.reserve(ingredient, count, candidates.get(i), player, altarDim, altarPos);
                if (!reserved.isEmpty()) return reserved;
            }
            return ItemStack.EMPTY;
        }

        for (CraftStorageEndpoint candidate :
                CraftEndpointSelection.resolveEndpointCandidatesForCraft(player, altarDim, altarPos)) {
            ItemStack extracted = candidate.extractMatching(player, ingredient, count, false)
                    .extractedStacks().stream().findFirst().orElse(ItemStack.EMPTY);
            if (!extracted.isEmpty()) return extracted;
        }
        return extractFromPlayerInventoryAggregated(player, ingredient, count);
    }

    private static boolean endpointEquals(CraftStorageEndpoint left,
                                          CraftStorageEndpoint right) {
        if (left == right) return true;
        try {
            return left.session().reference().equals(right.session().reference());
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
