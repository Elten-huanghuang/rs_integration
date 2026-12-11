package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import net.minecraftforge.network.simple.SimpleChannel;

/** 兼容通道句柄；数据包注册已迁移至 {@code crafting.wiring.CraftNetworkRegistry}。 */
public final class BatchCraftNetworkHandler {

    public static final SimpleChannel CHANNEL = NetworkHandler.CHANNEL;

    private BatchCraftNetworkHandler() {}
}
