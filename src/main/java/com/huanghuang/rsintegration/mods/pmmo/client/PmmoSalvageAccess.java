package com.huanghuang.rsintegration.mods.pmmo.client;

import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 通过缓存反射读取客户端 PMMO 分解数据，保持 PMMO 为可选运行时依赖。 */
public final class PmmoSalvageAccess {
    private static final String CORE_CLASS = "harmonised.pmmo.core.Core";
    private static final String CONFIG_CLASS = "harmonised.pmmo.config.Config";

    private static volatile CoreBridge cachedCore;
    private static volatile Field cachedSalvageBlockField;

    private static final ClassValue<Field> ITEM_LOADER_FIELD = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> type) {
            try {
                return type.getField("ITEM_LOADER");
            } catch (NoSuchFieldException | RuntimeException ignored) {
                return null;
            }
        }
    };

    private static final ClassValue<Method> LOADER_GET_DATA = noArgMethodCache("getData");
    private static final ClassValue<Method> CONFIG_GET = noArgMethodCache("get");
    private static final ClassValue<Method> ENTRY_SALVAGE_METHOD = noArgMethodCache("salvage");

    private static final ClassValue<SalvageDataAccessor> SALVAGE_DATA_ACCESSORS = new ClassValue<>() {
        @Override
        protected SalvageDataAccessor computeValue(Class<?> type) {
            return new SalvageDataAccessor(
                    findPublicMethod(type, "salvageMax"),
                    findPublicMethod(type, "baseChance"),
                    findPublicMethod(type, "maxChance"),
                    findPublicMethod(type, "chancePerLevel"),
                    findPublicMethod(type, "levelReq"),
                    findPublicMethod(type, "xpAward"));
        }
    };

    private PmmoSalvageAccess() {}

    public static List<PmmoSalvageRecipe> recipes() {
        try {
            CoreBridge bridge = resolveCoreBridge();
            if (bridge == null) return List.of();
            Object core = bridge.get().invoke(null, LogicalSide.CLIENT);
            Object loader = core == null ? null : bridge.getLoader().invoke(core);
            Field itemLoaderField = loader == null ? null : ITEM_LOADER_FIELD.get(loader.getClass());
            Object itemLoader = itemLoaderField == null ? null : itemLoaderField.get(loader);
            Method getData = itemLoader == null ? null : LOADER_GET_DATA.get(itemLoader.getClass());
            Object rawData = getData == null ? null : getData.invoke(itemLoader);
            return rawData instanceof Map<?, ?> data ? decodeItemData(data) : List.of();
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return List.of();
        }
    }

    public static ItemStack salvageBlock() {
        ResourceLocation id = salvageBlockId();
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) return ItemStack.EMPTY;
        Item item = BuiltInRegistries.BLOCK.get(id).asItem();
        return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }

    public static ResourceLocation salvageBlockId() {
        try {
            Field field = resolveSalvageBlockField();
            if (field == null) return null;
            Object configValue = field.get(null);
            Method getter = configValue == null ? null : CONFIG_GET.get(configValue.getClass());
            if (getter == null) return null;
            Object rawId = getter.invoke(configValue);
            ResourceLocation id = rawId instanceof String value
                    ? ResourceLocation.tryParse(value)
                    : null;
            return id != null && BuiltInRegistries.BLOCK.containsKey(id) ? id : null;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    static List<PmmoSalvageRecipe> decodeItemData(Map<?, ?> itemData) {
        List<PmmoSalvageRecipe> recipes = new ArrayList<>();
        for (Map.Entry<?, ?> inputEntry : itemData.entrySet()) {
            if (!(inputEntry.getKey() instanceof ResourceLocation inputId)) continue;
            Item inputItem = BuiltInRegistries.ITEM.get(inputId);
            if (inputItem == Items.AIR) continue;

            Object entryValue = inputEntry.getValue();
            Map<?, ?> salvage = entryValue == null ? Map.of()
                    : invokeMap(entryValue, ENTRY_SALVAGE_METHOD.get(entryValue.getClass()));
            for (Map.Entry<?, ?> outputEntry : salvage.entrySet()) {
                if (!(outputEntry.getKey() instanceof ResourceLocation outputId)) continue;
                Item outputItem = BuiltInRegistries.ITEM.get(outputId);
                if (outputItem == Items.AIR) continue;

                Object data = outputEntry.getValue();
                // 输出数据项为 null 时保持旧默认值，不丢弃该分解条目。
                SalvageDataAccessor accessor = data == null
                        ? SalvageDataAccessor.EMPTY
                        : SALVAGE_DATA_ACCESSORS.get(data.getClass());
                int salvageMax = invokeNumber(data, accessor.salvageMax(), 1).intValue();
                if (salvageMax <= 0) continue;
                double baseChance = invokeNumber(data, accessor.baseChance(), 0.0D).doubleValue();
                double maxChance = invokeNumber(data, accessor.maxChance(), 1.0D).doubleValue();
                recipes.add(new PmmoSalvageRecipe(
                        inputId,
                        outputId,
                        new ItemStack(inputItem),
                        new ItemStack(outputItem),
                        salvageMax,
                        baseChance,
                        maxChance,
                        numberMap(data, accessor.chancePerLevel(), Double.class),
                        numberMap(data, accessor.levelReq(), Integer.class),
                        numberMap(data, accessor.xpAward(), Long.class)));
            }
        }
        recipes.sort(Comparator.comparing((PmmoSalvageRecipe recipe) -> recipe.inputId().toString())
                .thenComparing(recipe -> recipe.outputId().toString()));
        return List.copyOf(recipes);
    }

    @Nullable
    private static CoreBridge resolveCoreBridge() throws ReflectiveOperationException {
        CoreBridge ready = cachedCore;
        if (ready != null) return ready;
        if (isPmmoAbsent()) return null;
        synchronized (PmmoSalvageAccess.class) {
            ready = cachedCore;
            if (ready != null) return ready;
            Class<?> coreClass = Class.forName(CORE_CLASS);
            ready = new CoreBridge(
                    coreClass.getMethod("get", LogicalSide.class),
                    coreClass.getMethod("getLoader"));
            cachedCore = ready;
            return ready;
        }
    }

    @Nullable
    private static Field resolveSalvageBlockField() throws ReflectiveOperationException {
        Field ready = cachedSalvageBlockField;
        if (ready != null) return ready;
        if (isPmmoAbsent()) return null;
        synchronized (PmmoSalvageAccess.class) {
            ready = cachedSalvageBlockField;
            if (ready != null) return ready;
            Class<?> configClass = Class.forName(CONFIG_CLASS);
            ready = configClass.getField("SALVAGE_BLOCK");
            cachedSalvageBlockField = ready;
            return ready;
        }
    }

    private static boolean isPmmoAbsent() {
        ModList modList = ModList.get();
        return modList != null && !modList.isLoaded(ModIds.PMMO);
    }

    private static Map<?, ?> invokeMap(@Nullable Object target, @Nullable Method method) {
        if (target == null || method == null) return Map.of();
        try {
            Object value = method.invoke(target);
            return value instanceof Map<?, ?> map ? map : Map.of();
        } catch (ReflectiveOperationException ignored) {
            return Map.of();
        }
    }

    private static Number invokeNumber(@Nullable Object target, @Nullable Method method, Number fallback) {
        if (target == null || method == null) return fallback;
        try {
            Object value = method.invoke(target);
            return value instanceof Number number ? number : fallback;
        } catch (ReflectiveOperationException ignored) {
            return fallback;
        }
    }

    private static <N extends Number> Map<String, N> numberMap(
            @Nullable Object target, @Nullable Method method, Class<N> numberType) {
        Map<?, ?> source = invokeMap(target, method);
        Map<String, N> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !numberType.isInstance(entry.getValue())) continue;
            result.put(key, numberType.cast(entry.getValue()));
        }
        return result;
    }

    private static ClassValue<Method> noArgMethodCache(String name) {
        return new ClassValue<>() {
            @Override
            protected Method computeValue(Class<?> type) {
                return findPublicMethod(type, name);
            }
        };
    }

    @Nullable
    private static Method findPublicMethod(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException | RuntimeException ignored) {
            return null;
        }
    }

    private record CoreBridge(Method get, Method getLoader) {}

    private record SalvageDataAccessor(
            @Nullable Method salvageMax,
            @Nullable Method baseChance,
            @Nullable Method maxChance,
            @Nullable Method chancePerLevel,
            @Nullable Method levelReq,
            @Nullable Method xpAward) {
        private static final SalvageDataAccessor EMPTY =
                new SalvageDataAccessor(null, null, null, null, null, null);
    }
}
