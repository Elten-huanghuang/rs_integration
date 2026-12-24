package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.client.ui.UIRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import net.minecraftforge.fluids.FluidStack;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.recipe.EmiRecipeManager;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.Widget;
import dev.emi.emi.api.widget.WidgetHolder;
import dev.emi.emi.config.SidebarType;
import dev.emi.emi.runtime.EmiFavorite;
import dev.emi.emi.runtime.EmiFavorites;
import dev.emi.emi.screen.EmiScreenManager;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Isolates optional EMI runtime references from the shared client code. */
public final class EmiClientBridge {
    private static EmiRecipeManager indexedRecipeManager;
    private static List<EmiRecipe> indexedRecipes;
    private static int cursor;
    private static boolean needAliases;
    private static final Map<ResourceLocation, EmiRecipe> aliases = new HashMap<>();
    private static final Map<ResourceLocation, RecipePreviewWidgets> previewWidgets = new HashMap<>();

    static {
        registerProvider();
    }

    public static void registerProvider() {
        RecipeBrowserBridge.registerEmiProvider(new RecipeBrowserBridge.EmiProvider() {
            @Override public RecipeBrowserBridge.FavoriteResult addFavorite(ItemStack stack) { return EmiClientBridge.addFavorite(stack); }
            @Override public List<ItemStack> favoriteItems(int limit) { return EmiClientBridge.favoriteItems(limit); }
            @Override public boolean hasSearchFocus() { return EmiClientBridge.hasSearchFocus(); }
            @Override public void setSearchText(String value) { EmiClientBridge.setSearchText(value); }
            @Override public String getSearchText() { return EmiClientBridge.getSearchText(); }
            @Override public void showRecipesOrUses(ItemStack stack, boolean uses) { EmiClientBridge.showRecipesOrUses(stack, uses); }
            @Override public ItemStack hoveredItem(int mouseX, int mouseY) { return EmiClientBridge.hoveredItem(mouseX, mouseY); }
            @Override public boolean drawRecipeCategoryIcon(GuiGraphics graphics, ResourceLocation recipeId, int x, int y, int size) {
                return EmiClientBridge.drawRecipeCategoryIcon(graphics, recipeId, x, y, size);
            }
            @Override public boolean renderRecipePreview(GuiGraphics graphics, ResourceLocation recipeId,
                                                         int anchorX, int anchorY, int screenWidth, int screenHeight,
                                                         int mouseX, int mouseY) {
                return EmiClientBridge.renderRecipePreview(graphics, recipeId, anchorX, anchorY,
                        screenWidth, screenHeight, mouseX, mouseY);
            }
        });
    }

    private EmiClientBridge() {}

    public static RecipeBrowserBridge.FavoriteResult addFavorite(ItemStack stack) {
        EmiStack ingredient = browserIngredient(stack);
        for (EmiFavorite favorite : EmiFavorites.favorites) {
            if (favorite.strictEquals(ingredient)) {
                return RecipeBrowserBridge.FavoriteResult.EXISTS;
            }
        }
        EmiFavorites.addFavorite(ingredient);
        EmiScreenManager.repopulatePanels(SidebarType.FAVORITES);
        return RecipeBrowserBridge.FavoriteResult.ADDED;
    }

    public static List<ItemStack> favoriteItems(int limit) {
        List<ItemStack> result = new ArrayList<>();
        for (EmiFavorite favorite : List.copyOf(EmiFavorites.favorites)) {
            for (EmiStack stack : favorite.getEmiStacks()) {
                ItemStack item = stack.getItemStack();
                if (!item.isEmpty()) result.add(item.copyWithCount(1));
                if (result.size() >= limit) return result;
            }
        }
        return result;
    }

    public static void setSearchText(String text) {
        EmiApi.setSearchText(text);
    }

    public static String getSearchText() {
        return EmiApi.getSearchText();
    }

    public static boolean hasSearchFocus() {
        return EmiApi.isSearchFocused();
    }

    public static void showRecipesOrUses(ItemStack stack, boolean uses) {
        EmiStack ingredient = browserIngredient(stack);
        if (uses) EmiApi.displayUses(ingredient); else EmiApi.displayRecipes(ingredient);
    }

    static EmiStack browserIngredient(ItemStack stack) {
        if (!FluidTokenItem.isToken(stack)) return EmiStack.of(stack.copyWithCount(1));
        FluidStack fluid = FluidTokenItem.fluid(stack);
        return fluid.isEmpty() ? EmiStack.EMPTY : EmiStack.of(fluid.getFluid(), fluid.getTag(), fluid.getAmount());
    }

    @Nullable
    public static ItemStack hoveredItem(int mouseX, int mouseY) {
        var interaction = EmiApi.getHoveredStack(mouseX, mouseY, true);
        if (interaction == null || interaction.isEmpty()) return null;
        List<EmiStack> stacks = interaction.getStack().getEmiStacks();
        if (stacks.isEmpty()) return null;
        ItemStack item = stacks.get(0).getItemStack();
        return item.isEmpty() ? null : item.copyWithCount(1);
    }

    public static boolean drawRecipeCategoryIcon(GuiGraphics graphics, ResourceLocation recipeId,
                                                 int x, int y, int size) {
        EmiRecipe recipe = findRecipe(recipeId);
        EmiRecipeCategory category = recipe == null ? null : recipe.getCategory();
        if (category == null) return false;

        graphics.pose().pushPose();
        try {
            graphics.pose().translate(x, y, 0);
            float scale = size / 16.0f;
            graphics.pose().scale(scale, scale, 1.0f);
            category.render(graphics, 0, 0, 0);
            return true;
        } finally {
            graphics.pose().popPose();
        }
    }

    public static boolean renderRecipePreview(GuiGraphics graphics, ResourceLocation recipeId,
                                              int anchorX, int anchorY,
                                              int screenWidth, int screenHeight,
                                              int mouseX, int mouseY) {
        EmiRecipe recipe = findRecipe(recipeId);
        if (recipe == null) return false;
        RecipePreviewWidgets preview = previewWidgets.computeIfAbsent(recipeId,
                ignored -> createPreviewWidgets(recipe));
        if (preview == RecipePreviewWidgets.EMPTY) return false;

        int padding = 6;
        int panelWidth = preview.width() + padding * 2;
        int panelHeight = preview.height() + padding * 2;
        int panelX = anchorX + 12;
        int panelY = anchorY + 4;
        if (panelX + panelWidth > screenWidth) panelX = anchorX - panelWidth - 12;
        if (panelY + panelHeight > screenHeight) panelY = anchorY - panelHeight - 4;
        panelX = Math.max(2, Math.min(panelX, screenWidth - panelWidth - 2));
        panelY = Math.max(2, Math.min(panelY, screenHeight - panelHeight - 2));

        graphics.pose().pushPose();
        try {
            graphics.pose().translate(0, 0, 390);
            UIRenderer.rounded(graphics, panelX - 1, panelY - 1,
                    panelWidth + 2, panelHeight + 2, 3f, 0xFF44AA66);
            UIRenderer.rounded(graphics, panelX, panelY,
                    panelWidth, panelHeight, 2f, 0xF0151515);
            graphics.pose().translate(panelX + padding, panelY + padding, 10);
            int localMouseX = mouseX - panelX - padding;
            int localMouseY = mouseY - panelY - padding;
            for (Widget widget : preview.widgets()) {
                widget.render(graphics, localMouseX, localMouseY, 0);
            }
            return true;
        } finally {
            RenderSystem.enableDepthTest();
            RenderSystem.setShaderColor(1, 1, 1, 1);
            graphics.pose().popPose();
        }
    }

    @Nullable
    private static EmiRecipe findRecipe(ResourceLocation recipeId) {
        EmiRecipeManager manager = EmiApi.getRecipeManager();
        if (manager == null || recipeId == null) return null;
        List<EmiRecipe> recipes = manager.getRecipes();
        if (manager != indexedRecipeManager || recipes != indexedRecipes) {
            clearSession();
            indexedRecipeManager = manager;
            indexedRecipes = recipes;
        }
        // 两版 EMI 均已按 ID 建表。只有别名缺失时才按刻补建原版 ID 映射。
        EmiRecipe direct = manager.getRecipe(recipeId);
        if (direct != null && !isJemiRecipe(direct)) return direct;
        needAliases = true;
        return aliases.getOrDefault(recipeId, direct);
    }

    public static void clearSession() {
        indexedRecipeManager = null;
        indexedRecipes = null;
        cursor = 0;
        needAliases = false;
        aliases.clear();
        previewWidgets.clear();
    }

    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || indexedRecipeManager == null) return;
        if (indexedRecipeManager != EmiApi.getRecipeManager() || indexedRecipes != indexedRecipeManager.getRecipes()) {
            clearSession();
            return;
        }
        if (!needAliases || cursor >= indexedRecipes.size()) return;
        long start = System.nanoTime();
        for (int n = 0; n < 512 && cursor < indexedRecipes.size(); n++) {
            EmiRecipe recipe = indexedRecipes.get(cursor++);
            var backing = EmiCraftButtonResolver.safeBackingRecipe(recipe);
            if (backing != null && backing.getId() != null && !backing.getId().equals(recipe.getId())) {
                var id = backing.getId();
                EmiRecipe existing = aliases.get(id);
                if (existing == null || (isJemiRecipe(existing) && !isJemiRecipe(recipe))) {
                    aliases.put(id, recipe);
                    previewWidgets.remove(id);
                }
            }
            if (System.nanoTime() - start >= 500_000L) break;
        }
    }

    private static RecipePreviewWidgets createPreviewWidgets(EmiRecipe recipe) {
        int width = recipe.getDisplayWidth();
        int height = recipe.getDisplayHeight();
        if (width <= 0 || height <= 0) return RecipePreviewWidgets.EMPTY;
        PreviewWidgetHolder holder = new PreviewWidgetHolder(width, height);
        try {
            recipe.addWidgets(holder);
        } catch (RuntimeException exception) {
            return RecipePreviewWidgets.EMPTY;
        }
        if (holder.widgets.isEmpty()) return RecipePreviewWidgets.EMPTY;
        return new RecipePreviewWidgets(width, height, List.copyOf(holder.widgets));
    }

    private static boolean isJemiRecipe(EmiRecipe recipe) {
        return recipe.getClass().getName().startsWith("dev.emi.emi.jemi.");
    }

    private static final class PreviewWidgetHolder implements WidgetHolder {
        private final int width;
        private final int height;
        private final List<Widget> widgets = new ArrayList<>();

        private PreviewWidgetHolder(int width, int height) {
            this.width = width;
            this.height = height;
        }

        @Override
        public int getWidth() {
            return width;
        }

        @Override
        public int getHeight() {
            return height;
        }

        @Override
        public <T extends Widget> T add(T widget) {
            widgets.add(widget);
            return widget;
        }
    }

    private record RecipePreviewWidgets(int width, int height, List<Widget> widgets) {
        private static final RecipePreviewWidgets EMPTY = new RecipePreviewWidgets(0, 0, List.of());
    }
}
