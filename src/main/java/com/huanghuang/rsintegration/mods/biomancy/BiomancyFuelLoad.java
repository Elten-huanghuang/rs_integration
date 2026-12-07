package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** 只有启动被拒绝且机器营养状态恢复后，燃料才可以按原账本退回。 */
final class BiomancyFuelLoad {
    private final CraftStorageEndpoint endpoint;
    private final ServerPlayer player;
    private final List<ExtractionLedger> committed = new ArrayList<>();

    BiomancyFuelLoad(@Nullable CraftStorageEndpoint endpoint, ServerPlayer player) {
        this.endpoint = endpoint;
        this.player = player;
    }

    void track(ExtractionLedger ledger) {
        committed.add(ledger);
    }

    void finish(boolean restored) {
        for (ExtractionLedger ledger : committed) {
            if (restored) ledger.refundCommittedToEndpoint(endpoint, player);
            else ledger.settleAllCommitted();
        }
        committed.clear();
    }
}
