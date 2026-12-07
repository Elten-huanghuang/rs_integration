package com.huanghuang.rsintegration.crafting.network;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 公共包只调用此入口，回调只由物理客户端装配。 */
public final class CraftClientPacketBridge {
    private static final Map<Class<?>, Consumer<Object>> HANDLERS = new ConcurrentHashMap<>();

    private CraftClientPacketBridge() {}

    public static <P> void bind(Class<P> type, Consumer<P> handler) {
        if (FMLEnvironment.dist != Dist.CLIENT) return;
        if (HANDLERS.putIfAbsent(type, packet -> handler.accept(type.cast(packet))) != null) {
            throw new IllegalStateException("重复绑定客户端包：" + type.getName());
        }
    }

    public static void enqueue(Object packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> dispatch(packet));
        context.setPacketHandled(true);
    }

    public static void dispatch(Object packet) {
        if (FMLEnvironment.dist != Dist.CLIENT) return;
        var handler = HANDLERS.get(packet.getClass());
        if (handler == null) throw new IllegalStateException("未绑定客户端包：" + packet.getClass().getName());
        handler.accept(packet);
    }
}
