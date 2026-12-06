package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.binding.BindingSyncRequestRateLimiter;
import com.huanghuang.rsintegration.network.binding.MachineBindingSyncBridge;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Client -> server: refresh machine bindings without opening the side-panel
 * storage-cache listener or requesting an item snapshot.
 */
public final class RSBindingSyncRequestPacket {

    public RSBindingSyncRequestPacket() {}

    public static void encode(RSBindingSyncRequestPacket packet, FriendlyByteBuf buf) {}

    public static RSBindingSyncRequestPacket decode(FriendlyByteBuf buf) {
        return new RSBindingSyncRequestPacket();
    }

    public static void handle(RSBindingSyncRequestPacket packet,
                              Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player != null && !(player instanceof FakePlayer)
                && !BindingSyncRequestRateLimiter.isRateLimited(player.getUUID())) {
            context.enqueueWork(() -> {
                if (RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS.get()
                        || ModList.get().isLoaded("beyonddimensions")) {
                    MachineBindingSyncBridge.send(player);
                }
            });
        }
        context.setPacketHandled(true);
    }
}
