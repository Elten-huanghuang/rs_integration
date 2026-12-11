package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.ArrayList;
import java.util.List;

/** 在各目标结算前暂存从库存提取的任务物品。 */
public final class QuestSubmissionEscrow implements AutoCloseable {

    record Entry(long taskId, int count, ExtractionLedger.ReservationToken token) {}

    private final ExtractionLedger ledger = ExtractionLedger.external();
    private final List<Entry> entries = new ArrayList<>();
    private final ServerPlayer player;
    private final CraftStorageEndpoint endpoint;
    private boolean committed;

    QuestSubmissionEscrow(ServerPlayer player, CraftStorageEndpoint endpoint) {
        this.player = player;
        this.endpoint = endpoint;
        this.ledger.setStorageEndpoint(this.endpoint);
    }

    boolean reserve(long taskId, Ingredient ingredient, int count) {
        int mark = ledger.reservationMark();
        int reserved = ledger.reserveUpToFromInventoryThenEndpoint(ingredient, count, player, endpoint, true);
        if (reserved != count) {
            ledger.cancelReservationsSince(mark);
            return false;
        }
        entries.add(new Entry(taskId, count, ledger.tokenSince(mark)));
        return true;
    }

    boolean commit() {
        try (QuestInventorySubmissionContext.Scope ignored = QuestInventorySubmissionContext.open()) {
            committed = ledger.commitToEndpoint(endpoint, player);
        }
        return committed;
    }

    Entry entry(long taskId) {
        if (!committed) throw new IllegalStateException("escrow is not committed");
        return entries.stream().filter(entry -> entry.taskId() == taskId).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown task " + taskId));
    }

    List<ItemStack> committedStacks(Entry entry) {
        return ledger.committedStacks(entry.token());
    }

    void settle(Entry entry) {
        ledger.settleCommitted(entry.token());
    }

    @Override
    public void close() {
        if (!committed) {
            ledger.close();
            return;
        }
        if (ledger.size() > 0) ledger.rollback(player);
    }
}
