package com.huanghuang.rsintegration.network.packet;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 服务端→客户端网络包的通用客户端分派桥。
 * 包定义只向此桥分发，不反向依赖各客户端处理器或界面类，同时保证专用服务端完全隔离客户端类。
 */
public final class ClientPacketBridge {
    private static final Map<Class<?>, Consumer<Object>> HANDLERS = new ConcurrentHashMap<>();

    private ClientPacketBridge() {}

    @SuppressWarnings("unchecked")
    public static <P> void bind(Class<P> packetType, Consumer<P> handler) {
        HANDLERS.put(packetType, (Consumer<Object>) handler);
    }

    public static void dispatch(Object packet) {
        if (packet == null) return;
        Consumer<Object> handler = HANDLERS.get(packet.getClass());
        if (handler != null) {
            handler.accept(packet);
        }
    }
}
