package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.mods.lychee.LycheeVirtualRecipeHandler;
import com.huanghuang.rsintegration.util.ModIds;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** 兼容新旧 JEI 布局访问器，并读取配方对象和当前显示槽。 */
final class JeiRecipeLayoutAccess {
    private static final ResourceLocation FA_HEPHAESTUS_SMITHING_UID =
            new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_smithing");
    private static final String[] LAYOUT_METHOD_NAMES = {"getRecipeLayout", "recipeLayout"};

    private static final ClassValue<List<Method>> LAYOUT_ACCESSORS = new ClassValue<>() {
        @Override
        protected List<Method> computeValue(Class<?> type) {
            List<Method> methods = new ArrayList<>(LAYOUT_METHOD_NAMES.length);
            for (String methodName : LAYOUT_METHOD_NAMES) {
                try {
                    methods.add(type.getMethod(methodName));
                } catch (NoSuchMethodException | RuntimeException ignored) {
                }
            }
            return List.copyOf(methods);
        }
    };

    private static final ClassValue<List<Field>> RECIPE_FIELDS = new ClassValue<>() {
        @Override
        protected List<Field> computeValue(Class<?> type) {
            List<Field> fields = new ArrayList<>();
            for (Class<?> scan = type; scan != null; scan = scan.getSuperclass()) {
                try {
                    fields.add(scan.getDeclaredField("recipe"));
                } catch (NoSuchFieldException ignored) {
                } catch (RuntimeException ignored) {
                    break;
                }
            }
            return List.copyOf(fields);
        }
    };

    private static final ClassValue<Field> INITIAL_RECIPES_FIELD = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> type) {
            for (Class<?> scan = type; scan != null; scan = scan.getSuperclass()) {
                try {
                    return scan.getDeclaredField("initialRecipes");
                } catch (NoSuchFieldException ignored) {
                } catch (RuntimeException ignored) {
                    return null;
                }
            }
            return null;
        }
    };

    private JeiRecipeLayoutAccess() {}

    static IRecipeLayoutDrawable<?> getRecipeLayout(Object layout) {
        if (layout == null) return null;
        try {
            for (Method method : LAYOUT_ACCESSORS.get(layout.getClass())) {
                try {
                    Object result = method.invoke(layout);
                    if (result instanceof IRecipeLayoutDrawable<?> drawable) return drawable;
                } catch (ReflectiveOperationException ignored) {
                    // 按候选顺序继续尝试下一个受支持的布局访问方法。
                }
            }
        } catch (RuntimeException ignored) {
        }
        RsiCore.LOGGER.warn("[RSI-JEI-Mixin] Unsupported recipe layout wrapper: {}",
                layout.getClass().getName());
        return null;
    }

    static Object getRecipeFromLayout(IRecipeLayoutDrawable<?> layout) {
        if (layout == null) return null;
        try {
            Object recipe = layout.getRecipe();
            if (recipe != null) return recipe;
        } catch (Throwable e) {
            // 部分可选 JEI 扩展针对不同 API 版本编译，记录异常但不中断其余页面。
            RsiCore.LOGGER.warn("[RSI-JEI-Mixin] getRecipe() failed: layoutClass={} category={} error={}",
                    layout.getClass().getName(), safeCategoryUid(layout), e.toString());
        }

        // 部分包装布局的 getRecipe() 会返回 null，沿整条父类链逐个尝试读取底层私有 recipe 字段。
        try {
            for (Field field : RECIPE_FIELDS.get(layout.getClass())) {
                field.setAccessible(true);
                Object recipe = field.get(layout);
                if (recipe != null) {
                    RsiCore.LOGGER.debug("[RSI-JEI-Mixin] recovered recipe from {}.recipe (layoutClass={})",
                            field.getDeclaringClass().getName(), layout.getClass().getName());
                    return recipe;
                }
            }
        } catch (Throwable e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] recipe field probe failed: layoutClass={}",
                    layout.getClass().getName(), e);
        }

        Object recovered = recoverLycheeRecipe(layout);
        if (recovered != null) return recovered;

        String category = safeCategoryUid(layout);
        if (category != null && category.startsWith("lychee:")) {
            RsiCore.LOGGER.warn("[RSI-JEI-Mixin] Lychee layout has no recipe: layoutClass={} category={}",
                    layout.getClass().getName(), category);
        }
        return null;
    }

    /** Lychee 5.1 在部分 JEI 组合下会丢失 drawable 上的配方引用，兜底从分类的 initialRecipes 按产物匹配。 */
    private static Object recoverLycheeRecipe(IRecipeLayoutDrawable<?> layout) {
        String category = safeCategoryUid(layout);
        if (category == null || !category.startsWith("lychee:item_inside/")) return null;
        try {
            Object recipeCategory = layout.getRecipeCategory();
            Field field = INITIAL_RECIPES_FIELD.get(recipeCategory.getClass());
            if (field == null) return null;
            field.setAccessible(true);
            Object raw = field.get(recipeCategory);
            if (!(raw instanceof Iterable<?> recipes)) return null;

            ItemStack renderedOutput = extractOutputStack(layout);
            Object soleCandidate = null;
            int supportedCount = 0;
            for (Object candidate : recipes) {
                if (!(candidate instanceof Recipe<?> recipe)
                        || !LycheeVirtualRecipeHandler.isSupported(candidate)) {
                    continue;
                }
                soleCandidate = candidate;
                supportedCount++;
                if (renderedOutput != null && !renderedOutput.isEmpty() && Minecraft.getInstance().level != null) {
                    ItemStack expected = new LycheeVirtualRecipeHandler()
                            .getResultItem(recipe, Minecraft.getInstance().level.registryAccess());
                    if (!expected.isEmpty() && ItemStack.isSameItemSameTags(renderedOutput, expected)) {
                        RsiCore.LOGGER.debug("[RSI-JEI-Mixin] recovered Lychee recipe by output: {}", recipe.getId());
                        return candidate;
                    }
                }
            }
            if (supportedCount == 1) {
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] recovered sole Lychee recipe: {}",
                        ((Recipe<?>) soleCandidate).getId());
                return soleCandidate;
            }
        } catch (Throwable e) {
            RsiCore.LOGGER.debug("[RSI-JEI-Mixin] Lychee category recipe recovery failed", e);
        }
        return null;
    }

    static String safeCategoryUid(IRecipeLayoutDrawable<?> layout) {
        try {
            return layout.getRecipeCategory().getRecipeType().getUid().toString();
        } catch (Exception e) {
            return "?";
        }
    }

    /** 提取 JEI 配方布局中首个 OUTPUT 槽的展示物品，用于捕获共享配方 ID 的动态 NBT 变体产物。 */
    static ItemStack extractOutputStack(IRecipeLayoutDrawable<?> recipeLayout) {
        try {
            IRecipeSlotsView slotsView = recipeLayout.getRecipeSlotsView();
            var outputSlots = slotsView.getSlotViews(RecipeIngredientRole.OUTPUT);
            for (IRecipeSlotView slot : outputSlots) {
                ItemStack out = slot.getDisplayedItemStack().orElse(null);
                if (out != null && !out.isEmpty()) return out.copy();
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-JEI-Mixin] Failed to extract output stack", e);
        }
        return null;
    }

    @Nullable
    private static ItemStack extractFirstDisplayedInput(IRecipeLayoutDrawable<?> recipeLayout) {
        try {
            IRecipeSlotsView slotsView = recipeLayout.getRecipeSlotsView();
            for (IRecipeSlotView slot : slotsView.getSlotViews(RecipeIngredientRole.INPUT)) {
                ItemStack displayed = slot.getDisplayedItemStack().orElse(null);
                if (displayed != null && !displayed.isEmpty()) {
                    return displayed.copy();
                }
            }
            return null;
        } catch (RuntimeException failure) {
            RsiCore.LOGGER.debug("[RSI-JEI] Failed to extract displayed input", failure);
            return null;
        }
    }

    @Nullable
    static ItemStack extractResolverDisplayedInput(IRecipeLayoutDrawable<?> recipeLayout) {
        try {
            IRecipeSlotsView slotsView = recipeLayout.getRecipeSlotsView();
            for (String slotName : List.of("itemIn", "input", "base", "reagent")) {
                ItemStack displayed = slotsView.findSlotByName(slotName)
                        .flatMap(IRecipeSlotView::getDisplayedItemStack)
                        .orElse(null);
                if (displayed != null && !displayed.isEmpty()) {
                    return displayed.copy();
                }
            }
        } catch (RuntimeException failure) {
            RsiCore.LOGGER.debug("[RSI-JEI] Failed to extract named resolver input", failure);
        }
        return extractFirstDisplayedInput(recipeLayout);
    }

    /**
     * 提取禁忌魔法锻造配方在 JEI 中展示的具体底材：
     * hephaestus_smithing 分类主材位于输入槽 0；原版 smithing 分类底材优先按 "base" 槽名或输入槽 1 读取。
     */
    static ItemStack extractFaSmithingBaseItem(IRecipeLayoutDrawable<?> recipeLayout) {
        try {
            IRecipeSlotsView slotsView = recipeLayout.getRecipeSlotsView();
            ResourceLocation uid = recipeLayout.getRecipeCategory().getRecipeType().getUid();

            if (FA_HEPHAESTUS_SMITHING_UID.equals(uid)) {
                var inputSlots = slotsView.getSlotViews(RecipeIngredientRole.INPUT);
                if (!inputSlots.isEmpty()) {
                    return inputSlots.get(0).getDisplayedItemStack().orElse(null);
                }
            }

            Optional<IRecipeSlotView> named = slotsView.findSlotByName("base");
            if (named.isPresent()) {
                return named.get().getDisplayedItemStack().orElse(null);
            }
            var inputSlots = slotsView.getSlotViews(RecipeIngredientRole.INPUT);
            if (inputSlots.size() >= 2) {
                return inputSlots.get(1).getDisplayedItemStack().orElse(null);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-JEI-Mixin] Failed to extract FA smithing base item", e);
        }
        return null;
    }
}
