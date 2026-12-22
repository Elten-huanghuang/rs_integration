package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.file.Files;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 服务端内容快照。静态物品注册不受可选模组影响，联动在数据绑定后才开放。 */
public final class LovinGate {
    static final TagKey<Item> MAGGOTS = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "maggots"));
    static final ResourceLocation BOSS = ResourceLocation.fromNamespaceAndPath("awakened_bosses", "herobrine");
    private static volatile boolean enabled;
    private static volatile BooleanSupplier client = () -> false;
    private static boolean configured;

    private LovinGate() {}

    public static void bindClient(BooleanSupplier synced) { client = synced; }

    public static boolean active() { return enabled; }

    static boolean clientActive() { return client.getAsBoolean(); }

    public static boolean active(LivingEntity entity) {
        return entity != null && (entity.level().isClientSide ? clientActive() : active());
    }

    public static boolean valid(ItemStack stack) {
        return active() && tagged(stack);
    }

    public static boolean valid(ResourceLocation id) {
        return active() && tagged(id);
    }

    private static boolean tagged(ResourceLocation id) {
        Item item = ForgeRegistries.ITEMS.getValue(id);
        return item != null && item != Items.AIR && item.builtInRegistryHolder().is(MAGGOTS);
    }

    static boolean tagged(ItemStack stack) {
        return !stack.isEmpty() && stack.is(MAGGOTS);
    }

    // 物品注册决定图鉴，材料标签只控制联动门槛、首赠和复制。
    public static int availableFoods() {
        return mask(ForgeRegistries.ITEMS::containsKey);
    }

    static int mask(Predicate<ResourceLocation> contains) {
        int mask = 0;
        for (int i = 0; i < LovinFood.IDS.size(); i++) {
            if (contains.test(LovinFood.IDS.get(i))) mask |= 1 << i;
        }
        return mask;
    }

    public static boolean boss() { return ForgeRegistries.ENTITY_TYPES.containsKey(BOSS); }

    /** Check installed files without loading either client class on a dedicated server. */
    public static boolean quests() { return QuestHook.AVAILABLE; }

    private static final class QuestHook {
        static final boolean AVAILABLE = hasClass(ModIds.FTB_QUESTS, "dev/ftb/mods/ftbquests/client/gui/quests/QuestScreen.class")
                && hasClass("ftblibrary", "dev/ftb/mods/ftblibrary/ui/ScreenWrapper.class");
    }

    private static boolean hasClass(String modId, String path) {
        ModList mods = ModList.get();
        if (mods == null || !mods.isLoaded(modId)) return false;
        var file = mods.getModFileById(modId);
        return file != null && Files.isRegularFile(file.getFile().findResource(path));
    }

    static boolean allowed(boolean auto, boolean yuusha, int registered, int tagged) {
        // 第 0 位是通用尸蛆，只有另外 12 种 yuusha 物品可开启联动。
        return auto && yuusha && (registered & tagged & (LovinFood.ALL & ~1)) != 0;
    }

    private static boolean current(boolean auto) {
        return allowed(auto, ModList.get().isLoaded("yuusha"), availableFoods(), mask(LovinGate::tagged));
    }

    static void refresh() {
        configured = LovinConfig.enabled();
        enabled = current(configured);
    }

    static void stop() { enabled = false; }

    /** Disable effects before the asynchronous reload. Enabling waits for the new data. */
    static boolean modeChanged() {
        boolean newMode = LovinConfig.enabled();
        if (configured == newMode) return false;
        configured = newMode;
        if (!enabled && !current(configured)) return false;
        enabled = false;
        return true;
    }
}
