package com.huanghuang.rsintegration;

import com.huanghuang.rsintegration.feature.doll.DollBlockItem;
import com.huanghuang.rsintegration.feature.doll.DollRegistry;
import com.huanghuang.rsintegration.feature.foodorder.FoodOrderTerminalItem;
import com.huanghuang.rsintegration.feature.experience.ResonantExperienceWandItem;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import com.huanghuang.rsintegration.util.ModIds;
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
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.function.Supplier;

public final class ModItems {

    private static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, RSIntegrationMod.MOD_ID);

    private static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, RSIntegrationMod.MOD_ID);

    private static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, RSIntegrationMod.MOD_ID);

    /** Optional RS-owned entries are registered only by RSOptionalBootstrap. */
    public static RegistryObject<Item> RESONANCE_STORAGE_DISK;
    public static RegistryObject<Item> DIMENSIONAL_RESONANCE_DISK;
    public static RegistryObject<Item> RS_VOID_UPGRADE;
    public static RegistryObject<Item> UNIFIED_STORAGE_DISK;
    public static RegistryObject<Item> RESONANT_MANA_POOL;
    public static RegistryObject<Item> RESONANT_SOURCE_TANK;
    public static final RegistryObject<Item> ALCHEMIST_INK_FLUID =
            ITEMS.register("alchemist_ink_fluid", () -> new FluidTokenItem(tag -> FluidRefundItem.create(tag, null)));
    public static final RegistryObject<Item> FLUID_REFUND =
            ITEMS.register("fluid_refund", FluidRefundItem::new);
    // 原版进度图标使用物品模型，这个物品仅负责显示图标。
    private static final RegistryObject<Item> SKIP_LIFE_ICON =
            ITEMS.register("skip_life_icon", () -> new Item(new Item.Properties()));
    public static final RegistryObject<Item> ORDER_TERMINAL =
            ITEMS.register("order_terminal", FoodOrderTerminalItem::new);
    public static final RegistryObject<Item> RESONANT_EXPERIENCE_WAND =
            ITEMS.register("resonant_experience_wand", ResonantExperienceWandItem::new);
    public static final RegistryObject<Item> INFINITY_WATER_DISK =
            ITEMS.register("infinity_water_disk", () -> ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                    ? RSOptionalBootstrap.createInfiniteWaterDisk() : new Item(new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> INFINITY_LAVA_DISK =
            ITEMS.register("infinity_lava_disk", () -> ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                    ? RSOptionalBootstrap.createInfiniteLavaDisk() : new Item(new Item.Properties().stacksTo(1)));
    // 彩蛋玩偶，默认不加入创造模式标签页，也不在 JEI / EMI 公开展示。
    public static final RegistryObject<Item> HUANG_LOVE_DOLL =
            ITEMS.register("huang_love_doll",
                    () -> new DollBlockItem(DollRegistry.HUANG_LOVE_DOLL.get(), new Item.Properties()));
    public static final RegistryObject<MenuType<?>> RESONANCE_BACKPACK = MENUS.register(
            "resonance_backpack",
            () -> IForgeMenuType.create(ResonanceBackpackContainer::new));

    public static final RegistryObject<CreativeModeTab> RSI_TAB = TABS.register("main",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.rs_integration.main"))
                    .icon(() -> new ItemStack(RESONANCE_STORAGE_DISK == null
                            ? Items.CHEST : RESONANCE_STORAGE_DISK.get()))
                    .displayItems((params, output) -> {
                        output.accept(ORDER_TERMINAL.get());
                        output.accept(RESONANT_EXPERIENCE_WAND.get());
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
                new ResourceLocation(RSIntegrationMod.MOD_ID, path));
        if (item != null && item != Items.AIR) {
            output.accept(item);
        }
    }

    public static void init(IEventBus modBus) {
        ITEMS.register(modBus);
        MENUS.register(modBus);
        TABS.register(modBus);
    }

    public static void registerOptionalResonance(IEventBus modBus,
                                                  Supplier<? extends Item> diskSupplier) {
        RESONANCE_STORAGE_DISK = ITEMS.register("resonance_storage_disk", diskSupplier);
    }

    public static void registerOptionalVoidUpgrade(IEventBus modBus,
                                                    Supplier<? extends Item> supplier) {
        RS_VOID_UPGRADE = ITEMS.register("rs_void_upgrade", supplier);
    }

    public static void registerOptionalUnifiedDisk(Supplier<? extends Item> supplier) {
        UNIFIED_STORAGE_DISK = ITEMS.register("unified_storage_disk", supplier);
    }

    public static void registerOptionalBeyondDimensions(IEventBus modBus,
                                                         Supplier<? extends Item> diskSupplier) {
        DIMENSIONAL_RESONANCE_DISK = ITEMS.register("resonance_network_generator", diskSupplier);
    }

    public static void registerOptionalMagicBlocks() {
        RESONANT_MANA_POOL = ITEMS.register("resonant_mana_pool",
                () -> new BlockItem(ModBlocks.RESONANT_MANA_POOL.get(), new Item.Properties()));
        RESONANT_SOURCE_TANK = ITEMS.register("resonant_source_tank",
                () -> new BlockItem(ModBlocks.RESONANT_SOURCE_TANK.get(), new Item.Properties()));
    }
}
