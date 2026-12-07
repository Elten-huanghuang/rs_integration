package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.ExtractionLedger.ReservationToken;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** 只有启动被拒绝且机器营养状态恢复后，燃料才可以按原账本退回。 */
final class BiomancyFuelLoad {
    private final CraftStorageEndpoint endpoint;
    private final ServerPlayer player;
    private final List<CommittedFuel> committed = new ArrayList<>();
    private boolean changedMachine;

    BiomancyFuelLoad(@Nullable CraftStorageEndpoint endpoint, ServerPlayer player) {
        this.endpoint = endpoint;
        this.player = player;
    }

    void track(ExtractionLedger ledger) {
        track(ledger, List.of());
    }

    void track(ExtractionLedger ledger, List<ReservationToken> tokens) {
        committed.add(new CommittedFuel(ledger, new LinkedHashSet<>(tokens)));
    }

    void handingOff(ReservationToken token) {
        committed.get(committed.size() - 1).unplaced().remove(token);
    }

    void changingMachine() {
        changedMachine = true;
    }

    boolean finish(boolean started, boolean consumed, BooleanSupplier restoreMachine) {
        boolean restored = !started && !consumed && (!changedMachine || restoreMachine.getAsBoolean());
        for (CommittedFuel fuel : committed) {
            if (restored) {
                fuel.ledger().refundCommittedToEndpoint(endpoint, player);
            } else {
                // 状态无法恢复时，只退仍未触及机器的预留；其余不重复退。
                for (ReservationToken token : fuel.unplaced()) {
                    fuel.ledger().refundCommittedToEndpoint(token, endpoint, player);
                }
                fuel.ledger().settleAllCommitted();
            }
        }
        committed.clear();
        return restored;
    }

    private record CommittedFuel(ExtractionLedger ledger, Set<ReservationToken> unplaced) {}
}
