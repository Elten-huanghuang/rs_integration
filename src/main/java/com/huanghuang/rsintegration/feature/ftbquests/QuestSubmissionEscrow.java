package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.ArrayList;
import java.util.List;

/** 在各目标结算前暂存从库存提取的任务物品。 */
public final class QuestSubmissionEscrow implements AutoCloseable {

    record Entry(long taskId, int count, ExtractionLedger.ReservationToken token, List<QuestWallet.Part> coins) {}

    private final ExtractionLedger ledger = ExtractionLedger.external();
    private final List<Entry> entries = new ArrayList<>();
    private final ServerPlayer player;
    private final CraftStorageEndpoint endpoint;
    private final QuestWallet wallet;
    private boolean committed;

    QuestSubmissionEscrow(ServerPlayer player, CraftStorageEndpoint endpoint) {
        this.player = player;
        this.endpoint = endpoint;
        this.wallet = QuestWallet.open(player);
    }

    boolean reserve(long taskId, Ingredient ingredient, int count) {
        return reserve(taskId, ingredient, count, true) == count;
    }

    /** 原生单项提交允许部分进度，不从扩展背包扣料。 */
    int reserveNative(long taskId, Ingredient ingredient, int count) {
        return reserve(taskId, ingredient, count, false);
    }

    private int reserve(long taskId, Ingredient ingredient, int count, boolean wholeQuest) {
        int mark = ledger.reservationMark();
        // 有钱包时先让账本计算扣除既有预留后的随身库存，再由钱包补足，最后才访问共享网络。
        int reserved = ledger.reserveUpToFromInventoryThenEndpoint(
                ingredient, count, player, wallet == null ? endpoint : null, wholeQuest);
        List<QuestWallet.Part> coins = wallet == null || reserved >= count
                ? List.of() : wallet.reserve(ingredient, count - reserved);
        for (var part : coins) reserved += part.stack().getCount();
        if (wallet != null && reserved < count && endpoint != null) {
            reserved += ledger.reserveUpToFromInventoryThenEndpoint(
                    ingredient, count - reserved, player, endpoint, wholeQuest);
        }
        if (reserved <= 0 || (wholeQuest && reserved != count)) {
            ledger.cancelReservationsSince(mark);
            if (!coins.isEmpty()) wallet.restore(coins);
            return 0;
        }
        entries.add(new Entry(taskId, reserved, ledger.tokenSince(mark), coins));
        return reserved;
    }

    boolean commit() {
        try (QuestInventorySubmissionContext.Scope ignored = QuestInventorySubmissionContext.open()) {
            if (!ledger.commitToEndpoint(endpoint, player)) return false;
            // 扣料回调可能换掉钱包。快照失效时由 close 退回已扣的普通材料。
            committed = entries.stream().allMatch(entry -> entry.coins().isEmpty()) || wallet.commit();
            return committed;
        }
    }

    Entry entry(long taskId) {
        if (!committed) throw new IllegalStateException("escrow is not committed");
        return entries.stream().filter(entry -> entry.taskId() == taskId).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown task " + taskId));
    }

    List<ItemStack> committedStacks(Entry entry) {
        List<ItemStack> stacks = new ArrayList<>(ledger.committedStacks(entry.token()));
        for (var part : entry.coins()) stacks.add(part.stack().copy());
        return stacks;
    }

    void settle(Entry entry) {
        ledger.settleCommitted(entry.token());
        entries.remove(entry);
    }

    @Override
    public void close() {
        try {
            if (!committed) return;
            committed = false;
            var refunds = entries.stream().flatMap(entry -> entry.coins().stream()).toList();
            if (refunds.isEmpty()) return;
            wallet.restore(refunds);
            if (!wallet.commit()) {
                // 钱包被替换或被其他回调修改，不能用旧快照覆盖新物品。
                var recovery = CraftItemRecovery.get(player.server);
                for (var part : refunds) recovery.retain(player.getUUID(), part.stack());
            }
        } finally {
            if (ledger.isCommitted() && ledger.size() > 0) ledger.refundCommittedToEndpoint(endpoint, player);
            ledger.close();
        }
    }
}
