package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.util.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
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
    @Nullable private final RuntimeMaterialAccount account;

    MaterialAccess(@Nullable RuntimeMaterialAccount account) { this.account = account; }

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

    /**
     * 同步补齐普通合成中间物。实体机器和虚拟工作流必须由外层 DAG 统一规划，
     * 这里仅允许通用合成配方内联执行。
     */
    private static boolean tryResolveGenericChainInline(
            ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
            Ingredient ingredient, int count) {
        Map<StackKey, Long> available = MaterialSources.listAllAvailable(player, endpoint);
        List<IngredientSpec> specs = List.of(new IngredientSpec(ingredient, count));
        List<String> missing = new ArrayList<>();
        List<ResourceLocation> genericSteps = CraftingResolver.resolveStepsForSpecs(
                specs, available, player.serverLevel(), missing);
        if (!missing.isEmpty()) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI] tryResolveGenericChainInline: generic resolver could not resolve: {}",
                    missing);
            return false;
        }
        if (genericSteps.isEmpty()) return false;

        CraftChatNotifier.sendInfo(player, "rsi.generic.info.auto_crafting", genericSteps.size());
        List<ResolutionStep> wrapped = new ArrayList<>(genericSteps.size());
        for (ResourceLocation id : genericSteps) {
            wrapped.add(new ResolutionStep(id, ModType.GENERIC,
                    new ResourceLocation("minecraft:crafting")));
        }
        return FlatCraftExecutor.executeCraftingSteps(player, wrapped, endpoint);
    }

    /** 带账本版本：ledger 非空时仅记账预留而不物理提取；内联补齐中间品仍即时写入存储。 */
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
        return accessMaterial(player, altarDim, altarPos, ingredient, count, ledger, preferredEndpoint, true);
    }

    /** 上层负责补料的流程仅预留现货；失败交由上层处理，取料栈内不再次规划执行。 */
    public static ItemStack reserveAvailable(ServerPlayer player, ResourceKey<Level> dimension, BlockPos pos,
            Ingredient ingredient, int count, ExtractionLedger ledger) {
        return accessMaterial(player, dimension, pos, ingredient, count, ledger, null, false);
    }

    private static ItemStack accessMaterial(ServerPlayer player, ResourceKey<Level> altarDim, BlockPos altarPos,
            Ingredient ingredient, int count, @Nullable ExtractionLedger ledger,
            @Nullable CraftStorageEndpoint preferredEndpoint, boolean allowInlineCraft) {
        if (ledger != null) {
            CraftStorageEndpoint endpoint = preferredEndpoint != null
                    ? preferredEndpoint : ledger.storageEndpoint();
            if (ledger.usesTaskAccount()) return ledger.reserve(ingredient, count, endpoint, player, altarDim, altarPos);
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
            ItemStack reserved = ItemStack.EMPTY;
            if (candidates.isEmpty()) {
                reserved = ledger.reserve(
                        ingredient, count, (CraftStorageEndpoint) null,
                        player, altarDim, altarPos);
            } else {
                int firstUntried = endpoint == null ? 0 : 1;
                for (int i = firstUntried; i < candidates.size(); i++) {
                    CraftStorageEndpoint candidate = candidates.get(i);
                    reserved = ledger.reserve(
                            ingredient, count, candidate, player, altarDim, altarPos);
                    if (!reserved.isEmpty()) {
                        endpoint = candidate;
                        break;
                    }
                }
            }
            if (!reserved.isEmpty()) return reserved;

            if (allowInlineCraft && RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get() && !ingredient.isEmpty()
                    && !candidates.isEmpty()) {
                for (CraftStorageEndpoint candidate : candidates) {
                    if (!tryResolveGenericChainInline(player, candidate, ingredient, count)) continue;
                    // 内联补齐写入了新中间品，需刷新账本缓存的网络快照后再预留。
                    ledger.invalidateNetworkSnapshot();
                    reserved = ledger.reserve(ingredient, count, candidate,
                            player, altarDim, altarPos);
                    if (!reserved.isEmpty()) {
                        endpoint = candidate;
                        return reserved;
                    }
                }
            }
            return ItemStack.EMPTY;
        }

        List<CraftStorageEndpoint> candidates = CraftEndpointSelection.resolveEndpointCandidatesForCraft(
                player, altarDim, altarPos);
        CraftStorageEndpoint endpoint = null;
        ItemStack result = ItemStack.EMPTY;
        for (CraftStorageEndpoint candidate : candidates) {
            result = candidate.extractMatching(player, ingredient, count, false)
                    .extractedStacks().stream().findFirst().orElse(ItemStack.EMPTY);
            if (!result.isEmpty()) {
                endpoint = candidate;
                break;
            }
        }
        if (!result.isEmpty()) return result;
        result = extractFromPlayerInventoryAggregated(player, ingredient, count);
        if (!result.isEmpty()) return result;

        if (!allowInlineCraft || !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) return ItemStack.EMPTY;
        if (ingredient.isEmpty()) return ItemStack.EMPTY;
        boolean crafted = false;
        for (CraftStorageEndpoint candidate : candidates) {
            if (!tryResolveGenericChainInline(player, candidate, ingredient, count)) continue;
            endpoint = candidate;
            crafted = true;
            break;
        }
        if (!crafted) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.auto_craft_failed");
            return ItemStack.EMPTY;
        }

        for (CraftStorageEndpoint candidate : candidates) {
            MaterialSources.invalidateFor(player, candidate);
            result = candidate.extractMatching(player, ingredient, count, false)
                    .extractedStacks().stream().findFirst().orElse(ItemStack.EMPTY);
            if (!result.isEmpty()) break;
        }
        if (!result.isEmpty()) return result;
        result = extractFromPlayerInventoryAggregated(player, ingredient, count);
        if (!result.isEmpty()) return result;
        return ItemStack.EMPTY;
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
