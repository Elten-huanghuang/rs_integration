package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.ModIds;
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

    /** 由 JEI 插件注册，公共入口不持有 JEI 的方法签名。 */
    public interface JeiProvider {
        @Nullable Object getRuntime();
        @Nullable String hoveredDisplayName();
        @Nullable ItemStack hoveredListItem();
        boolean hasSearchFocus();
        Optional<ItemStack> focusedOutput(Predicate<ItemStack> accepts);
        void setSearchText(String value);
        @Nullable String getSearchText();
        boolean showRecipesOrUses(ItemStack stack, boolean uses);
        FavoriteResult addFavorite(ItemStack stack);
        List<ItemStack> favoriteItems(int limit);
    }

    private static volatile JeiProvider jeiProvider;
    private static volatile EmiProvider emiProvider;
    private static final List<Runnable> FAVORITE_ADDED_LISTENERS = new CopyOnWriteArrayList<>();

    private RecipeBrowserBridge() {}

    @Nullable
    public static Object getJeiRuntime() {
        return jeiProvider == null ? null : jeiProvider.getRuntime();
    }

    public static void registerJeiProvider(JeiProvider provider) {
        jeiProvider = provider;
    }

    public static boolean hasBrowser() {
        return emiProvider() != null || getJeiRuntime() != null;
    }

    public static void registerEmiProvider(EmiProvider provider) {
        emiProvider = provider;
    }

    public static void addFavoriteAddedListener(Runnable listener) {
        if (listener != null && !FAVORITE_ADDED_LISTENERS.contains(listener)) {
            FAVORITE_ADDED_LISTENERS.add(listener);
        }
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

    @Nullable
    public static String hoveredJeiDisplayName() {
        return isJeiLoaded() ? jeiProvider.hoveredDisplayName() : null;
    }

    @Nullable
    public static ItemStack hoveredJeiListItem() {
        return isJeiLoaded() ? jeiProvider.hoveredListItem() : null;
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
        if (!isJeiLoaded()) return false;
        return jeiProvider.hasSearchFocus();
    }

    /** JEI 的公开 GUI 接口不暴露当前检索目标；仅在按钮点击时读取现有查找状态。 */
    public static Optional<ItemStack> focusedJeiOutput(Predicate<ItemStack> accepts) {
        if (!isJeiLoaded()) return Optional.empty();
        return jeiProvider.focusedOutput(accepts);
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
        if (isJeiLoaded()) jeiProvider.setSearchText(value);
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
        return isJeiLoaded() ? jeiProvider.getSearchText() : null;
    }

    public static boolean showRecipesOrUses(ItemStack stack, boolean uses) {
        EmiProvider emi = emiProvider();
        if (stack == null || stack.isEmpty()) return false;
        if (emi != null) {
            try {
                emi.showRecipesOrUses(stack, uses);
                return true;
            } catch (LinkageError | RuntimeException exception) {
                RsiCore.LOGGER.debug("[RSI-EMI] Failed to open recipe view", exception);
            }
        }
        return isJeiLoaded() && jeiProvider.showRecipesOrUses(stack, uses);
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
        ModList mods = ModList.get();
        return mods != null && mods.isLoaded(ModIds.EMI) ? emiProvider : null;
    }

    private static boolean isJeiLoaded() {
        ModList mods = ModList.get();
        return jeiProvider != null && mods != null && mods.isLoaded(ModIds.JEI);
    }

    private static FavoriteResult addJeiFavorite(ItemStack stack) {
        return isJeiLoaded() ? jeiProvider.addFavorite(stack) : FavoriteResult.UNAVAILABLE;
    }

    private static List<ItemStack> jeiFavoriteItems(int limit) {
        return isJeiLoaded() ? jeiProvider.favoriteItems(limit) : List.of();
    }

    static void appendUnique(List<ItemStack> target, List<ItemStack> source, int limit) {
        for (ItemStack stack : source) {
            if (stack == null || stack.isEmpty()) continue;
            boolean duplicate = target.stream().anyMatch(existing ->
                    ItemStack.isSameItemSameTags(existing, stack));
            if (!duplicate) target.add(stack.copyWithCount(1));
            if (target.size() >= limit) return;
        }
    }
}
