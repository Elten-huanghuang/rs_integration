package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.mods.emi.EmiClientBridge;
import com.huanghuang.rsintegration.crafting.tree.RecipeBrowserSlowCallDiagnostics;
import com.huanghuang.rsintegration.mixin.jei.BookmarkOverlayAccessor;
import com.huanghuang.rsintegration.mods.jei.RSJeiPlugin;
import com.huanghuang.rsintegration.feature.villager.tradelock.client.VillagerTradeLockClient;
import com.huanghuang.rsintegration.util.Reflect;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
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
import java.util.function.Predicate;

/** Shared player-facing recipe-browser operations for JEI + EMI coexistence. */
public final class RecipeBrowserBridge {
    public enum FavoriteResult {
        ADDED,
        EXISTS,
        UNAVAILABLE
    }

    private RecipeBrowserBridge() {}

    public static FavoriteResult addFavorite(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return FavoriteResult.UNAVAILABLE;

        FavoriteResult emiResult = FavoriteResult.UNAVAILABLE;
        if (hasEmi()) {
            try {
                emiResult = EmiClientBridge.addFavorite(stack);
            } catch (LinkageError | RuntimeException exception) {
                RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to add favorite", exception);
            }
        }

        FavoriteResult jeiResult = addJeiFavorite(stack);
        FavoriteResult result = emiResult != FavoriteResult.UNAVAILABLE ? emiResult : jeiResult;
        if (result == FavoriteResult.ADDED) VillagerTradeLockClient.markDirty();
        return result;
    }

    public static List<ItemStack> favoriteItems(int limit) {
        if (limit <= 0) return List.of();
        List<ItemStack> result = new ArrayList<>();
        if (hasEmi()) {
            try {
                appendUnique(result, EmiClientBridge.favoriteItems(limit), limit);
            } catch (LinkageError | RuntimeException exception) {
                RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to read favorites", exception);
            }
        }
        appendUnique(result, jeiFavoriteItems(limit), limit);
        return List.copyOf(result);
    }

    public static boolean hasSearchFocus() {
        if (hasEmi()) {
            try {
                if (EmiClientBridge.hasSearchFocus()) return true;
            } catch (LinkageError | RuntimeException exception) {
                RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to read search focus", exception);
            }
        }
        var runtime = RSJeiPlugin.getRuntime();
        return runtime != null && runtime.getIngredientListOverlay().hasKeyboardFocus();
    }

    /** JEI 的公开 GUI 接口不暴露当前检索目标；仅在按钮点击时读取现有查找状态。 */
    public static Optional<ItemStack> focusedJeiOutput(Predicate<ItemStack> accepts) {
        var runtime = RSJeiPlugin.getRuntime();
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
        if (hasEmi()) {
            try {
                EmiClientBridge.setSearchText(value);
            } catch (LinkageError | RuntimeException exception) {
                RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to set search", exception);
            }
        }
        var runtime = RSJeiPlugin.getRuntime();
        if (runtime != null) runtime.getIngredientFilter().setFilterText(value);
    }

    @Nullable
    public static String getSearchText() {
        if (hasEmi()) {
            try {
                return EmiClientBridge.getSearchText();
            } catch (LinkageError | RuntimeException exception) {
                RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to read search", exception);
            }
        }
        var runtime = RSJeiPlugin.getRuntime();
        return runtime == null ? null : runtime.getIngredientFilter().getFilterText();
    }

    public static boolean showRecipesOrUses(ItemStack stack, boolean uses) {
        if (stack == null || stack.isEmpty() || !hasEmi()) return false;
        try {
            EmiClientBridge.showRecipesOrUses(stack, uses);
            return true;
        } catch (LinkageError | RuntimeException exception) {
            RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to open recipe view", exception);
            return false;
        }
    }

    public static Optional<ItemStack> hoveredEmiItem(int mouseX, int mouseY) {
        if (!hasEmi()) return Optional.empty();
        try {
            return Optional.ofNullable(EmiClientBridge.hoveredItem(mouseX, mouseY))
                    .filter(stack -> !stack.isEmpty());
        } catch (LinkageError | RuntimeException exception) {
            return Optional.empty();
        }
    }

    public static boolean drawEmiRecipeCategoryIcon(GuiGraphics graphics,
                                                    ResourceLocation recipeId,
                                                    int x, int y, int size) {
        if (graphics == null || recipeId == null || size <= 0 || !hasEmi()) return false;
        long started = RecipeBrowserSlowCallDiagnostics.begin();
        try {
            return EmiClientBridge.drawRecipeCategoryIcon(graphics, recipeId, x, y, size);
        } catch (LinkageError | RuntimeException exception) {
            RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to draw recipe category icon", exception);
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
        if (graphics == null || recipeId == null || !hasEmi()) return false;
        long started = RecipeBrowserSlowCallDiagnostics.begin();
        try {
            return EmiClientBridge.renderRecipePreview(graphics, recipeId, anchorX, anchorY,
                    screenWidth, screenHeight, mouseX, mouseY);
        } catch (LinkageError | RuntimeException exception) {
            RSIntegrationMod.LOGGER.debug("[RSI-EMI] Failed to render recipe preview", exception);
            return false;
        } finally {
            RecipeBrowserSlowCallDiagnostics.finish("EMI", "tooltip_draw",
                    recipeId, "EmiClientBridge.renderRecipePreview", started);
        }
    }

    private static boolean hasEmi() {
        return ModList.get().isLoaded("emi");
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static FavoriteResult addJeiFavorite(ItemStack stack) {
        var runtime = RSJeiPlugin.getRuntime();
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
        var runtime = RSJeiPlugin.getRuntime();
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
