package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge.FavoriteResult;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge.JeiProvider;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mixin.jei.accessor.BookmarkOverlayAccessor;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.core.RsiCore;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.runtime.IBookmarkOverlay;
import mezz.jei.api.runtime.IIngredientListOverlay;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.gui.bookmarks.IngredientBookmark;
import mezz.jei.gui.overlay.bookmarks.BookmarkOverlay;
import mezz.jei.gui.recipes.lookups.ILookupState;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 仅在 JEI 已加载时触达的适配器，避免无 JEI（如纯 EMI）环境下加载 RecipeBrowserBridge 时触发 JEI 字节码验证失败。 */
public final class RecipeBrowserJeiAdapter implements JeiProvider {
    private final Supplier<IJeiRuntime> supplier;

    public RecipeBrowserJeiAdapter(Supplier<IJeiRuntime> supplier) {
        this.supplier = supplier;
    }

    @Override
    @Nullable
    public IJeiRuntime getRuntime() {
        return supplier.get();
    }

    @Nullable
    public static IJeiRuntime runtime() {
        return RecipeBrowserBridge.getJeiRuntime() instanceof IJeiRuntime runtime ? runtime : null;
    }

    @Override
    public boolean showRecipesOrUses(ItemStack stack, boolean uses) {
        IJeiRuntime runtime = getRuntime();
        if (runtime == null || stack.isEmpty()) return false;
        var role = uses ? RecipeIngredientRole.INPUT : RecipeIngredientRole.OUTPUT;
        var factory = runtime.getJeiHelpers().getFocusFactory();
        if (FluidTokenItem.isToken(stack)) {
            var fluid = FluidTokenItem.fluid(stack);
            if (fluid.isEmpty()) return false;
            runtime.getRecipesGui().show(factory.createFocus(role, ForgeTypes.FLUID_STACK, fluid));
        } else {
            runtime.getRecipesGui().show(factory.createFocus(role, VanillaTypes.ITEM_STACK, stack));
        }
        return true;
    }

    @Nullable
    @Override
    public String hoveredDisplayName() {
        IJeiRuntime runtime = getRuntime();
        if (runtime == null) return null;

        try {
            ITypedIngredient<?> typed = hoveredJeiIngredient(runtime);
            if (typed == null) return null;
            Optional<ItemStack> stack = typed.getItemStack();
            if (stack.isEmpty() || stack.get().isEmpty()) return null;
            ItemStack item = stack.get();
            return jeiDisplayName(runtime, typed, item);
        } catch (LinkageError | RuntimeException failure) {
            RsiCore.LOGGER.debug(
                    "[RSI-StorageSearch] JEI ingredient lookup failed", failure);
            return null;
        }
    }

    @Nullable
    private static ITypedIngredient<?> hoveredJeiIngredient(IJeiRuntime runtime) {
        IIngredientListOverlay list = runtime.getIngredientListOverlay();
        if (list != null && list.isListDisplayed()) {
            Optional<ITypedIngredient<?>> ingredient = list.getIngredientUnderMouse();
            if (ingredient.isPresent()) return ingredient.get();
        }

        IBookmarkOverlay bookmarks = runtime.getBookmarkOverlay();
        if (bookmarks != null) {
            Optional<ITypedIngredient<?>> ingredient = bookmarks.getIngredientUnderMouse();
            if (ingredient.isPresent()) return ingredient.get();
        }

        // The public JEI runtime also exposes the ingredient under the mouse
        // in an open recipe view, which is not part of either overlay above.
        if (runtime.getRecipesGui() == null) return null;
        Optional<ItemStack> recipeItem = runtime.getRecipesGui()
                .getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
        return recipeItem
                .filter(item -> !item.isEmpty())
                .flatMap(item -> runtime.getIngredientManager()
                        .createTypedIngredient(VanillaTypes.ITEM_STACK, item))
                .orElse(null);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String jeiDisplayName(IJeiRuntime runtime,
                                         ITypedIngredient<?> typed,
                                         ItemStack fallback) {
        try {
            Object ingredient = typed.getIngredient();
            IIngredientHelper helper = runtime.getIngredientManager().getIngredientHelper(ingredient);
            String displayName = helper.getDisplayName(ingredient);
            if (displayName != null && !displayName.isBlank()) return displayName;
        } catch (LinkageError | RuntimeException failure) {
            RsiCore.LOGGER.debug(
                    "[RSI-StorageSearch] JEI display-name lookup failed", failure);
        }
        return fallback.getHoverName().getString();
    }

    @Nullable
    @Override
    public ItemStack hoveredListItem() {
        IJeiRuntime runtime = getRuntime();
        return runtime == null ? null : runtime.getIngredientListOverlay().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
    }

    @Override
    public boolean hasSearchFocus() {
        IJeiRuntime runtime = getRuntime();
        return runtime != null && runtime.getIngredientListOverlay().hasKeyboardFocus();
    }

    @Override
    public Optional<ItemStack> focusedOutput(Predicate<ItemStack> accepts) {
        IJeiRuntime runtime = getRuntime();
        if (runtime == null) return Optional.empty();
        return Reflect.getField(runtime.getRecipesGui(), "logic")
                .flatMap(logic -> Reflect.getField(logic, "state"))
                .filter(ILookupState.class::isInstance).map(ILookupState.class::cast)
                .flatMap(state -> state.getFocuses().getItemStackFocuses(RecipeIngredientRole.OUTPUT)
                        .map(focus -> focus.getTypedValue().getIngredient())
                        .filter(stack -> !stack.isEmpty() && accepts.test(stack))
                        .findFirst()).map(stack -> stack.copyWithCount(1));
    }

    @Override
    public void setSearchText(String value) {
        IJeiRuntime runtime = getRuntime();
        if (runtime != null) runtime.getIngredientFilter().setFilterText(value);
    }

    @Nullable
    @Override
    public String getSearchText() {
        IJeiRuntime runtime = getRuntime();
        return runtime == null ? null : runtime.getIngredientFilter().getFilterText();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Override
    public FavoriteResult addFavorite(ItemStack stack) {
        IJeiRuntime runtime = getRuntime();
        if (runtime == null || !(runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay)) {
            return FavoriteResult.UNAVAILABLE;
        }
        Optional<? extends ITypedIngredient<?>> typed = FluidTokenItem.isToken(stack)
                ? runtime.getIngredientManager().createTypedIngredient(ForgeTypes.FLUID_STACK, FluidTokenItem.fluid(stack))
                : runtime.getIngredientManager().createTypedIngredient(VanillaTypes.ITEM_STACK, stack.copyWithCount(1));
        if (typed.isEmpty()) return FavoriteResult.UNAVAILABLE;
        var bookmark = IngredientBookmark.create(typed.get(), runtime.getIngredientManager());
        boolean added = ((BookmarkOverlayAccessor) overlay)
                .rsIntegration$getBookmarkList().add(bookmark);
        return added ? FavoriteResult.ADDED : FavoriteResult.EXISTS;
    }

    @Override
    public List<ItemStack> favoriteItems(int limit) {
        IJeiRuntime runtime = getRuntime();
        if (runtime == null || !(runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay)) {
            return List.of();
        }
        List<ItemStack> result = new ArrayList<>();
        for (var element : ((BookmarkOverlayAccessor) overlay)
                .rsIntegration$getBookmarkList().getElements()) {
            element.getTypedIngredient().getIngredient(VanillaTypes.ITEM_STACK)
                    .filter(stack -> !stack.isEmpty())
                    .ifPresent(stack -> RecipeBrowserBridge.appendUnique(result, List.of(stack), limit));
            if (result.size() >= limit) break;
        }
        return result;
    }
}
