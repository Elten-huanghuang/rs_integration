package com.huanghuang.rsintegration.core;

import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * 物品、菜单与创造标签的底层注册句柄容器。
 *
 * <p>仅依赖 Minecraft/Forge 类型，不反向引用上层业务物品实现；
 * 实际构造工厂由顶层 {@code ModItems} 在模组初始化时装配。</p>
 */
public final class RsiItems {
    private static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, RsiCore.MOD_ID);
    private static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, RsiCore.MOD_ID);

    private static volatile Supplier<? extends Item> alchemistInkFactory = missing("alchemist_ink_fluid");
    private static volatile Supplier<? extends Item> fluidRefundFactory = missing("fluid_refund");
    private static volatile Supplier<? extends Item> orderTerminalFactory = missing("order_terminal");
    private static volatile Supplier<? extends Item> resonantExperienceWandFactory = missing("resonant_experience_wand");
    private static volatile Supplier<? extends Item> infinityWaterDiskFactory = missing("infinity_water_disk");
    private static volatile Supplier<? extends Item> infinityLavaDiskFactory = missing("infinity_lava_disk");
    private static volatile Supplier<? extends Item> huangLoveDollFactory = missing("huang_love_doll");
    private static volatile Supplier<? extends Item> kkDollFactory = missing("kk_doll");
    private static volatile Supplier<? extends Item> lovinDollFactory = missing("lovin_doll");
    private static volatile Supplier<? extends Item> gooseDollFactory = missing("goose_doll");
    private static volatile Supplier<? extends Item> phoebeDollFactory = missing("phoebe_doll");
    private static volatile Supplier<? extends Item> mobModelDollFactory = missing("mob_model_doll");
    private static volatile Supplier<? extends MenuType<?>> resonanceBackpackFactory = missing("resonance_backpack");

    public static RegistryObject<Item> RESONANCE_STORAGE_DISK;
    public static RegistryObject<Item> DIMENSIONAL_RESONANCE_DISK;
    public static RegistryObject<Item> RS_VOID_UPGRADE;
    public static RegistryObject<Item> UNIFIED_STORAGE_DISK;
    public static RegistryObject<Item> RESONANT_MANA_POOL;
    public static RegistryObject<Item> RESONANT_SOURCE_TANK;
    public static RegistryObject<Item> RESONANT_ESSENTIA_JAR;
    public static RegistryObject<Item> RESONANT_VIS_RELAY;

    public static final RegistryObject<Item> ALCHEMIST_INK_FLUID =
            ITEMS.register("alchemist_ink_fluid", () -> alchemistInkFactory.get());
    public static final RegistryObject<Item> FLUID_REFUND =
            ITEMS.register("fluid_refund", () -> fluidRefundFactory.get());
    @SuppressWarnings("unused")
    private static final RegistryObject<Item> SKIP_LIFE_ICON =
            ITEMS.register("skip_life_icon", () -> new Item(new Item.Properties()));
    public static final RegistryObject<Item> ORDER_TERMINAL =
            ITEMS.register("order_terminal", () -> orderTerminalFactory.get());
    public static final RegistryObject<Item> RESONANT_EXPERIENCE_WAND =
            ITEMS.register("resonant_experience_wand", () -> resonantExperienceWandFactory.get());
    public static final RegistryObject<Item> INFINITY_WATER_DISK =
            ITEMS.register("infinity_water_disk", () -> infinityWaterDiskFactory.get());
    public static final RegistryObject<Item> INFINITY_LAVA_DISK =
            ITEMS.register("infinity_lava_disk", () -> infinityLavaDiskFactory.get());
    public static final RegistryObject<Item> HUANG_LOVE_DOLL =
            ITEMS.register("huang_love_doll", () -> huangLoveDollFactory.get());
    public static final RegistryObject<Item> KK_DOLL =
            ITEMS.register("kk_doll", () -> kkDollFactory.get());
    public static final RegistryObject<Item> LOVIN_DOLL =
            ITEMS.register("lovin_doll", () -> lovinDollFactory.get());
    public static final RegistryObject<Item> GOOSE_DOLL =
            ITEMS.register("goose_doll", () -> gooseDollFactory.get());
    public static final RegistryObject<Item> PHOEBE_DOLL =
            ITEMS.register("phoebe_doll", () -> phoebeDollFactory.get());
    public static final RegistryObject<Item> MOB_MODEL_DOLL =
            ITEMS.register("mob_model_doll", () -> mobModelDollFactory.get());
    public static final RegistryObject<MenuType<?>> RESONANCE_BACKPACK =
            MENUS.register("resonance_backpack", () -> resonanceBackpackFactory.get());

    public static volatile RegistryObject<CreativeModeTab> RSI_TAB;

    private RsiItems() {}

    private static <T> Supplier<T> missing(String id) {
        return () -> {
            throw new IllegalStateException("RsiItems factory not bound for " + id);
        };
    }

    public static void bindCoreFactories(
            Supplier<? extends Item> alchemistInk,
            Supplier<? extends Item> fluidRefund,
            Supplier<? extends Item> orderTerminal,
            Supplier<? extends Item> resonantExperienceWand,
            Supplier<? extends Item> infinityWaterDisk,
            Supplier<? extends Item> infinityLavaDisk,
            Supplier<? extends Item> huangLoveDoll,
            Supplier<? extends Item> kkDoll,
            Supplier<? extends Item> lovinDoll,
            Supplier<? extends Item> gooseDoll,
            Supplier<? extends Item> phoebeDoll,
            Supplier<? extends Item> mobModelDoll,
            Supplier<? extends MenuType<?>> resonanceBackpack,
            RegistryObject<CreativeModeTab> rsiTab) {
        alchemistInkFactory = Objects.requireNonNull(alchemistInk);
        fluidRefundFactory = Objects.requireNonNull(fluidRefund);
        orderTerminalFactory = Objects.requireNonNull(orderTerminal);
        resonantExperienceWandFactory = Objects.requireNonNull(resonantExperienceWand);
        infinityWaterDiskFactory = Objects.requireNonNull(infinityWaterDisk);
        infinityLavaDiskFactory = Objects.requireNonNull(infinityLavaDisk);
        huangLoveDollFactory = Objects.requireNonNull(huangLoveDoll);
        kkDollFactory = Objects.requireNonNull(kkDoll);
        lovinDollFactory = Objects.requireNonNull(lovinDoll);
        gooseDollFactory = Objects.requireNonNull(gooseDoll);
        phoebeDollFactory = Objects.requireNonNull(phoebeDoll);
        mobModelDollFactory = Objects.requireNonNull(mobModelDoll);
        resonanceBackpackFactory = Objects.requireNonNull(resonanceBackpack);
        RSI_TAB = Objects.requireNonNull(rsiTab);
    }

    public static void init(IEventBus modBus) {
        ITEMS.register(modBus);
        MENUS.register(modBus);
    }

    public static RegistryObject<Item> registerOptionalItem(String name, Supplier<? extends Item> supplier) {
        return ITEMS.register(name, supplier);
    }
}
