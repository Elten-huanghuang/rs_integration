package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 单台机器的自动化设置。增量为零切换禁用状态，正负一调整使用优先级。 */
public record MachineAutomationBlockTogglePacket(MachineFavoriteKey key, int priorityDelta) {
    public MachineAutomationBlockTogglePacket(MachineFavoriteKey key) {
        this(key, 0);
    }


    public static void encode(MachineAutomationBlockTogglePacket packet, FriendlyByteBuf buf) {
        packet.key.encode(buf);
        buf.writeByte(packet.priorityDelta);
    }

    public static MachineAutomationBlockTogglePacket decode(FriendlyByteBuf buf) {
        return new MachineAutomationBlockTogglePacket(MachineFavoriteKey.decode(buf), buf.readByte());
    }

    public static void handle(MachineAutomationBlockTogglePacket packet,
                              Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player != null) {
            context.enqueueWork(() -> {
                var binding = AltarBindingRegistry.findBindingEntry(
                        player, packet.key.dimension(), packet.key.pos());
                if (binding == null || !packet.key.blockKey().equals(binding.blockKey())) {
                    return;
                }
                if (packet.priorityDelta != 0) {
                    if (Math.abs(packet.priorityDelta) != 1) return;
                    var data = MachineFavoritesSavedData.get(player.server);
                    int current = data.priority(player.getUUID(), packet.key);
                    int next = current + packet.priorityDelta;
                    if (data.setPriority(player.getUUID(), packet.key, next)) {
                        // 优先级属于玩家的选择策略，原始机器扫描仍然有效。
                        MachineFavoritesSyncPacket.sendPriority(player, packet.key, next);
                    }
                    return;
                }
                MachineFavoritesSavedData.ToggleResult result =
                        MachineFavoritesSavedData.get(player.server)
                                .toggleBlocked(player.getUUID(), packet.key);
                AltarBindingRegistry.invalidateScanCache();
                player.displayClientMessage(Component.translatable(
                        result == MachineFavoritesSavedData.ToggleResult.ADDED
                                ? "rsi.machine.automation_blocked"
                                : "rsi.machine.automation_enabled"), true);
                MachineFavoritesSyncPacket.sendTo(player);
            });
        }
        context.setPacketHandled(true);
    }
}
