package com.huanghuang.rsintegration.core;

import net.minecraft.world.level.block.Block;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.Objects;
import java.util.function.Supplier;

/** 方块底层注册句柄容器，不依赖上层方块实现。 */
public final class RsiBlocks {
    private static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, RsiCore.MOD_ID);

    private static volatile Supplier<? extends Block> manaPoolFactory = () -> {
        throw new IllegalStateException("RsiBlocks factory not bound for resonant_mana_pool");
    };
    private static volatile Supplier<? extends Block> sourceTankFactory = () -> {
        throw new IllegalStateException("RsiBlocks factory not bound for resonant_source_tank");
    };
    private static volatile Supplier<? extends Block> essentiaJarFactory = () -> {
        throw new IllegalStateException("RsiBlocks factory not bound for resonant_essentia_jar");
    };
    private static volatile Supplier<? extends Block> visRelayFactory = () -> {
        throw new IllegalStateException("RsiBlocks factory not bound for resonant_vis_relay");
    };

    public static final RegistryObject<Block> RESONANT_MANA_POOL =
            BLOCKS.register("resonant_mana_pool", () -> manaPoolFactory.get());
    public static final RegistryObject<Block> RESONANT_SOURCE_TANK =
            BLOCKS.register("resonant_source_tank", () -> sourceTankFactory.get());
    public static final RegistryObject<Block> RESONANT_ESSENTIA_JAR =
            BLOCKS.register("resonant_essentia_jar", () -> essentiaJarFactory.get());
    public static final RegistryObject<Block> RESONANT_VIS_RELAY =
            BLOCKS.register("resonant_vis_relay", () -> visRelayFactory.get());

    private RsiBlocks() {}

    public static void bindFactories(Supplier<? extends Block> manaPool,
                                     Supplier<? extends Block> sourceTank,
                                     Supplier<? extends Block> essentiaJar,
                                     Supplier<? extends Block> visRelay) {
        manaPoolFactory = Objects.requireNonNull(manaPool);
        sourceTankFactory = Objects.requireNonNull(sourceTank);
        essentiaJarFactory = Objects.requireNonNull(essentiaJar);
        visRelayFactory = Objects.requireNonNull(visRelay);
    }

    public static void init(IEventBus modBus) {
        BLOCKS.register(modBus);
    }
}
