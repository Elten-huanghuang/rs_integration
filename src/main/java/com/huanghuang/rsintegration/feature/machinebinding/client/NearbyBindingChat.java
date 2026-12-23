package com.huanghuang.rsintegration.feature.machinebinding.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.machinebinding.NearbyBindingResultPacket;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 保留自身消息的可变根组件，通过原版重排接口真正展开和折叠。 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, value = Dist.CLIENT)
public final class NearbyBindingChat {
    private static final Map<UUID, MutableComponent> MESSAGES = new LinkedHashMap<>();

    private NearbyBindingChat() {}

    public static void register() {
        ClientPacketBridge.bind(NearbyBindingResultPacket.class, NearbyBindingChat::accept);
    }

    public static void accept(NearbyBindingResultPacket packet) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.gui == null) return;
        MutableComponent message = MESSAGES.get(packet.batchId());
        if (message == null) {
            if (!packet.initial()) return;
            message = Component.empty().append(packet.message());
            MESSAGES.put(packet.batchId(), message);
            while (MESSAGES.size() > 8) MESSAGES.remove(MESSAGES.keySet().iterator().next());
            // message 已由服务端 RsiChatNotifier 统一格式化，保留根组件供后续更新。
            minecraft.gui.getChat().addMessage(message);
        } else {
            message.getSiblings().clear();
            message.append(packet.message());
            minecraft.gui.getChat().rescaleChat();
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        MESSAGES.clear();
    }
}
