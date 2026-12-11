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

    public static final RegistryObject<Block> RESONANT_MANA_POOL =
            BLOCKS.register("resonant_mana_pool", () -> manaPoolFactory.get());
    public static final RegistryObject<Block> RESONANT_SOURCE_TANK =
            BLOCKS.register("resonant_source_tank", () -> sourceTankFactory.get());

    private RsiBlocks() {}

    public static void bindFactories(Supplier<? extends Block> manaPool,
                                     Supplier<? extends Block> sourceTank) {
        manaPoolFactory = Objects.requireNonNull(manaPool);
        sourceTankFactory = Objects.requireNonNull(sourceTank);
    }

    public static void init(IEventBus modBus) {
        BLOCKS.register(modBus);
    }
}
