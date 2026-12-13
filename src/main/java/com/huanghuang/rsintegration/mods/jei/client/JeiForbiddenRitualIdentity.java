package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;

import com.mojang.serialization.Lifecycle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.registries.GameData;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 从禁忌魔法注册表恢复 JEI 仪式 ID，保留现有指纹探测与缓存。 */
final class JeiForbiddenRitualIdentity {
    private static final String FA_PACKAGE_PREFIX = "com.stal111.forbidden_arcanus";

    private record Fingerprints(WeakReference<Registry<?>> registry, Map<String, ResourceLocation> ids) {}
    private static volatile Fingerprints fingerprints;
    private static volatile ResourceKey<Registry<Object>> cachedRitualRegistryKey;

    private static final ClassValue<Method[]> UNPACK_METHODS = new ClassValue<>() {
        @Override
        protected Method[] computeValue(Class<?> type) {
            return new Method[]{findPublicMethod(type, "getRitual"), findPublicMethod(type, "ritual")};
        }
    };

    private static final ClassValue<RitualAccessor> RITUAL_ACCESSORS = new ClassValue<>() {
        @Override
        protected RitualAccessor computeValue(Class<?> type) {
            return new RitualAccessor(
                    findPublicMethod(type, "essences"),
                    findPublicMethod(type, "mainIngredient"),
                    findPublicMethod(type, "inputs"),
                    findPublicMethod(type, "result")
            );
        }
    };

    private static final ClassValue<EssenceAccessor> ESSENCE_ACCESSORS = new ClassValue<>() {
        @Override
        protected EssenceAccessor computeValue(Class<?> type) {
            return new EssenceAccessor(
                    findPublicMethod(type, "aureal"),
                    findPublicMethod(type, "souls"),
                    findPublicMethod(type, "blood"),
                    findPublicMethod(type, "experience")
            );
        }
    };

    private static final ClassValue<InputAccessor> INPUT_ACCESSORS = new ClassValue<>() {
        @Override
        protected InputAccessor computeValue(Class<?> type) {
            return new InputAccessor(
                    findPublicMethod(type, "ingredient"),
                    findPublicMethod(type, "amount")
            );
        }
    };

    private static final ClassValue<ResultAccessor> RESULT_ACCESSORS = new ClassValue<>() {
        @Override
        protected ResultAccessor computeValue(Class<?> type) {
            return new ResultAccessor(
                    findPublicMethod(type, "getResult"),
                    findPublicMethod(type, "getRequiredTier"),
                    findPublicMethod(type, "getUpgradedTier")
            );
        }
    };

    private JeiForbiddenRitualIdentity() {}

    static ResourceLocation getFARitualId(Object recipe) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        Registry<Object> registry = getFaRegistry(level);
        return registry == null ? null : resolveRitual(registry, recipe);
    }

    static ResourceLocation resolveRitual(Registry<Object> registry, Object recipe) {
        Object ritual = unpackFaRitual(recipe);
        try {
            ResourceLocation key = registry.getKey(ritual);
            if (key != null) return key;
            var optKey = registry.getResourceKey(ritual);
            if (optKey.isPresent()) return optKey.get().location();

            String fp = buildFaFingerprint(ritual);
            ResourceLocation cached = fp.isEmpty() ? null : fingerprintIndex(registry).get(fp);
            if (cached != null) return cached;
        } catch (Exception | LinkageError failure) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] 仪式键查询失败，尝试按结果匹配", failure);
        }
        return faFingerprintMatch(registry, ritual);
    }

    private static Map<String, ResourceLocation> fingerprintIndex(Registry<Object> registry) {
        Fingerprints cached = fingerprints;
        if (cached != null && cached.registry().get() == registry) return cached.ids();
        Class<?> ritualType = FAReflection.ritualClass;
        if (ritualType == null) return Map.of();
        Map<String, ResourceLocation> ids = new HashMap<>();
        for (var entry : registry.entrySet()) {
            if (!ritualType.isInstance(entry.getValue())) continue;
            String fp = buildFaFingerprint(entry.getValue());
            if (fp.isEmpty()) continue;
            // 同一指纹可能有不同产物，交给结果匹配，不能由遍历顺序决定配方。
            ids.put(fp, ids.containsKey(fp) ? null : entry.getKey().location());
        }
        fingerprints = new Fingerprints(new WeakReference<>(registry), ids);
        return ids;
    }

    /** 构造仪式指纹字符串，用于快速反查注册表键。 */
    private static String buildFaFingerprint(Object ritual) {
        try {
            StringBuilder sb = new StringBuilder();
            RitualAccessor ritualAccessor = RITUAL_ACCESSORS.get(ritual.getClass());
            if (ritualAccessor.essences() == null || ritualAccessor.mainIngredient() == null
                    || ritualAccessor.inputs() == null) {
                return "";
            }

            Object essences = ritualAccessor.essences().invoke(ritual);
            if (essences != null) {
                EssenceAccessor essenceAccessor = ESSENCE_ACCESSORS.get(essences.getClass());
                if (!essenceAccessor.complete()) return "";
                sb.append("E=")
                  .append(essenceAccessor.aureal().invoke(essences)).append(',')
                  .append(essenceAccessor.souls().invoke(essences)).append(',')
                  .append(essenceAccessor.blood().invoke(essences)).append(',')
                  .append(essenceAccessor.experience().invoke(essences))
                  .append('|');
            }

            Object mainIng = ritualAccessor.mainIngredient().invoke(ritual);
            if (mainIng instanceof Ingredient ing) {
                ItemStack[] items = ing.getItems();
                if (items.length > 0) {
                    ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(items[0].getItem());
                    sb.append("M=").append(itemId != null ? itemId : "?").append('|');
                }
            }

            List<?> inputs = (List<?>) ritualAccessor.inputs().invoke(ritual);
            if (inputs != null) {
                for (int i = 0; i < inputs.size(); i++) {
                    Object ri = inputs.get(i);
                    if (ri == null) return "";
                    InputAccessor inputAccessor = INPUT_ACCESSORS.get(ri.getClass());
                    if (inputAccessor.ingredient() == null || inputAccessor.amount() == null
                            || !(inputAccessor.ingredient().invoke(ri) instanceof Ingredient ing)) return "";
                    int amt = (int) inputAccessor.amount().invoke(ri);
                    ItemStack[] items = ing.getItems();
                    String itemName = items.length > 0
                            ? String.valueOf(BuiltInRegistries.ITEM.getKey(items[0].getItem()))
                            : "?";
                    sb.append('I').append(i).append('=').append(itemName).append(':').append(amt).append('|');
                }
            }

            return sb.toString();
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] FA fingerprint build failed", e);
            return "";
        }
    }

    /** 优先读取当前世界注册表，缺失时取 Forge 注册表的原版包装。 */
    private static Registry<Object> getFaRegistry(ClientLevel level) {
        ResourceKey<Registry<Object>> key = resolveRitualRegistryKey();
        if (key == null) return null;
        try {
            return level.registryAccess().registry(key).orElseGet(() -> GameData.getWrapper(key, Lifecycle.stable()));
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] 无法获取仪式注册表", failure);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static ResourceKey<Registry<Object>> resolveRitualRegistryKey() {
        var cached = cachedRitualRegistryKey;
        if (cached != null) return cached;
        Class<?> registries = FAReflection.faRegistriesClass;
        if (registries == null) return null;
        try {
            Field field = registries.getField("RITUAL");
            if (!(field.get(null) instanceof ResourceKey<?> key)) return null;
            return cachedRitualRegistryKey = (ResourceKey<Registry<Object>>) key;
        } catch (ReflectiveOperationException | LinkageError failure) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] 无法获取仪式注册表键", failure);
            return null;
        }
    }

    /** 直接按精华数值与结果字段兜底匹配，避开损坏的 RitualResult.equals 实现。 */
    private static ResourceLocation faFingerprintMatch(Registry<Object> registry, Object target) {
        if (FAReflection.ritualClass == null || FAReflection.essencesDefinitionClass == null
                || !FAReflection.ritualClass.isInstance(target)) return null;
        try {
            RitualAccessor ritualAccessor = RITUAL_ACCESSORS.get(FAReflection.ritualClass);
            EssenceAccessor essenceAccessor = ESSENCE_ACCESSORS.get(FAReflection.essencesDefinitionClass);
            if (ritualAccessor.essences() == null || ritualAccessor.result() == null
                    || ritualAccessor.inputs() == null || !essenceAccessor.complete()) {
                return null;
            }

            Object targetResult = ritualAccessor.result().invoke(target);
            Object targetEssences = ritualAccessor.essences().invoke(target);
            List<?> targetInputs = (List<?>) ritualAccessor.inputs().invoke(target);
            int targetInputCount = targetInputs != null ? targetInputs.size() : 0;
            if (targetEssences == null || targetResult == null) return null;
            int ta = (int) essenceAccessor.aureal().invoke(targetEssences);
            int ts = (int) essenceAccessor.souls().invoke(targetEssences);
            int tb = (int) essenceAccessor.blood().invoke(targetEssences);
            int te = (int) essenceAccessor.experience().invoke(targetEssences);

            Class<?> createItem = FAReflection.createItemResultClass;
            Class<?> upgradeTier = FAReflection.upgradeTierResultClass;
            boolean item = createItem != null && createItem.isInstance(targetResult);
            if (!item && (upgradeTier == null || !upgradeTier.isInstance(targetResult))) return null;
            Class<?> resultType = item ? createItem : upgradeTier;
            ResultAccessor result = RESULT_ACCESSORS.get(resultType);
            if (item ? result.getResult() == null
                    : result.getRequiredTier() == null || result.getUpgradedTier() == null) return null;
            ResourceLocation match = null;
            for (var entry : registry.entrySet()) {
                Object candidate = entry.getValue();
                if (!FAReflection.ritualClass.isInstance(candidate)) continue;

                Object candResult = ritualAccessor.result().invoke(candidate);
                Object candEssences = ritualAccessor.essences().invoke(candidate);

                if (candEssences == null || !resultType.isInstance(candResult)) continue;
                if ((int) essenceAccessor.aureal().invoke(candEssences) != ta) continue;
                if ((int) essenceAccessor.souls().invoke(candEssences) != ts) continue;
                if ((int) essenceAccessor.blood().invoke(candEssences) != tb) continue;
                if ((int) essenceAccessor.experience().invoke(candEssences) != te) continue;

                List<?> candInputs = (List<?>) ritualAccessor.inputs().invoke(candidate);
                if ((candInputs != null ? candInputs.size() : 0) != targetInputCount) continue;

                if (item) {
                    ItemStack targetOut = (ItemStack) result.getResult().invoke(targetResult);
                    ItemStack candOut = (ItemStack) result.getResult().invoke(candResult);
                    if (targetOut == null || candOut == null || !ItemStack.isSameItemSameTags(targetOut, candOut)) continue;
                } else if ((int) result.getRequiredTier().invoke(targetResult) != (int) result.getRequiredTier().invoke(candResult)
                        || (int) result.getUpgradedTier().invoke(targetResult) != (int) result.getUpgradedTier().invoke(candResult)) {
                    continue;
                }
                if (match != null) return null;
                match = entry.getKey().location();
            }
            return match;
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-JEI-Mixin] FA fingerprint match failed", e);
        }
        return null;
    }

    /** 从 JEI 包装对象中解包底层的 Ritual 实例。 */
    private static Object unpackFaRitual(Object obj) {
        if (FAReflection.ritualClass != null && FAReflection.ritualClass.isInstance(obj)) return obj;
        for (Method method : UNPACK_METHODS.get(obj.getClass())) {
            if (method == null) continue;
            try {
                Object inner = method.invoke(obj);
                if (inner != null && (FAReflection.ritualClass != null ? FAReflection.ritualClass.isInstance(inner)
                        : inner.getClass().getName().startsWith(FA_PACKAGE_PREFIX))) return inner;
            } catch (ReflectiveOperationException failure) {
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] 无法解包仪式", failure);
            }
        }
        return obj;
    }

    private static Method findPublicMethod(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException | LinkageError ignored) {
            return null;
        }
    }

    private record RitualAccessor(Method essences, Method mainIngredient, Method inputs, Method result) {}

    private record EssenceAccessor(Method aureal, Method souls, Method blood, Method experience) {
        boolean complete() {
            return aureal != null && souls != null && blood != null && experience != null;
        }
    }

    private record InputAccessor(Method ingredient, Method amount) {}

    private record ResultAccessor(Method getResult, Method getRequiredTier, Method getUpgradedTier) {}
}
