package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.mixin.jei.accessor.BookmarkOverlayAccessor;
import com.huanghuang.rsintegration.util.Reflect;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.gui.bookmarks.IngredientBookmark;
import mezz.jei.gui.overlay.bookmarks.BookmarkOverlay;
import mezz.jei.gui.recipes.lookups.ILookupState;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Shared player-facing recipe-browser operations for JEI + EMI coexistence. */
public final class RecipeBrowserBridge {
    public enum FavoriteResult {
        ADDED,
        EXISTS,
        UNAVAILABLE
    }

    /** Optional EMI runtime adapter registered by {@code EmiClientBridge}. */
    public interface EmiProvider {
        FavoriteResult addFavorite(ItemStack stack);
        List<ItemStack> favoriteItems(int limit);
        boolean hasSearchFocus();
        void setSearchText(String value);
        @Nullable String getSearchText();
        void showRecipesOrUses(ItemStack stack, boolean uses);
        @Nullable ItemStack hoveredItem(int mouseX, int mouseY);
        boolean drawRecipeCategoryIcon(GuiGraphics graphics, ResourceLocation recipeId, int x, int y, int size);
        boolean renderRecipePreview(GuiGraphics graphics, ResourceLocation recipeId,
                                    int anchorX, int anchorY, int screenWidth, int screenHeight,
                                    int mouseX, int mouseY);
    }

    private static volatile Supplier<IJeiRuntime> jeiRuntimeSupplier = () -> null;
    private static volatile EmiProvider emiProvider;
    private static final List<Runnable> FAVORITE_ADDED_LISTENERS = new CopyOnWriteArrayList<>();

    private RecipeBrowserBridge() {}

    @Nullable
    public static IJeiRuntime getJeiRuntime() {
        return jeiRuntimeSupplier.get();
    }

    public static void registerJeiRuntimeSupplier(Supplier<IJeiRuntime> supplier) {
        if (supplier != null) jeiRuntimeSupplier = supplier;
    }

    public static void registerEmiProvider(EmiProvider provider) {
        emiProvider = provider;
    }

    public static void addFavoriteAddedListener(Runnable listener) {
        if (listener != null && !FAVORITE_ADDED_LISTENERS.contains(listener)) {
            FAVORITE_ADDED_LISTENERS.add(listener);
        }
    }

    @Nullable
    public static IJeiRuntime jeiRuntime() {
        return jeiRuntimeSupplier.get();
    }

    public static FavoriteResult addFavorite(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return FavoriteResult.UNAVAILABLE;

        FavoriteResult emiResult = FavoriteResult.UNAVAILABLE;
        EmiProvider emi = emiProvider();
        if (emi != null) {
            try {
                emiResult = emi.addFavorite(stack);
            } catch (LinkageError | RuntimeException exception) {
                RsiCore.LOGGER.debug("[RSI-EMI] Failed to add favorite", exception);
            }
        }

        FavoriteResult jeiResult = addJeiFavorite(stack);
        FavoriteResult result = emiResult != FavoriteResult.UNAVAILABLE ? emiResult : jeiResult;
        if (result == FavoriteResult.ADDED) {
            for (Runnable listener : FAVORITE_ADDED_LISTENERS) listener.run();
        }
        return result;
    }

    public static List<ItemStack> favoriteItems(int limit) {
        if (limit <= 0) return List.of();
        List<ItemStack> result = new ArrayList<>();
        EmiProvider emi = emiProvider();
        if (emi != null) {
            try {
                appendUnique(result, emi.favoriteItems(limit), limit);
            } catch (LinkageError | RuntimeException exception) {
                RsiCore.LOGGER.debug("[RSI-EMI] Failed to read favorites", exception);
            }
        }
        appendUnique(result, jeiFavoriteItems(limit), limit);
        return List.copyOf(result);
    }

    public static boolean hasSearchFocus() {
        EmiProvider emi = emiProvider();
        if (emi != null) {
            try {
                if (emi.hasSearchFocus()) return true;
            } catch (LinkageError | RuntimeException exception) {
                RsiCore.LOGGER.debug("[RSI-EMI] Failed to read search focus", exception);
            }
        }
        var runtime = jeiRuntime();
        return runtime != null && runtime.getIngredientListOverlay().hasKeyboardFocus();
    }

    /** JEI 的公开 GUI 接口不暴露当前检索目标；仅在按钮点击时读取现有查找状态。 */
    public static Optional<ItemStack> focusedJeiOutput(Predicate<ItemStack> accepts) {
        var runtime = jeiRuntime();
        if (runtime == null) return Optional.empty();
        return Reflect.getField(runtime.getRecipesGui(), "logic")
                .flatMap(logic -> Reflect.getField(logic, "state"))
                .filter(ILookupState.class::isInstance).map(ILookupState.class::cast)
                .flatMap(state -> state.getFocuses().getItemStackFocuses(RecipeIngredientRole.OUTPUT)
                        .map(focus -> focus.getTypedValue().getIngredient())
                        .filter(stack -> !stack.isEmpty() && accepts.test(stack))
                        .findFirst()).map(stack -> stack.copyWithCount(1));
    }

    public static void setSearchText(String text) {
        String value = text == null ? "" : text;
        EmiProvider emi = emiProvider();
        if (emi != null) {
            try {
                emi.setSearchText(value);
            } catch (LinkageError | RuntimeException exception) {
                RsiCore.LOGGER.debug("[RSI-EMI] Failed to set search", exception);
            }
        }
        var runtime = jeiRuntime();
        if (runtime != null) runtime.getIngredientFilter().setFilterText(value);
    }

    @Nullable
    public static String getSearchText() {
        EmiProvider emi = emiProvider();
        if (emi != null) {
            try {
                return emi.getSearchText();
            } catch (LinkageError | RuntimeException exception) {
                RsiCore.LOGGER.debug("[RSI-EMI] Failed to read search", exception);
            }
        }
        var runtime = jeiRuntime();
        return runtime == null ? null : runtime.getIngredientFilter().getFilterText();
    }

    public static boolean showRecipesOrUses(ItemStack stack, boolean uses) {
        EmiProvider emi = emiProvider();
        if (stack == null || stack.isEmpty() || emi == null) return false;
        try {
            emi.showRecipesOrUses(stack, uses);
            return true;
        } catch (LinkageError | RuntimeException exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Failed to open recipe view", exception);
            return false;
        }
    }

    public static Optional<ItemStack> hoveredEmiItem(int mouseX, int mouseY) {
        EmiProvider emi = emiProvider();
        if (emi == null) return Optional.empty();
        try {
            return Optional.ofNullable(emi.hoveredItem(mouseX, mouseY))
                    .filter(stack -> !stack.isEmpty());
        } catch (LinkageError | RuntimeException exception) {
            return Optional.empty();
        }
    }

    public static boolean drawEmiRecipeCategoryIcon(GuiGraphics graphics,
                                                    ResourceLocation recipeId,
                                                    int x, int y, int size) {
        EmiProvider emi = emiProvider();
        if (graphics == null || recipeId == null || size <= 0 || emi == null) return false;
        long started = RecipeBrowserSlowCallDiagnostics.begin();
        try {
            return emi.drawRecipeCategoryIcon(graphics, recipeId, x, y, size);
        } catch (LinkageError | RuntimeException exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Failed to draw recipe category icon", exception);
            return false;
        } finally {
            RecipeBrowserSlowCallDiagnostics.finish("EMI", "category_icon_lookup",
                    recipeId, "EmiClientBridge.drawRecipeCategoryIcon", started);
        }
    }

    public static boolean renderEmiRecipePreview(GuiGraphics graphics, ResourceLocation recipeId,
                                                 int anchorX, int anchorY,
                                                 int screenWidth, int screenHeight,
                                                 int mouseX, int mouseY) {
        EmiProvider emi = emiProvider();
        if (graphics == null || recipeId == null || emi == null) return false;
        long started = RecipeBrowserSlowCallDiagnostics.begin();
        try {
            return emi.renderRecipePreview(graphics, recipeId, anchorX, anchorY,
                    screenWidth, screenHeight, mouseX, mouseY);
        } catch (LinkageError | RuntimeException exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Failed to render recipe preview", exception);
            return false;
        } finally {
            RecipeBrowserSlowCallDiagnostics.finish("EMI", "tooltip_draw",
                    recipeId, "EmiClientBridge.renderRecipePreview", started);
        }
    }

    @Nullable
    private static EmiProvider emiProvider() {
        return ModList.get().isLoaded("emi") ? emiProvider : null;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static FavoriteResult addJeiFavorite(ItemStack stack) {
        var runtime = jeiRuntime();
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

    private static List<ItemStack> jeiFavoriteItems(int limit) {
        var runtime = jeiRuntime();
        if (runtime == null || !(runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay)) {
            return List.of();
        }
        List<ItemStack> result = new ArrayList<>();
        for (var element : ((BookmarkOverlayAccessor) overlay)
                .rsIntegration$getBookmarkList().getElements()) {
            element.getTypedIngredient().getIngredient(VanillaTypes.ITEM_STACK)
                    .filter(stack -> !stack.isEmpty())
                    .ifPresent(stack -> appendUnique(result, List.of(stack), limit));
            if (result.size() >= limit) break;
        }
        return result;
    }

    private static void appendUnique(List<ItemStack> target, List<ItemStack> source, int limit) {
        for (ItemStack stack : source) {
            if (stack == null || stack.isEmpty()) continue;
            boolean duplicate = target.stream().anyMatch(existing ->
                    ItemStack.isSameItemSameTags(existing, stack));
            if (!duplicate) target.add(stack.copyWithCount(1));
            if (target.size() >= limit) return;
        }
    }
}
