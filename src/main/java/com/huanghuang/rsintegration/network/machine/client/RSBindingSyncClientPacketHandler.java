package com.huanghuang.rsintegration.network.machine.client;
import com.huanghuang.rsintegration.network.machine.RSBindingSyncPacket;

import com.huanghuang.rsintegration.machine.client.BeyondDimensionsMachineHubClient;
import com.huanghuang.rsintegration.mods.ironfurnaces.client.IronFurnaceJeiRefresh;
import com.huanghuang.rsintegration.machine.client.MachineHub;
import com.huanghuang.rsintegration.machine.client.BindingSyncChunkAccumulator;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;

import java.util.List;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

@OnlyIn(Dist.CLIENT)
public final class RSBindingSyncClientPacketHandler {
    private RSBindingSyncClientPacketHandler() {}

    public static void register() {
        ClientPacketBridge.bind(
                RSBindingSyncPacket.class, RSBindingSyncClientPacketHandler::handle);
    }

    public static void handle(RSBindingSyncPacket packet) {        List<BindingInfo> complete = BindingSyncChunkAccumulator.accept(
                packet.generation(), packet.chunkIndex(), packet.totalChunks(),
                packet.bindings());
        if (complete == null) return;
        BindingCache.getInstance().updateBindings(complete);
        MachineHub.refreshMachines();
        if (ModList.get().isLoaded("beyonddimensions")) {
            BeyondDimensionsMachineHubClient.markAuthoritativeBindingSync();
        }
        if (ModList.get().isLoaded(ModIds.JEI)) {
            IronFurnaceJeiRefresh.refreshIfOpen();
        }
    }
}
