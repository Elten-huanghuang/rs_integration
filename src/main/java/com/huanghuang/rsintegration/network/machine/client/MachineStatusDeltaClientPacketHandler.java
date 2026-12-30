package com.huanghuang.rsintegration.network.machine.client;

import com.huanghuang.rsintegration.machine.client.data.MachineStatusCache;
import com.huanghuang.rsintegration.network.machine.MachineStatusDeltaPacket;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class MachineStatusDeltaClientPacketHandler {
    private MachineStatusDeltaClientPacketHandler() {}

    public static void register() {
        ClientPacketBridge.bind(MachineStatusDeltaPacket.class, MachineStatusDeltaClientPacketHandler::handle);
    }

    private static void handle(MachineStatusDeltaPacket packet) {
        MachineStatusCache cache = MachineStatusCache.getInstance();
        if (!cache.acceptSequence(packet.sequence())) return;
        for (var entry : packet.entries()) {
            if (entry.removed()) cache.remove(entry.dim(), entry.pos());
            else cache.put(entry.dim(), entry.pos(), entry.status());
        }
    }
}
