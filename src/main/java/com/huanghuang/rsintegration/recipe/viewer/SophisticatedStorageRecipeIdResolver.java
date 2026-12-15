package com.huanghuang.rsintegration.recipe.viewer;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.lang.reflect.Method;

/** 将精妙存储分组 JEI 展示条目解析为真实服务端配方 ID。 */
public final class SophisticatedStorageRecipeIdResolver {
    private static final String GROUPED_RECIPE_CLASS =
            "net.p3pp3rf1y.sophisticatedstorage.compat.recipeviewers.common.TierUpgradeDisplayRecipe";
    private static final String CORE_SPEC_PREFIX =
            "net.p3pp3rf1y.sophisticatedcore.compat.recipeviewers.common.CraftingDisplaySpec$";

    private static final ClassValue<Method> RECIPE_METHOD = noArgMethodCache("recipe");
    private static final ClassValue<Method> SPEC_METHOD = noArgMethodCache("spec");
    private static final ClassValue<Method> REPLACED_IDS_METHOD = noArgMethodCache("replacedRecipeIds");

    private SophisticatedStorageRecipeIdResolver() {}

    @Nullable
    public static ResourceLocation resolve(Object displayRecipe) {
        if (displayRecipe == null) {
            return null;
        }
        try {
            String className = displayRecipe.getClass().getName();
            if (GROUPED_RECIPE_CLASS.equals(className)) {
                Method recipeMethod = RECIPE_METHOD.get(displayRecipe.getClass());
                if (recipeMethod == null) return null;
                Object wrapped = recipeMethod.invoke(displayRecipe);
                if (!(wrapped instanceof Recipe<?> recipe) || wrapped == displayRecipe) return null;
                return StandardRecipeIdResolver.resolve(recipe);
            }

            // Sophisticated Core 1.3+ 的分组展示配方通过 spec 携带被替换的真实服务端配方 ID。
            if (className.startsWith(CORE_SPEC_PREFIX)) {
                Method specMethod = SPEC_METHOD.get(displayRecipe.getClass());
                if (specMethod == null) return null;
                Object spec = specMethod.invoke(displayRecipe);
                if (spec == null) return null;
                Method replacedMethod = REPLACED_IDS_METHOD.get(spec.getClass());
                if (replacedMethod == null) return null;
                Object ids = replacedMethod.invoke(spec);
                if (ids instanceof Iterable<?> iterable) {
                    for (Object id : iterable) {
                        if (id instanceof ResourceLocation location) return location;
                    }
                }
            }
            return null;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    private static ClassValue<Method> noArgMethodCache(String name) {
        return new ClassValue<>() {
            @Override
            protected Method computeValue(Class<?> type) {
                try {
                    return type.getMethod(name);
                } catch (NoSuchMethodException ignored) {
                    return null;
                }
            }
        };
    }
}
