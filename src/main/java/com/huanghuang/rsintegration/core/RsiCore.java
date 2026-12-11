package com.huanghuang.rsintegration.core;

import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.config.Configurator;

/** 模组基础身份、日志与事件总线访问点，不依赖任何上层业务包。 */
public final class RsiCore {
    public static final String MOD_ID = "rs_integration";
    public static final String MOD_NAME = "RS Integration";
    public static final Logger LOGGER = LogManager.getLogger(MOD_NAME);
    public static final int[] RS_FLOW_COLORS = {0x3355FF, 0x7733FF, 0xCC33FF, 0x3355FF};

    private static volatile boolean verboseLogging;
    private static volatile IEventBus modBus;

    private RsiCore() {}

    public static void setVerboseLogging(boolean enabled) {
        verboseLogging = enabled;
        Configurator.setLevel(LOGGER.getName(), enabled ? Level.DEBUG : Level.INFO);
    }

    /** 仅当诊断详细日志已启用时输出。 */
    public static void debug(String format, Object... args) {
        if (verboseLogging) {
            LOGGER.debug(format, args);
        }
    }

    /** 在热路径构造诊断参数前检查开关，避免无效字符串和展示物品计算。 */
    public static boolean isDebugLoggingEnabled() {
        return verboseLogging && LOGGER.isDebugEnabled();
    }

    /** 按需获取当前模组事件总线，避免仅访问 LOGGER 时触发 Forge 加载上下文初始化。 */
    public static IEventBus modBus() {
        IEventBus bus = modBus;
        if (bus != null) return bus;
        FMLJavaModLoadingContext context = FMLJavaModLoadingContext.get();
        if (context == null) {
            throw new IllegalStateException("Mod event bus is unavailable outside Forge mod loading");
        }
        bus = context.getModEventBus();
        modBus = bus;
        return bus;
    }
}
