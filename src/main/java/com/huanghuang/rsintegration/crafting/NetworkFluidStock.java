package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageFluidKey;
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

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 端点原生流体快照与提取/退款凭据转换工具，与任务账户无耦合。 */
public final class NetworkFluidStock {
    private NetworkFluidStock() {}

    /** 同一端点的原生流体替换其物品视图中的内部凭据，不能叠加两份 mB。 */
    public static StorageSnapshotResult withNativeStock(CraftStorageEndpoint endpoint, ServerPlayer player,
            @Nullable Set<Item> types, StorageSnapshotResult items) {
        if (!items.successful() || !RsiItems.ALCHEMIST_INK_FLUID.isPresent()
                || types != null && !types.contains(RsiItems.ALCHEMIST_INK_FLUID.get())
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
    public static StorageOperationResult extractNetwork(CraftStorageEndpoint endpoint, ServerPlayer player,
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

    public static StorageOperationResult refundNetwork(CraftStorageEndpoint endpoint, ServerPlayer player, ItemStack token) {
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
}
