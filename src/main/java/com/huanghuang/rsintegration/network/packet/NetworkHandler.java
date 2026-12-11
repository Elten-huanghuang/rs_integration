package com.huanghuang.rsintegration.network.packet;


import com.huanghuang.rsintegration.RSIntegrationMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/** RSI 的统一网络通道。连接时严格匹配协议版本，各模块负责注册自己的包。 */
public final class NetworkHandler {

    /** 包格式或注册表变更时提升协议版本。 */
    private static final String PROTOCOL_VERSION = "98";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(RSIntegrationMod.MOD_ID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    private NetworkHandler() {}

    /** 初始化时记录通道版本。 */
    public static void init() {
        RSIntegrationMod.LOGGER.info("[RSI-Network] Unified channel ready (protocol v{})", PROTOCOL_VERSION);
    }
}
