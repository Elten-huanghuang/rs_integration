package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisGemCuttingCatalog;
import com.huanghuang.rsintegration.mods.crockpot.BirdcageEggCatalog;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageRecipe;
import com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingCatalog;
import com.huanghuang.rsintegration.recipe.viewer.RecipeIdNormalizer;
import com.huanghuang.rsintegration.recipe.viewer.SophisticatedStorageRecipeIdResolver;
import com.huanghuang.rsintegration.recipe.viewer.StandardRecipeIdResolver;
import com.huanghuang.rsintegration.recipe.viewer.WishingFountainRecipeIdResolver;
import com.huanghuang.rsintegration.reflection.probes.TLMReflection;
import com.huanghuang.rsintegration.util.Reflect;

import mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe;
import mezz.jei.api.recipe.vanilla.IJeiBrewingRecipe;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** 将 JEI 原生及包装配方解析为可请求的配方 ID。 */
final class JeiRecipeIdentity {
    private static volatile boolean ironSpellBooksResolved;
    private static volatile Object ironScrollForgeMachine;
    private static volatile Object ironArcaneAnvilMachine;
    private static volatile Method ironRecipeForTargetMethod;
    private static volatile RecipeType<?> cachedTlmAltarRecipeType;

    private static final ClassValue<Method> SCROLL_OUTPUTS_METHOD = noArgMethodCache("scrollOutputs");
    private static final ClassValue<Method> RECIPE_ITEMS_METHOD = noArgMethodCache("getRecipeItems");
    private static final ClassValue<Method> TUPLE_C_METHOD = noArgMethodCache("c");
    private static final ClassValue<Method> CRAB_INPUT_METHOD = noArgMethodCache("getInput");
    private static final ClassValue<Method> TLM_OUTPUT_METHOD = noArgMethodCache("getOutput");

    private static final ClassValue<Field> BIRDCAGE_MIN_FIELD = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> type) {
            try {
                Field field = type.getDeclaredField("min");
                field.setAccessible(true);
                return field;
            } catch (ReflectiveOperationException ignored) {
                return null;
            }
        }
    };

    private static final ClassValue<GemCuttingFields> GEM_CUTTING_FIELDS = new ClassValue<>() {
        @Override
        protected GemCuttingFields computeValue(Class<?> type) {
            Field directOut = null;
            try {
                directOut = type.getDeclaredField("out");
                directOut.setAccessible(true);
            } catch (ReflectiveOperationException ignored) {
            }
            List<Field> stackFields = new ArrayList<>();
            for (Field field : type.getDeclaredFields()) {
                if (!ItemStack.class.isAssignableFrom(field.getType())) continue;
                try {
                    field.setAccessible(true);
                    stackFields.add(field);
                } catch (RuntimeException ignored) {
                }
            }
            return new GemCuttingFields(directOut, List.copyOf(stackFields));
        }
    };

    private static final ClassValue<BrewingDisplayAccessor> BREWING_DISPLAY_ACCESSORS = new ClassValue<>() {
        @Override
        protected BrewingDisplayAccessor computeValue(Class<?> type) {
            return new BrewingDisplayAccessor(
                    new Method[]{findNoArgMethod(type, "getInput"), findNoArgMethod(type, "getInputs")},
                    new Method[]{findNoArgMethod(type, "getIngredient"), findNoArgMethod(type, "getReagent")},
                    new Method[]{findNoArgMethod(type, "getOutput"), findNoArgMethod(type, "getResult")}
            );
        }
    };

    private JeiRecipeIdentity() {}

    /** 剥离 JEI 分页伪 ID 的 {@code jei.} 前缀与页码后缀，还原真实配方 ID。 */
    private static ResourceLocation unwrapJeiId(ResourceLocation id) {
        ResourceLocation normalized = RecipeIdNormalizer.normalize(id);
        if (id != null && !id.equals(normalized)) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] unwrapJeiId: {} -> {}", id, normalized);
        }
        return normalized;
    }

    static ResourceLocation getRecipeId(Object recipe) {
        String className = recipe.getClass().getName();

        ResourceLocation birdcageEggId = birdcageEggRecipeId(recipe);
        if (birdcageEggId != null) return birdcageEggId;

        ResourceLocation wishingFountainId = WishingFountainRecipeIdResolver.resolve(recipe);
        if (wishingFountainId != null) return wishingFountainId;

        // 精妙存储分组 JEI 条目携带合成伪 ID，需拆出内嵌的真实服务端配方。
        ResourceLocation groupedStorageId = SophisticatedStorageRecipeIdResolver.resolve(recipe);
        if (groupedStorageId != null) return groupedStorageId;

        // 铁魔法卷轴台与奥术铁砧在 JEI 中无配方 ID，按展示产物反查运行时虚拟目录。
        if (className.equals("io.redspace.ironsspellbooks.jei.ScrollForgeRecipe")) {
            try {
                Method outputsMethod = SCROLL_OUTPUTS_METHOD.get(recipe.getClass());
                if (outputsMethod != null) {
                    ItemStack output = firstStack(outputsMethod.invoke(recipe));
                    return lookupIronSpellBooksRecipeId(true, output);
                }
            } catch (Throwable e) {
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] Scroll Forge ID recovery failed", e);
            }
            return null;
        }
        if (isIronSpellBooksArcaneAnvilRecipe(className)) {
            try {
                Method itemsMethod = RECIPE_ITEMS_METHOD.get(recipe.getClass());
                if (itemsMethod != null) {
                    Object tuple = itemsMethod.invoke(recipe);
                    if (tuple != null) {
                        Method tupleC = TUPLE_C_METHOD.get(tuple.getClass());
                        if (tupleC != null) {
                            ItemStack output = firstStack(tupleC.invoke(tuple));
                            return lookupIronSpellBooksRecipeId(false, output);
                        }
                    }
                }
            } catch (Throwable e) {
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] Arcane Anvil ID recovery failed", e);
            }
            return null;
        }

        if (recipe instanceof PmmoSalvageRecipe salvage) {
            return salvage.recipeId();
        }

        if (className.equals("dev.shadowsoffire.apotheosis.adventure.compat.GemCuttingCategory$GemCuttingRecipe")) {
            ItemStack output = readGemCuttingOutput(recipe);
            var virtualRecipe = output.isEmpty() ? null : ApotheosisGemCuttingCatalog.recipeForTarget(output);
            return virtualRecipe == null ? null : virtualRecipe.getId();
        }

        ResourceLocation standardId = StandardRecipeIdResolver.resolve(recipe);
        if (standardId != null) return unwrapJeiId(standardId);

        try {
            Method getRL = Reflect.findMethod(recipe.getClass(), "getResourceLocation", new Class<?>[0]);
            if (getRL != null) {
                Object result = getRL.invoke(recipe);
                if (result instanceof ResourceLocation id) return unwrapJeiId(id);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] getResourceLocation failed", e);
        }

        if (className.startsWith("com.stal111.forbidden_arcanus")) {
            ResourceLocation id = JeiForbiddenRitualIdentity.getFARitualId(recipe);
            if (id != null) return unwrapJeiId(id);
        }

        if (className.equals("com.github.tartaricacid.touhoulittlemaid.compat.jei.altar.AltarRecipeWrapper")) {
            ResourceLocation id = getTlmWrapperRecipeId(recipe);
            if (id != null) return id;
        }

        if (className.startsWith("net.blay09.mods.farmingforblockheads.")) {
            ResourceLocation id = getMarketEntryId(recipe);
            if (id != null) return id;
        }

        if (className.equals("alabaster.crabbersdelight.integration.jei.CrabTrapRecipeWrapper")) {
            try {
                Method getInput = CRAB_INPUT_METHOD.get(recipe.getClass());
                if (getInput != null) {
                    ItemStack input = (ItemStack) getInput.invoke(recipe);
                    if (!input.isEmpty()) {
                        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(input.getItem());
                        if (itemId != null) {
                            return new ResourceLocation("crabbersdelight",
                                    "crab_trap_loot/" + itemId.getNamespace() + "/" + itemId.getPath());
                        }
                    }
                }
            } catch (Exception e) {
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] CrabTrapRecipeWrapper getId failed", e);
            }
            return null;
        }

        if (recipe instanceof IJeiAnvilRecipe anvilRecipe) {
            // JEI 对不可合成的铁砧页返回 null UID，属于预期不支持，不记告警。
            return anvilRecipe.getUid();
        }

        if (className.toLowerCase(Locale.ROOT).contains("brewing")) {
            ResourceLocation brewingId = findBrewingCatalogId(recipe);
            if (brewingId != null) return brewingId;
        }

        RsiCore.LOGGER.warn("[RSI-JEI-Mixin] getRecipeId failed for {} — no strategy succeeded", className);
        return null;
    }

    static boolean isIronSpellBooksJeiRecipe(String className) {
        return className.equals("io.redspace.ironsspellbooks.jei.ScrollForgeRecipe")
                || isIronSpellBooksArcaneAnvilRecipe(className);
    }

    private static boolean isIronSpellBooksArcaneAnvilRecipe(String className) {
        return className.equals("io.redspace.ironsspellbooks.jei.ArcaneAnvilRecipe")
                || className.equals("io.redspace.ironsspellbooks.jei.ArcaneAnvilJeiRecipe");
    }

    static ResourceLocation ironSpellBooksRecipeId(String className, ItemStack output) {
        if (output == null || output.isEmpty()) return null;
        try {
            return lookupIronSpellBooksRecipeId(className.endsWith("ScrollForgeRecipe"), output);
        } catch (Throwable e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] Iron's Spell Books displayed-output ID recovery failed", e);
            return null;
        }
    }

    private static ResourceLocation lookupIronSpellBooksRecipeId(boolean scrollForge, ItemStack output)
            throws ReflectiveOperationException {
        if (output == null || output.isEmpty()) return null;
        ensureIronSpellBooksBridge();
        Method lookup = ironRecipeForTargetMethod;
        Object machine = scrollForge ? ironScrollForgeMachine : ironArcaneAnvilMachine;
        if (lookup == null || machine == null) return null;
        Object found = lookup.invoke(null, machine, output);
        return found instanceof Recipe<?> recipe ? recipe.getId() : null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void ensureIronSpellBooksBridge() {
        if (ironSpellBooksResolved) return;
        try {
            Class<?> machineClass = Class.forName(
                    "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe$Machine");
            ironScrollForgeMachine = Enum.valueOf((Class<Enum>) machineClass, "SCROLL_FORGE");
            ironArcaneAnvilMachine = Enum.valueOf((Class<Enum>) machineClass, "ARCANE_ANVIL");
            ironRecipeForTargetMethod = Class.forName(
                    "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog")
                    .getMethod("recipeForTarget", machineClass, ItemStack.class);
        } catch (Throwable ignored) {
            ironScrollForgeMachine = null;
            ironArcaneAnvilMachine = null;
            ironRecipeForTargetMethod = null;
        } finally {
            ironSpellBooksResolved = true;
        }
    }

    private static ItemStack readGemCuttingOutput(Object recipe) {
        GemCuttingFields fields = GEM_CUTTING_FIELDS.get(recipe.getClass());
        if (fields.directOut() != null) {
            try {
                Object value = fields.directOut().get(recipe);
                if (value instanceof ItemStack stack && !stack.isEmpty()) return stack.copy();
            } catch (ReflectiveOperationException ignored) {
            }
        }
        for (Field field : fields.stackFields()) {
            try {
                ItemStack stack = (ItemStack) field.get(recipe);
                if (stack != null && !stack.isEmpty() && ApotheosisGemCuttingCatalog.isUnsocketedGem(stack)) {
                    return stack.copy();
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return ItemStack.EMPTY;
    }

    private static ResourceLocation findBrewingCatalogId(Object display) {
        try {
            if (display instanceof IJeiBrewingRecipe brewing) {
                ItemStack output = brewing.getPotionOutput();
                for (ItemStack input : brewing.getPotionInputs()) {
                    for (ItemStack reagent : brewing.getIngredients()) {
                        ResourceLocation id = findBrewingCatalogId(input, reagent, output);
                        if (id != null) return id;
                    }
                }
                return null;
            }
            BrewingDisplayAccessor accessor = BREWING_DISPLAY_ACCESSORS.get(display.getClass());
            ItemStack input = invokeFirstStack(display, accessor.input());
            ItemStack reagent = invokeFirstStack(display, accessor.reagent());
            ItemStack output = invokeFirstStack(display, accessor.output());
            return findBrewingCatalogId(input, reagent, output);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] brewing catalog ID lookup failed", e);
            return null;
        }
    }

    private static ResourceLocation findBrewingCatalogId(ItemStack input, ItemStack reagent, ItemStack output) {
        if (input.isEmpty() || reagent.isEmpty() || output.isEmpty()) return null;
        if (Minecraft.getInstance().level != null) {
            VanillaBrewingCatalog.ensureBuilt(Minecraft.getInstance().level);
        }
        return VanillaBrewingCatalog.findId(input, reagent, output);
    }

    private static ItemStack invokeFirstStack(Object target, Method[] methods) throws ReflectiveOperationException {
        for (Method method : methods) {
            if (method == null) continue;
            ItemStack stack = stackOrNull(method.invoke(target));
            if (stack != null) return stack;
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack firstStack(Object value) {
        ItemStack stack = stackOrNull(value);
        return stack == null ? ItemStack.EMPTY : stack;
    }

    // 显式返回空栈也算命中；只有完全读不到物品栈时才尝试备用名称。
    private static ItemStack stackOrNull(Object value) {
        if (value instanceof ItemStack stack) return stack;
        if (value instanceof Iterable<?> iterable) {
            for (Object element : iterable) {
                if (element instanceof ItemStack stack) return stack;
            }
        }
        return null;
    }

    private static ResourceLocation getTlmWrapperRecipeId(Object wrapper) {
        try {
            Method getOutput = TLM_OUTPUT_METHOD.get(wrapper.getClass());
            if (getOutput == null) return null;
            ItemStack output = (ItemStack) getOutput.invoke(wrapper);
            if (output.isEmpty()) return null;

            var level = Minecraft.getInstance().level;
            if (level == null) return null;

            RecipeType<?> recipeType = resolveTlmAltarRecipeType();
            if (recipeType == null) return null;

            var access = level.registryAccess();
            @SuppressWarnings({"unchecked", "rawtypes"})
            List<Recipe<?>> recipes = (List) level.getRecipeManager().getAllRecipesFor((RecipeType) recipeType);
            for (Recipe<?> r : recipes) {
                if (ItemStack.isSameItemSameTags(r.getResultItem(access), output)) {
                    return r.getId();
                }
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-JEI-Mixin] TLM altar recipe ID lookup failed", e);
        }
        return null;
    }

    private static RecipeType<?> resolveTlmAltarRecipeType() throws ReflectiveOperationException {
        RecipeType<?> cached = cachedTlmAltarRecipeType;
        if (cached != null) return cached;
        Field f = TLMReflection.initRecipesClass.getField("ALTAR_CRAFTING");
        RecipeType<?> recipeType = (RecipeType<?>) f.get(null);
        cachedTlmAltarRecipeType = recipeType;
        return recipeType;
    }

    static String getRecipeIdSafe(Object recipe) {
        ResourceLocation id = getRecipeId(recipe);
        return id != null ? id.toString() : "<null>";
    }

    static boolean isBirdcageEggDisplay(Object recipe) {
        return recipe != null && recipe.getClass().getName().equals(
                "com.sihenzhang.crockpot.integration.jei.ParrotLayingEggsRecipeCategory$ParrotLayingEggsRecipeWrapper");
    }

    /** 烹饪锅鸟笼换蛋仅以 JEI 包装条目暴露，通过最小产出区分普通肉与怪物肉。 */
    private static ResourceLocation birdcageEggRecipeId(Object recipe) {
        if (!isBirdcageEggDisplay(recipe)) return null;
        try {
            Field min = BIRDCAGE_MIN_FIELD.get(recipe.getClass());
            if (min == null) return null;
            return min.getInt(recipe) > 0
                    ? BirdcageEggCatalog.MEAT_EGG_ID
                    : BirdcageEggCatalog.MONSTER_MEAT_EGG_ID;
        } catch (ReflectiveOperationException e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] Birdcage egg display ID recovery failed", e);
            return null;
        }
    }

    private static ResourceLocation getMarketEntryId(Object recipe) {
        try {
            Method getEntryId = Reflect.findMethod(recipe.getClass(), "getEntryId", new Class<?>[0]);
            if (getEntryId != null) {
                Object result = getEntryId.invoke(recipe);
                if (result instanceof UUID uuid) {
                    return new ResourceLocation("farmingforblockheads", "market/" + uuid);
                }
            }
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] getMarketEntryId failed", e);
        }
        return null;
    }

    private static ClassValue<Method> noArgMethodCache(String name) {
        return new ClassValue<>() {
            @Override
            protected Method computeValue(Class<?> type) {
                return findNoArgMethod(type, name);
            }
        };
    }

    private static Method findNoArgMethod(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private record GemCuttingFields(Field directOut, List<Field> stackFields) {}

    private record BrewingDisplayAccessor(Method[] input, Method[] reagent, Method[] output) {}
}
