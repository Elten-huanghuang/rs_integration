package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.RSIntegrationMod;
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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import javax.annotation.Nullable;

/** 兼容新旧 JEI 布局访问器，并读取配方对象和当前显示槽。 */
final class JeiRecipeLayoutAccess {
    private JeiRecipeLayoutAccess() {}

    static IRecipeLayoutDrawable<?> getRecipeLayout(Object layout) {
        if (layout == null) return null;
        for (String methodName : new String[]{"getRecipeLayout", "recipeLayout"}) {
            try {
                Method method = layout.getClass().getMethod(methodName);
                Object result = method.invoke(layout);
                if (result instanceof IRecipeLayoutDrawable<?> drawable) return drawable;
            } catch (ReflectiveOperationException ignored) {
                // JEI 15.49 renamed the accessor; try the other supported name.
            }
        }
        RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] Unsupported recipe layout wrapper: {}",
                layout.getClass().getName());
        return null;
    }

    static Object getRecipeFromLayout(IRecipeLayoutDrawable<?> layout) {
        if (layout == null) return null;
        try {
            Object recipe = layout.getRecipe();
            if (recipe != null) return recipe;
        } catch (Throwable e) {
            // A few optional JEI integrations ship layouts compiled against a
            // different API revision. Keep the rest of JEI usable, but retain
            // the exception so the incompatibility is diagnosable.
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] getRecipe() failed: layoutClass={} category={} error={}",
                    layout.getClass().getName(), safeCategoryUid(layout), e.toString());
        }

        // JEI's public implementation stores the recipe in a private field.
        // This fallback covers wrapper layouts which accidentally return null
        // from the interface method while still retaining the delegate.
        for (Class<?> type = layout.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField("recipe");
                field.setAccessible(true);
                Object recipe = field.get(layout);
                if (recipe != null) {
                    RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] recovered recipe from {}.recipe (layoutClass={})",
                            type.getName(), layout.getClass().getName());
                    return recipe;
                }
            } catch (NoSuchFieldException ignored) {
                // Continue through the superclass chain.
            } catch (Throwable e) {
                RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] recipe field probe failed: layoutClass={}",
                        layout.getClass().getName(), e);
                break;
            }
        }

        Object recovered = recoverLycheeRecipe(layout);
        if (recovered != null) return recovered;

        String category = safeCategoryUid(layout);
        if (category != null && category.startsWith("lychee:")) {
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] Lychee layout has no recipe: layoutClass={} category={}",
                    layout.getClass().getName(), category);
        }
        return null;
    }

    /**
     * Lychee 5.1 keeps the category's source list in {@code initialRecipes}.
     * On affected JEI/Lychee combinations the drawable loses its recipe
     * reference, but the category and rendered output remain available. Use
     * that data to recover the supported recipe by its output stack.
     */
    private static Object recoverLycheeRecipe(IRecipeLayoutDrawable<?> layout) {
        String category = safeCategoryUid(layout);
        if (category == null || !category.startsWith("lychee:item_inside/")) return null;
        try {
            Object recipeCategory = layout.getRecipeCategory();
            Field field = null;
            for (Class<?> type = recipeCategory.getClass(); type != null && field == null; type = type.getSuperclass()) {
                try {
                    field = type.getDeclaredField("initialRecipes");
                } catch (NoSuchFieldException ignored) {
                    // Continue through Lychee's category hierarchy.
                }
            }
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
                        RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] recovered Lychee recipe by output: {}", recipe.getId());
                        return candidate;
                    }
                }
            }
            if (supportedCount == 1) {
                RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] recovered sole Lychee recipe: {}",
                        ((Recipe<?>) soleCandidate).getId());
                return soleCandidate;
            }
        } catch (Throwable e) {
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] Lychee category recipe recovery failed", e);
        }
        return null;
    }

    static String safeCategoryUid(IRecipeLayoutDrawable<?> layout) {
        try {
            return layout.getRecipeCategory().getRecipeType().getUid().toString();
        } catch (Exception e) { return "?"; }
    }

    private static final ResourceLocation FA_HEPHAESTUS_SMITHING_UID =
            new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_smithing");

    /**
     * Extracts the first OUTPUT slot's displayed stack from a JEI recipe layout.
     * Used to capture NBT-variant outputs that share one recipe id — e.g. WR
     * arcane iterator enchant recipes render the leveled book ("Curse II") in the
     * output slot even though the recipe declares no static output.
     */
    static ItemStack extractOutputStack(IRecipeLayoutDrawable<?> recipeLayout) {
        try {
            IRecipeSlotsView slotsView = recipeLayout.getRecipeSlotsView();
            var outputSlots = slotsView.getSlotViews(RecipeIngredientRole.OUTPUT);
            for (IRecipeSlotView slot : outputSlots) {
                ItemStack out = slot.getDisplayedItemStack().orElse(null);
                if (out != null && !out.isEmpty()) return out.copy();
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] Failed to extract output stack", e);
        }
        return null;
    }

    @Nullable
    private static ItemStack extractFirstDisplayedInput(
            IRecipeLayoutDrawable<?> recipeLayout
    ) {
        try {
            IRecipeSlotsView slotsView =
                    recipeLayout.getRecipeSlotsView();
            for (IRecipeSlotView slot : slotsView.getSlotViews(
                    RecipeIngredientRole.INPUT)) {
                ItemStack displayed = slot.getDisplayedItemStack()
                        .orElse(null);
                if (displayed != null && !displayed.isEmpty()) {
                    return displayed.copy();
                }
            }
            return null;
        } catch (RuntimeException failure) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-JEI] Failed to extract displayed input",
                    failure
            );
            return null;
        }
    }

    @Nullable
    static ItemStack extractResolverDisplayedInput(
            IRecipeLayoutDrawable<?> recipeLayout
    ) {
        try {
            IRecipeSlotsView slotsView =
                    recipeLayout.getRecipeSlotsView();
            for (String slotName : List.of(
                    "itemIn", "input", "base", "reagent"
            )) {
                ItemStack displayed = slotsView.findSlotByName(slotName)
                        .flatMap(IRecipeSlotView::getDisplayedItemStack)
                        .orElse(null);
                if (displayed != null && !displayed.isEmpty()) {
                    return displayed.copy();
                }
            }
        } catch (RuntimeException failure) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-JEI] Failed to extract named resolver input",
                    failure
            );
        }
        return extractFirstDisplayedInput(recipeLayout);
    }

    /**
     * Extracts the specific base item displayed in JEI for an FA
     * smithing recipe.  Two layouts exist:
     * <ul>
     *   <li>{@code hephaestus_smithing} — FA's own category; the
     *       {@code mainIngredient} is the <b>first</b> INPUT slot (index 0).</li>
     *   <li>{@code minecraft:smithing} — synthetic {@code SmithingTransformRecipe};
     *       standard vanilla layout: template(0), <b>base(1)</b>, addition(2).</li>
     * </ul>
     */
    static ItemStack extractFaSmithingBaseItem(IRecipeLayoutDrawable<?> recipeLayout) {
        try {
            IRecipeSlotsView slotsView = recipeLayout.getRecipeSlotsView();
            ResourceLocation uid = recipeLayout.getRecipeCategory().getRecipeType().getUid();

            // FA hephaestus_smithing: mainIngredient is INPUT slot 0
            if (FA_HEPHAESTUS_SMITHING_UID.equals(uid)) {
                var inputSlots = slotsView.getSlotViews(RecipeIngredientRole.INPUT);
                if (!inputSlots.isEmpty()) {
                    return inputSlots.get(0).getDisplayedItemStack().orElse(null);
                }
            }

            // Vanilla smithing: standard layout template/base/addition
            // Named "base" slot first, then index 1
            Optional<IRecipeSlotView> named = slotsView.findSlotByName("base");
            if (named.isPresent()) {
                return named.get().getDisplayedItemStack().orElse(null);
            }
            var inputSlots = slotsView.getSlotViews(RecipeIngredientRole.INPUT);
            if (inputSlots.size() >= 2) {
                return inputSlots.get(1).getDisplayedItemStack().orElse(null);
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] Failed to extract FA smithing base item", e);
        }
        return null;
    }
}
