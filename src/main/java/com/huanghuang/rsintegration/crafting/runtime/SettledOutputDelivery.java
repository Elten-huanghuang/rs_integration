package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Optional;
import java.util.UUID;

/** 未知的写入单独对账；调用方只能交付已确认未入库的实物。 */
final class SettledOutputDelivery {
    private SettledOutputDelivery() {}

    static Optional<ItemStack> store(MinecraftServer server, UUID craftId, UUID owner,
                                     @Nullable CraftStorageEndpoint endpoint, @Nullable ServerPlayer actor,
                                     ItemStack stack) {
        if (endpoint == null || actor == null || stack.isEmpty()) return Optional.of(stack);
        String diagnostic;
        try {
            var result = CraftStorageEndpoint.insertInternal(endpoint, actor, stack.copy(), false);
            if (result != null && result.kind() == StorageOperationResult.Kind.INSERT
                    && result.mode() == StorageOperationMode.PERFORM
                    && result.requestedAmount() == stack.getCount()) {
                var remainder = result.remainder();
                if (remainder.isPresent() && result.transferredAmount().orElse(-1L)
                        == (long) stack.getCount() - remainder.orElseThrow().getCount()) {
                    return remainder;
                }
            }
            diagnostic = result == null ? "missing_receipt" : result.diagnosticCode().name();
        } catch (RuntimeException | LinkageError failure) {
            diagnostic = failure.getClass().getSimpleName();
            RsiCore.LOGGER.error("[RSI-Craft] 任务 {} 写入合成产物失败", craftId, failure);
        }
        UUID attempt = MaterialTransferAuditLedger.get(server).recordUnknownStack(
                craftId, owner, stack, "settled_output_insert_unknown:" + diagnostic);
        RsiCore.LOGGER.error("[RSI-Craft] 任务 {} 产物写入结果不明，已登记对账 {}", craftId, attempt);
        return Optional.empty();
    }
}
