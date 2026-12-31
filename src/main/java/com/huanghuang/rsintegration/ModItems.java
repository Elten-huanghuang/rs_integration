package com.huanghuang.rsintegration;

import com.huanghuang.rsintegration.core.RsiBlocks;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.doll.PhoebeJourney;
import com.huanghuang.rsintegration.feature.doll.DollBlockItem;
import com.huanghuang.rsintegration.feature.doll.DollRegistry;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import com.huanghuang.rsintegration.feature.foodorder.FoodOrderTerminalItem;
import com.huanghuang.rsintegration.feature.experience.ResonantExperienceWandItem;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import com.huanghuang.rsintegration.crafting.recovery.FluidRefundItem;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackContainer;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.function.Supplier;

public final class ModItems {

    private static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, RsiCore.MOD_ID);

    /** Optional RS-owned entries are registered only by RSOptionalBootstrap. */
    public static RegistryObject<Item> RESONANCE_STORAGE_DISK;
    public static RegistryObject<Item> DIMENSIONAL_RESONANCE_DISK;
    public static RegistryObject<Item> RS_VOID_UPGRADE;
    public static RegistryObject<Item> UNIFIED_STORAGE_DISK;
    public static RegistryObject<Item> RESONANT_MANA_POOL;
    public static RegistryObject<Item> RESONANT_SOURCE_TANK;
    public static RegistryObject<Item> RESONANT_ESSENTIA_JAR;
    public static RegistryObject<Item> RESONANT_VIS_RELAY;
    public static final RegistryObject<Item> ALCHEMIST_INK_FLUID = RsiItems.ALCHEMIST_INK_FLUID;
    public static final RegistryObject<Item> FLUID_REFUND = RsiItems.FLUID_REFUND;
    public static final RegistryObject<Item> ORDER_TERMINAL = RsiItems.ORDER_TERMINAL;
    public static final RegistryObject<Item> RESONANT_EXPERIENCE_WAND = RsiItems.RESONANT_EXPERIENCE_WAND;
    public static final RegistryObject<Item> INFINITY_WATER_DISK = RsiItems.INFINITY_WATER_DISK;
    public static final RegistryObject<Item> INFINITY_LAVA_DISK = RsiItems.INFINITY_LAVA_DISK;
    public static final RegistryObject<Item> HUANG_LOVE_DOLL = RsiItems.HUANG_LOVE_DOLL;
    public static final RegistryObject<Item> KK_DOLL = RsiItems.KK_DOLL;
    public static final RegistryObject<Item> LOVIN_DOLL = RsiItems.LOVIN_DOLL;
    public static final RegistryObject<Item> GOOSE_DOLL = RsiItems.GOOSE_DOLL;
    public static final RegistryObject<Item> MOB_MODEL_DOLL = RsiItems.MOB_MODEL_DOLL;
    public static final RegistryObject<MenuType<?>> RESONANCE_BACKPACK = RsiItems.RESONANCE_BACKPACK;

    public static final RegistryObject<CreativeModeTab> RSI_TAB = TABS.register("main",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.rs_integration.main"))
                    .icon(() -> new ItemStack(RESONANCE_STORAGE_DISK == null
                            ? Items.CHEST : RESONANCE_STORAGE_DISK.get()))
                    .displayItems((params, output) -> {
                        output.accept(ORDER_TERMINAL.get());
                        output.accept(RESONANT_EXPERIENCE_WAND.get());
                        output.accept(KK_DOLL.get());
                        output.accept(GOOSE_DOLL.get());
                        if (PhoebeJourney.loaded()) output.accept(RsiItems.PHOEBE_DOLL.get());
                        if (RESONANCE_STORAGE_DISK != null) {
                            output.accept(RESONANCE_STORAGE_DISK.get());
                        }
                        if (DIMENSIONAL_RESONANCE_DISK != null) {
                            output.accept(DIMENSIONAL_RESONANCE_DISK.get());
                        }
                        if (RESONANT_MANA_POOL != null) {
                            output.accept(RESONANT_MANA_POOL.get());
                        }
                        if (RESONANT_SOURCE_TANK != null) {
                            output.accept(RESONANT_SOURCE_TANK.get());
                        }
                        if (RESONANT_ESSENTIA_JAR != null) {
                            output.accept(RESONANT_ESSENTIA_JAR.get());
                        }
                        if (RESONANT_VIS_RELAY != null) {
                            output.accept(RESONANT_VIS_RELAY.get());
                        }
                        if (UnifiedDiskVisibility.visible()) output.accept(UNIFIED_STORAGE_DISK.get());
                        output.accept(INFINITY_WATER_DISK.get());
                        output.accept(INFINITY_LAVA_DISK.get());
                        // Backpack upgrades are only registered when Sophisticated
                        // Backpacks is present. Look them up by registry name so we
                        // never link SophisticatedBackpacksItems (which would throw
                        // NoClassDefFoundError when SB is absent).
                        acceptIfPresent(output, "rs_pickup_upgrade");
                        acceptIfPresent(output, "rs_magnet_upgrade");
                        acceptIfPresent(output, "rs_refill_upgrade");
                        acceptIfPresent(output, "rs_feeding_upgrade");
                        acceptIfPresent(output, "rs_void_upgrade");
                    })
                    .build());

    private ModItems() {}

    private static void acceptIfPresent(CreativeModeTab.Output output, String path) {
        Item item = ForgeRegistries.ITEMS.getValue(
                new ResourceLocation(RsiCore.MOD_ID, path));
        if (item != null && item != Items.AIR) {
            output.accept(item);
        }
    }

    private static volatile Supplier<Item> infiniteWaterDiskFactory =
            () -> new Item(new Item.Properties().stacksTo(1));
    private static volatile Supplier<Item> infiniteLavaDiskFactory =
            () -> new Item(new Item.Properties().stacksTo(1));

    public static void setInfiniteDiskFactories(Supplier<Item> waterFactory, Supplier<Item> lavaFactory) {
        infiniteWaterDiskFactory = waterFactory;
        infiniteLavaDiskFactory = lavaFactory;
    }

    public static void init(IEventBus modBus) {
        RsiItems.bindCoreFactories(
                () -> new FluidTokenItem(tag -> FluidRefundItem.create(tag, null)),
                FluidRefundItem::new,
                FoodOrderTerminalItem::new,
                ResonantExperienceWandItem::new,
                () -> infiniteWaterDiskFactory.get(),
                () -> infiniteLavaDiskFactory.get(),
                () -> new DollBlockItem(DollRegistry.HUANG_LOVE_DOLL.get(), new Item.Properties()),
                () -> new BlockItem(DollRegistry.KK_DOLL.get(), new Item.Properties()),
                () -> new BlockItem(DollRegistry.LOVIN_DOLL.get(), new Item.Properties()),
                () -> new BlockItem(DollRegistry.GOOSE_DOLL.get(), new Item.Properties()),
                () -> new BlockItem(DollRegistry.PHOEBE_DOLL.get(), new Item.Properties()),
                () -> new MobModelDollItem(DollRegistry.MOB_MODEL_DOLL.get()),
                () -> IForgeMenuType.create(ResonanceBackpackContainer::new),
                RSI_TAB
        );
        RsiItems.init(modBus);
        TABS.register(modBus);
    }

    public static void registerOptionalResonance(IEventBus modBus,
                                                  Supplier<? extends Item> diskSupplier) {
        RESONANCE_STORAGE_DISK = RsiItems.registerOptionalItem("resonance_storage_disk", diskSupplier);
        RsiItems.RESONANCE_STORAGE_DISK = RESONANCE_STORAGE_DISK;
    }

    public static void registerOptionalVoidUpgrade(IEventBus modBus,
                                                    Supplier<? extends Item> supplier) {
        RS_VOID_UPGRADE = RsiItems.registerOptionalItem("rs_void_upgrade", supplier);
        RsiItems.RS_VOID_UPGRADE = RS_VOID_UPGRADE;
    }

    public static void registerOptionalUnifiedDisk(Supplier<? extends Item> supplier) {
        UNIFIED_STORAGE_DISK = RsiItems.registerOptionalItem("unified_storage_disk", supplier);
        RsiItems.UNIFIED_STORAGE_DISK = UNIFIED_STORAGE_DISK;
    }

    public static void registerOptionalBeyondDimensions(IEventBus modBus,
                                                         Supplier<? extends Item> diskSupplier) {
        DIMENSIONAL_RESONANCE_DISK = RsiItems.registerOptionalItem("resonance_network_generator", diskSupplier);
        RsiItems.DIMENSIONAL_RESONANCE_DISK = DIMENSIONAL_RESONANCE_DISK;
    }

    public static void registerOptionalMagicBlocks() {
        RESONANT_MANA_POOL = RsiItems.registerOptionalItem("resonant_mana_pool",
                () -> new BlockItem(RsiBlocks.RESONANT_MANA_POOL.get(), new Item.Properties()));
        RsiItems.RESONANT_MANA_POOL = RESONANT_MANA_POOL;
        RESONANT_SOURCE_TANK = RsiItems.registerOptionalItem("resonant_source_tank",
                () -> new BlockItem(RsiBlocks.RESONANT_SOURCE_TANK.get(), new Item.Properties()));
        RsiItems.RESONANT_SOURCE_TANK = RESONANT_SOURCE_TANK;
        RESONANT_ESSENTIA_JAR = RsiItems.registerOptionalItem("resonant_essentia_jar",
                () -> new BlockItem(RsiBlocks.RESONANT_ESSENTIA_JAR.get(), new Item.Properties()));
        RsiItems.RESONANT_ESSENTIA_JAR = RESONANT_ESSENTIA_JAR;
        RESONANT_VIS_RELAY = RsiItems.registerOptionalItem("resonant_vis_relay",
                () -> new BlockItem(RsiBlocks.RESONANT_VIS_RELAY.get(), new Item.Properties()));
        RsiItems.RESONANT_VIS_RELAY = RESONANT_VIS_RELAY;
    }
}
