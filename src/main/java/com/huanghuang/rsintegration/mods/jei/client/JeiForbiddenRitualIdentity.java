package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 从禁忌魔法注册表恢复 JEI 仪式 ID，保留现有指纹探测与缓存。 */
final class JeiForbiddenRitualIdentity {
    private JeiForbiddenRitualIdentity() {}

    private static final Map<String, ResourceLocation> faFingerprintCache =
            new ConcurrentHashMap<>();
    private static volatile boolean faCacheBuilt;

    static ResourceLocation getFARitualId(Object recipe) {
        try {
            Object ritual = unpackFaRitual(recipe);
            var level = Minecraft.getInstance().level;
            if (level == null) {
                RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] FA ritual ID: Minecraft.level is null");
                return null;
            }

            Optional<?> optKey;
            try {
                @SuppressWarnings({"unchecked", "rawtypes"})
                var registry = (Registry) getFaRegistry(level);
                if (registry == null) return null;

                // 1. Identity match via registry.getKey() (like betterjei)
                ResourceLocation key = registry.getKey(ritual);
                if (key != null) return key;

                // 2. getResourceKey() fallback
                optKey = registry.getResourceKey(ritual);
                if (optKey.isPresent()) {
                    return ((ResourceKey<?>) optKey.get()).location();
                }

                // 3. Build fingerprint cache on first use, then lookup
                ensureFaFingerprintCache(registry);
                String fp = buildFaFingerprint(ritual);
                ResourceLocation cached = faFingerprintCache.get(fp);
                if (cached != null) return cached;

                // 4. Per-call direct field comparison (handles wrapper/clone objects
                //    whose Ingredient.getItems() order differs from the cache entry)
                ResourceLocation fallback = faFingerprintMatch(registry, ritual);
                if (fallback != null) return fallback;

                RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] FA ritual not found ({} entries, fp={})",
                        registry.keySet().size(), fp);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] FA registry access failed", e);
                // Fallback: try per-call fingerprint match with whatever registry we have
                return faFingerprintMatch(null, ritual);
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] FA ritual ID lookup failed", e);
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void ensureFaFingerprintCache(Registry registry) {
        if (faCacheBuilt) return;

        try {
            int skipped = 0;
            int failed = 0;
            for (Object rawEntry : registry.entrySet()) {
                    Map.Entry<?, ?> entry = (Map.Entry<?, ?>) rawEntry;
                try {
                    var key = (ResourceKey<?>) entry.getKey();
                    Object value = entry.getValue();
                    if (value == null || !FAReflection.ritualClass.isInstance(value)) {
                        skipped++;
                        continue;
                    }
                    String fp = buildFaFingerprint(value);
                    if (fp != null && !fp.isEmpty()) {
                        faFingerprintCache.put(fp, key.location());
                    } else {
                        failed++;
                    }
                } catch (Exception e) {
                    failed++;
                    RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] FA cache entry failed", e);
                }
            }
            faCacheBuilt = true;
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] FA fingerprint cache built: {} entries (skipped={} failed={})",
                    faFingerprintCache.size(), skipped, failed);
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] FA fingerprint cache build failed", e);
        }
    }

    /** Build a fingerprint string matching betterjei's format for uniqueness. */
    private static String buildFaFingerprint(Object ritual) {
        try {
            StringBuilder sb = new StringBuilder();
            Class<?> c = ritual.getClass();

            // Essences: all 4 ints
            Object essences = c.getMethod("essences").invoke(ritual);
            if (essences != null) {
                Class<?> ec = essences.getClass();
                sb.append("E=")
                  .append(ec.getMethod("aureal").invoke(essences)).append(',')
                  .append(ec.getMethod("souls").invoke(essences)).append(',')
                  .append(ec.getMethod("blood").invoke(essences)).append(',')
                  .append(ec.getMethod("experience").invoke(essences))
                  .append('|');
            }

            // Main ingredient: first matching item's registry name
            Object mainIng = c.getMethod("mainIngredient").invoke(ritual);
            if (mainIng instanceof Ingredient ing) {
                ItemStack[] items = ing.getItems();
                if (items.length > 0) {
                    ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(
                            items[0].getItem());
                    sb.append("M=").append(itemId != null ? itemId : "?").append('|');
                }
            }

            // All inputs: ingredient first item + amount
            @SuppressWarnings("unchecked")
            List<?> inputs = (List<?>) c.getMethod("inputs").invoke(ritual);
            if (inputs != null) {
                for (int i = 0; i < inputs.size(); i++) {
                    Object ri = inputs.get(i);
                    Class<?> ric = ri.getClass();
                    Ingredient ing = (Ingredient) ric.getMethod("ingredient").invoke(ri);
                    int amt = (int) ric.getMethod("amount").invoke(ri);
                    ItemStack[] items = ing.getItems();
                    String itemName = items.length > 0
                            ? String.valueOf(BuiltInRegistries.ITEM.getKey(items[0].getItem()))
                            : "?";
                    sb.append('I').append(i).append('=').append(itemName).append(':').append(amt).append('|');
                }
            }

            return sb.toString();
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] FA fingerprint build failed", e);
            return "";
        }
    }

    /** Get FA ritual registry, with Forge RegistryManager fallback (like betterjei). */
    private static Registry<?> getFaRegistry(ClientLevel level) {
        try {
            Field f = FAReflection.faRegistriesClass.getField("RITUAL");
            Object regKey = f.get(null);
            @SuppressWarnings({"unchecked", "rawtypes"})
            var key = (ResourceKey<? extends Registry<?>>) regKey;
            return level.registryAccess().registryOrThrow(key);
        } catch (Exception e1) {
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] FA registryOrThrow failed, trying RegistryManager", e1);
            try {
                Class<?> rmClass = Class.forName("net.minecraftforge.registries.RegistryManager");
                Field activeField = rmClass.getField("ACTIVE");
                Object active = activeField.get(null);
                for (Method m : active.getClass().getMethods()) {
                    if (m.getName().equals("getRegistry") && m.getParameterCount() == 1) {
                        m.setAccessible(true);
                        Field f = FAReflection.faRegistriesClass.getField("RITUAL");
                        Object key = f.get(null);
                        Object reg = m.invoke(active, key);
                        if (reg instanceof Registry<?> r) return r;
                    }
                }
            } catch (Exception e2) {
                RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] FA RegistryManager fallback also failed", e2);
            }
        }
        return null;
    }

    /**
     * Per-call fingerprint match as last-resort fallback.
     * Compares essences + result data directly, bypassing broken RitualResult.equals().
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ResourceLocation faFingerprintMatch(
            Registry registry, Object target) {
        try {
            Method essencesM = FAReflection.ritualClass.getMethod("essences");
            Method resultM = FAReflection.ritualClass.getMethod("result");
            Method inputsM = FAReflection.ritualClass.getMethod("inputs");
            Method aurealM = FAReflection.essencesDefinitionClass.getMethod("aureal");
            Method soulsM  = FAReflection.essencesDefinitionClass.getMethod("souls");
            Method bloodM  = FAReflection.essencesDefinitionClass.getMethod("blood");
            Method expM    = FAReflection.essencesDefinitionClass.getMethod("experience");

            Object targetResult = resultM.invoke(target);
            Object targetEssences = essencesM.invoke(target);
            List<?> targetInputs = (List<?>) inputsM.invoke(target);
            int targetInputCount = targetInputs != null ? targetInputs.size() : 0;
            int ta = (int) aurealM.invoke(targetEssences);
            int ts = (int) soulsM.invoke(targetEssences);
            int tb = (int) bloodM.invoke(targetEssences);
            int te = (int) expM.invoke(targetEssences);

            // If registry is null, try to get it now
            if (registry == null) {
                var level = Minecraft.getInstance().level;
                if (level == null) return null;
                registry = getFaRegistry(level);
                if (registry == null) return null;
            }

            for (Object key : registry.keySet()) {
                Object candidate = registry.get((ResourceKey<?>) key);
                if (candidate == null || !FAReflection.ritualClass.isInstance(candidate)) continue;

                Object candResult = resultM.invoke(candidate);
                Object candEssences = essencesM.invoke(candidate);

                if ((int) aurealM.invoke(candEssences) != ta) continue;
                if ((int) soulsM.invoke(candEssences)  != ts) continue;
                if ((int) bloodM.invoke(candEssences)  != tb) continue;
                if ((int) expM.invoke(candEssences)    != te) continue;

                List<?> candInputs = (List<?>) inputsM.invoke(candidate);
                if ((candInputs != null ? candInputs.size() : 0) != targetInputCount) continue;

                if (FAReflection.createItemResultClass.isInstance(targetResult)
                        && FAReflection.createItemResultClass.isInstance(candResult)) {
                    Method getResultM =
                            FAReflection.createItemResultClass.getMethod("getResult");
                    ItemStack targetOut = (ItemStack) getResultM.invoke(targetResult);
                    ItemStack candOut = (ItemStack) getResultM.invoke(candResult);
                    if (ItemStack.isSameItemSameTags(targetOut, candOut)) {
                        return ((ResourceKey<?>) key).location();
                    }
                } else if (FAReflection.upgradeTierResultClass.isInstance(targetResult)
                        && FAReflection.upgradeTierResultClass.isInstance(candResult)) {
                    Method getReqM =
                            FAReflection.upgradeTierResultClass.getMethod("getRequiredTier");
                    Method getUpM =
                            FAReflection.upgradeTierResultClass.getMethod("getUpgradedTier");
                    if ((int) getReqM.invoke(targetResult) == (int) getReqM.invoke(candResult)
                            && (int) getUpM.invoke(targetResult) == (int) getUpM.invoke(candResult)) {
                        return ((ResourceKey<?>) key).location();
                    }
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] FA fingerprint match failed", e);
        }
        return null;
    }

    /** Extract the underlying {@code Ritual} from a JEI display wrapper if present. */
    private static Object unpackFaRitual(Object obj) {
        String name = obj.getClass().getName();
        if (!name.startsWith("com.stal111.forbidden_arcanus")) return obj;
        // Try getRitual() first, then ritual() for Java Records
        for (String methodName : new String[]{"getRitual", "ritual"}) {
            try {
                Method m = obj.getClass().getMethod(methodName);
                Object inner = m.invoke(obj);
                if (inner != null
                        && inner.getClass().getName().startsWith("com.stal111.forbidden_arcanus")) {
                    return inner;
                }
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] ritual method probe failed", e); }
        }
        return obj;
    }
}
