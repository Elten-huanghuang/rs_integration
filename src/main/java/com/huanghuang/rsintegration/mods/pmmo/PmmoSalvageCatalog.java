package com.huanghuang.rsintegration.mods.pmmo;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.resources.ResourceLocation;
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

/** 通过缓存反射投影 PMMO 运行时 ITEM_LOADER 的服务端分解表。 */
public final class PmmoSalvageCatalog {
    private static final String CORE_CLASS = "harmonised.pmmo.core.Core";
    private static final String CONFIG_CLASS = "harmonised.pmmo.config.Config";

    private static volatile Map<ResourceLocation, PmmoSalvageRecipeWrapper> recipes = Map.of();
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

    private PmmoSalvageCatalog() {}

    public static synchronized List<PmmoSalvageRecipeWrapper> refresh() {
        Map<ResourceLocation, PmmoSalvageRecipeWrapper> decoded = new LinkedHashMap<>();
        try {
            CoreBridge bridge = resolveCoreBridge();
            if (bridge != null) {
                Object core = bridge.get().invoke(null, LogicalSide.SERVER);
                Object loader = core == null ? null : bridge.getLoader().invoke(core);
                Field itemLoaderField = loader == null ? null : ITEM_LOADER_FIELD.get(loader.getClass());
                Object itemLoader = itemLoaderField == null ? null : itemLoaderField.get(loader);
                Method getData = itemLoader == null ? null : LOADER_GET_DATA.get(itemLoader.getClass());
                Object raw = getData == null ? null : getData.invoke(itemLoader);
                if (raw instanceof Map<?, ?> itemData) {
                    for (PmmoSalvageDefinition definition : decode(itemData)) {
                        for (PmmoSalvageDefinition.Output output : definition.outputs()) {
                            PmmoSalvageRecipeWrapper recipe =
                                    new PmmoSalvageRecipeWrapper(definition, output);
                            decoded.put(recipe.getId(), recipe);
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | LinkageError exception) {
            RsiCore.LOGGER.warn("[RSI-PMMO] Unable to read server salvage data", exception);
        }
        recipes = Map.copyOf(decoded);
        return sortedRecipes(recipes);
    }

    public static List<PmmoSalvageRecipeWrapper> allRecipes() {
        Map<ResourceLocation, PmmoSalvageRecipeWrapper> snapshot = recipes;
        return snapshot.isEmpty() ? refresh() : sortedRecipes(snapshot);
    }

    @Nullable
    public static PmmoSalvageRecipeWrapper byId(ResourceLocation id) {
        PmmoSalvageRecipeWrapper recipe = recipes.get(id);
        if (recipe != null) return recipe;
        refresh();
        return recipes.get(id);
    }

    @Nullable
    public static ResourceLocation salvageBlockId() {
        try {
            Field field = resolveSalvageBlockField();
            if (field == null) return null;
            Object configValue = field.get(null);
            Method getter = configValue == null ? null : CONFIG_GET.get(configValue.getClass());
            if (getter == null) return null;
            Object rawId = getter.invoke(configValue);
            return rawId instanceof String value ? ResourceLocation.tryParse(value) : null;
        } catch (ReflectiveOperationException | LinkageError exception) {
            RsiCore.LOGGER.debug("[RSI-PMMO] Salvage block config unavailable", exception);
            return null;
        }
    }

    static List<PmmoSalvageDefinition> decode(Map<?, ?> itemData) {
        List<PmmoSalvageDefinition> definitions = new ArrayList<>();
        for (Map.Entry<?, ?> inputEntry : itemData.entrySet()) {
            if (!(inputEntry.getKey() instanceof ResourceLocation inputId)) continue;
            Object entryValue = inputEntry.getValue();
            Map<?, ?> salvage = entryValue == null ? Map.of()
                    : invokeMap(entryValue, ENTRY_SALVAGE_METHOD.get(entryValue.getClass()));
            List<PmmoSalvageDefinition.Output> outputs = new ArrayList<>();
            for (Map.Entry<?, ?> outputEntry : salvage.entrySet()) {
                if (!(outputEntry.getKey() instanceof ResourceLocation outputId)) continue;
                Object data = outputEntry.getValue();
                // 输出数据项为 null 时保持旧默认值，不丢弃该分解条目。
                SalvageDataAccessor accessor = data == null
                        ? SalvageDataAccessor.EMPTY
                        : SALVAGE_DATA_ACCESSORS.get(data.getClass());
                int salvageMax = invokeNumber(data, accessor.salvageMax(), 1).intValue();
                if (salvageMax <= 0) continue;
                outputs.add(new PmmoSalvageDefinition.Output(
                        outputId, salvageMax,
                        invokeNumber(data, accessor.baseChance(), 0.0D).doubleValue(),
                        invokeNumber(data, accessor.maxChance(), 1.0D).doubleValue(),
                        numberMap(data, accessor.chancePerLevel(), Number::doubleValue),
                        numberMap(data, accessor.levelReq(), Number::intValue),
                        numberMap(data, accessor.xpAward(), Number::longValue)));
            }
            if (!outputs.isEmpty()) {
                definitions.add(new PmmoSalvageDefinition(inputId, outputs));
            }
        }
        definitions.sort(Comparator.comparing(definition -> definition.inputId().toString()));
        return List.copyOf(definitions);
    }

    @Nullable
    private static CoreBridge resolveCoreBridge() throws ReflectiveOperationException {
        CoreBridge ready = cachedCore;
        if (ready != null) return ready;
        if (isPmmoAbsent()) return null;
        synchronized (PmmoSalvageCatalog.class) {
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
        synchronized (PmmoSalvageCatalog.class) {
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

    private static List<PmmoSalvageRecipeWrapper> sortedRecipes(
            Map<ResourceLocation, PmmoSalvageRecipeWrapper> source) {
        return source.values().stream()
                .sorted(Comparator.comparing(recipe -> recipe.getId().toString()))
                .toList();
    }

    private static Map<?, ?> invokeMap(@Nullable Object target, @Nullable Method method) {
        if (target == null || method == null) return Map.of();
        try {
            Object value = method.invoke(target);
            return value instanceof Map<?, ?> map ? map : Map.of();
        } catch (ReflectiveOperationException exception) {
            return Map.of();
        }
    }

    private static Number invokeNumber(@Nullable Object target, @Nullable Method method, Number fallback) {
        if (target == null || method == null) return fallback;
        try {
            Object value = method.invoke(target);
            return value instanceof Number number ? number : fallback;
        } catch (ReflectiveOperationException exception) {
            return fallback;
        }
    }

    private interface NumberConverter<N extends Number> {
        N convert(Number number);
    }

    private static <N extends Number> Map<String, N> numberMap(
            @Nullable Object target, @Nullable Method method, NumberConverter<N> converter) {
        Map<String, N> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : invokeMap(target, method).entrySet()) {
            if (entry.getKey() instanceof String key && entry.getValue() instanceof Number number) {
                result.put(key, converter.convert(number));
            }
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

    static synchronized void invalidate() {
        recipes = Map.of();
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
