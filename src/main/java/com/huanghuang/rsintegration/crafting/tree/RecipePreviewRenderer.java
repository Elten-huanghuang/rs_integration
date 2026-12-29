package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.client.recipe.FluidContainerClientCatalog;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserSlowCallDiagnostics;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.viewer.LongTravailCrownRecipes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** JEI/EMI recipe preview & workstation/candidate cache for plan tree nodes and candidate cards. */
public final class RecipePreviewRenderer {
    public record CandidateDetails(String name, String searchText, int outputCount) {
        public CandidateDetails { outputCount = Math.max(1, outputCount); }
        public CandidateDetails(String name, String searchText) { this(name, searchText, 1); }
    }

    public record PreviewBounds(int width, int height) {}

    private static final ResourceLocation GOETY_DARK_ALTAR = new ResourceLocation("goety", "dark_altar");
    private static final ResourceLocation APOTHEOSIS_GEM_TABLE = new ResourceLocation("apotheosis", "gem_cutting_table");
    private static final ResourceLocation FFB_MARKET = new ResourceLocation("farmingforblockheads", "market");

    private final Map<ResourceLocation, Optional<IRecipeLayoutDrawable<?>>> cache = new HashMap<>();
    private final Map<ResourceLocation, Optional<IDrawable>> iconCache = new HashMap<>();
    private final Map<ResourceLocation, Optional<Component>> titleCache = new HashMap<>();
    private final Map<ResourceLocation, ItemStack> workstationCache = new HashMap<>();
    private final Map<ResourceLocation, CandidateDetails> candidateCache = new HashMap<>();
    private final List<Map<ResourceLocation, ?>> allCaches = List.of(cache, iconCache, titleCache, workstationCache, candidateCache);
    private final Minecraft mc = Minecraft.getInstance();

    @Nullable private IJeiRuntime cachedJeiRuntime;
    @Nullable private List<FluidContainerRecipe> cachedFluidCatalog;

    public RecipePreviewRenderer() {}

    @Nullable private static IJeiRuntime resolveJeiRuntime() {
        return RecipePreviewHooks.getJeiRuntime() instanceof IJeiRuntime jei ? jei : null;
    }

    public void clear() {
        for (var m : allCaches) m.clear();
        cachedJeiRuntime = resolveJeiRuntime();
    }

    @Nullable private IJeiRuntime currentJeiRuntime() {
        IJeiRuntime cur = resolveJeiRuntime();
        if (cur != cachedJeiRuntime) { for (var m : allCaches) m.clear(); cachedJeiRuntime = cur; }
        return cur;
    }

    private void refreshFluidRecipeCache(ResourceLocation id) {
        if (!isFluidContainerRecipe(id) || mc.level == null) return;
        var ready = FluidContainerClientCatalog.requestRecipes(mc.level);
        if (ready == cachedFluidCatalog) return;
        cachedFluidCatalog = ready;
        for (var m : allCaches) m.keySet().removeIf(RecipePreviewRenderer::isFluidContainerRecipe);
    }

    public boolean renderRecipeTooltip(GuiGraphics gfx, Font font, ResourceLocation recipeId,
                                       int anchorX, int anchorY, int screenW, int screenH, int mouseX, int mouseY) {
        if (RecipeBrowserBridge.renderEmiRecipePreview(gfx, recipeId, anchorX, anchorY, screenW, screenH, mouseX, mouseY)) return true;
        Optional<IRecipeLayoutDrawable<?>> opt = getDrawable(recipeId);
        if (opt.isPresent()) {
            long t0 = RecipeBrowserSlowCallDiagnostics.begin();
            try { renderJeiTooltip(gfx, opt.get(), anchorX, anchorY, screenW, screenH, mouseX, mouseY); }
            finally { RecipeBrowserSlowCallDiagnostics.finish("JEI", "tooltip_draw", recipeId, opt.get().getClass().getName(), t0); }
            return true;
        }
        Recipe<?> recipe = resolveRecipe(recipeId);
        if (recipe == null) return false;
        renderManualTooltip(gfx, font, recipe, anchorX, anchorY, screenW, screenH);
        return true;
    }

    // ── Layer 1: JEI Drawable ───────────────────────────────────

    private Optional<IRecipeLayoutDrawable<?>> getDrawable(ResourceLocation recipeId) {
        if (currentJeiRuntime() == null || mc.level == null) return Optional.empty();
        refreshFluidRecipeCache(recipeId);
        return cache.computeIfAbsent(recipeId, this::createDrawable);
    }

    private Optional<IRecipeLayoutDrawable<?>> createDrawable(ResourceLocation recipeId) {
        IJeiRuntime jei = resolveJeiRuntime();
        Recipe<?> vanilla = jei == null || mc.level == null ? null : resolveRecipe(recipeId);
        if (vanilla == null) return Optional.empty();
        long t0 = RecipeBrowserSlowCallDiagnostics.begin();
        try { return findHandlingCategory(jei, vanilla).flatMap(cat -> createDrawableForCategory(jei, cat, vanilla)); }
        catch (Exception e) { return Optional.empty(); }
        finally { RecipeBrowserSlowCallDiagnostics.finish("JEI", "layout_create", recipeId, vanilla.getClass().getName(), t0); }
    }

    private Optional<IRecipeCategory<?>> findHandlingCategory(IJeiRuntime jei, Recipe<?> vanilla) {
        ItemStack output = vanilla.getResultItem(mc.level.registryAccess());
        if (!output.isEmpty()) {
            try {
                IFocus<?> focus = jei.getJeiHelpers().getFocusFactory()
                        .createFocus(RecipeIngredientRole.OUTPUT, VanillaTypes.ITEM_STACK, output);
                Optional<IRecipeCategory<?>> byOut = jei.getRecipeManager().createRecipeCategoryLookup()
                        .limitFocus(List.of(focus)).includeHidden().get()
                        .filter(cat -> categoryHandles(cat, vanilla)).findFirst();
                if (byOut.isPresent()) return byOut;
            } catch (Exception ignored) {}
        }
        return jei.getRecipeManager().createRecipeCategoryLookup().includeHidden().get()
                .filter(cat -> categoryHandles(cat, vanilla)).findFirst();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean categoryHandles(IRecipeCategory<?> cat, Recipe<?> vanilla) {
        try {
            Class<?> cls = cat.getRecipeType().getRecipeClass();
            return cls.isInstance(vanilla) && ((IRecipeCategory) cat).isHandled(vanilla);
        } catch (Exception e) { return false; }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Optional<IRecipeLayoutDrawable<?>> createDrawableForCategory(IJeiRuntime jei, IRecipeCategory cat, Recipe<?> vanilla) {
        try {
            Class<?> cls = cat.getRecipeType().getRecipeClass();
            if (!cls.isInstance(vanilla) || !cat.isHandled(vanilla)) return Optional.empty();
            return jei.getRecipeManager().createRecipeLayoutDrawable(cat, cls.cast(vanilla),
                    jei.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).map(d -> d);
        } catch (Exception e) { return Optional.empty(); }
    }

    private static int[] placePopup(int anchorX, int anchorY, int panelW, int panelH, int screenW, int screenH) {
        int px = anchorX + 12, py = anchorY + 4;
        if (px + panelW > screenW) px = anchorX - panelW - 12;
        if (py + panelH > screenH) py = anchorY - panelH - 4;
        return new int[]{ Math.max(2, Math.min(px, screenW - panelW - 2)), Math.max(2, Math.min(py, screenH - panelH - 2)) };
    }

    private static void drawPopupFrame(GuiGraphics gfx, int px, int py, int panelW, int panelH) {
        PlanUiDraw.dropShadow(gfx, px, py, panelW, panelH, 3);
        PlanUiDraw.framed(gfx, px - 1, py - 1, panelW + 2, panelH + 2, 0, Color.PANEL.value(), Color.ACCENT.value());
    }

    private void renderJeiTooltip(GuiGraphics gfx, IRecipeLayoutDrawable<?> drawable,
                                  int anchorX, int anchorY, int screenW, int screenH, int mouseX, int mouseY) {
        int pad = 6, panelW = drawable.getRect().getWidth() + pad * 2, panelH = drawable.getRect().getHeight() + pad * 2;
        int[] pos = placePopup(anchorX, anchorY, panelW, panelH, screenW, screenH);
        gfx.flush(); gfx.pose().pushPose(); gfx.pose().translate(0, 0, 890);
        drawPopupFrame(gfx, pos[0], pos[1], panelW, panelH);
        gfx.flush(); gfx.pose().popPose();

        drawable.setPosition(pos[0] + pad, pos[1] + pad);
        gfx.pose().pushPose(); gfx.pose().translate(0, 0, 900);
        drawable.drawRecipe(gfx, mouseX, mouseY);
        drawable.drawOverlays(gfx, mouseX, mouseY);
        gfx.flush(); gfx.pose().popPose();
    }

    // ── Layer 2: Manual Grid Fallback ───────────────────────────

    private void renderManualTooltip(GuiGraphics gfx, Font font, Recipe<?> recipe,
                                     int anchorX, int anchorY, int screenW, int screenH) {
        List<Ingredient> inputs = recipe.getIngredients();
        ItemStack output = recipe.getResultItem(mc.level.registryAccess());
        if (inputs.isEmpty() && output.isEmpty()) return;

        int cell = 24, cols = Math.min(inputs.size(), 4), rows = inputs.isEmpty() ? 1 : (inputs.size() + cols - 1) / cols;
        int gridW = cols * cell, arrowW = 24, pad = 6, titleH = font.lineHeight + 4;
        int panelW = gridW + (inputs.isEmpty() ? 0 : arrowW) + cell + pad * 2, panelH = titleH + rows * cell + pad * 2;
        int[] pos = placePopup(anchorX, anchorY, panelW, panelH, screenW, screenH);
        int px = pos[0], py = pos[1];

        gfx.flush(); gfx.pose().pushPose(); gfx.pose().translate(0, 0, 890);
        drawPopupFrame(gfx, px, py, panelW, panelH);
        gfx.drawString(font, font.plainSubstrByWidth(recipe.getId().getPath(), panelW - pad * 2), px + pad + 2, py + pad, Color.MUTED.value(), false);

        int gridTop = py + pad + titleH;
        for (int i = 0; i < inputs.size(); i++) {
            int cx = px + pad + (i % cols) * cell + 4, cy = gridTop + (i / cols) * cell + 4;
            PlanUiDraw.slot(gfx, cx - 2, cy - 2, 20, 20);
            ItemStack[] items = inputs.get(i).getItems();
            if (items.length > 0) FluidTokenRenderer.render(gfx, items[0], cx, cy);
        }
        int arrowX = px + pad + gridW, arrowY = gridTop + (rows * cell) / 2 - 4;
        if (!inputs.isEmpty()) {
            gfx.fill(arrowX, arrowY, arrowX + arrowW - 4, arrowY + 2, Color.ACCENT.value());
            gfx.fill(arrowX + arrowW - 8, arrowY - 2, arrowX + arrowW - 4, arrowY + 4, Color.ACCENT.value());
        }
        int outX = inputs.isEmpty() ? px + pad : arrowX + arrowW, outY = gridTop + (rows * cell - cell) / 2;
        if (!output.isEmpty()) {
            PlanUiDraw.slot(gfx, outX + 2, outY + 2, 20, 20, Color.ACCENT.value());
            FluidTokenRenderer.render(gfx, output, outX + 4, outY + 4);
            gfx.drawString(font, FluidTokenRenderer.quantity(output, output.getCount()), outX + cell + 2, outY + (cell - font.lineHeight) / 2, Color.TEXT.value(), false);
        }
        gfx.flush(); gfx.pose().popPose();
    }

    // ── Workstation & Category Icons / Titles ───────────────────

    public boolean drawCategoryIcon(GuiGraphics gfx, ResourceLocation recipeId, int x, int y, int size) {
        ItemStack workstation = workstationStack(recipeId);
        if (!workstation.isEmpty() && renderItemStackIcon(gfx, workstation, x, y, size)) return true;
        IDrawable icon = null;
        if (currentJeiRuntime() != null && mc.level != null) {
            refreshFluidRecipeCache(recipeId);
            icon = iconCache.computeIfAbsent(recipeId, this::lookupCategoryIcon).orElse(null);
        }
        if (icon == null) return RecipeBrowserBridge.drawEmiRecipeCategoryIcon(gfx, recipeId, x, y, size);
        try {
            int iw = icon.getWidth(), ih = icon.getHeight();
            if (iw <= 0 || ih <= 0) return false;
            gfx.pose().pushPose();
            gfx.pose().translate(x, y, 0);
            float s = Math.min(size / (float) iw, size / (float) ih);
            if (s != 1f) gfx.pose().scale(s, s, 1f);
            icon.draw(gfx);
            gfx.pose().popPose();
            return true;
        } catch (Exception e) { return false; }
    }

    private Optional<IDrawable> lookupCategoryIcon(ResourceLocation recipeId) {
        IJeiRuntime jei = resolveJeiRuntime();
        Recipe<?> vanilla = jei == null || mc.level == null ? null : resolveRecipe(recipeId);
        if (vanilla == null) return Optional.empty();
        long t0 = RecipeBrowserSlowCallDiagnostics.begin();
        try { return findHandlingCategory(jei, vanilla).map(IRecipeCategory::getIcon).filter(Objects::nonNull); }
        catch (Exception e) { return Optional.empty(); }
        finally { RecipeBrowserSlowCallDiagnostics.finish("JEI", "category_icon_lookup", recipeId, vanilla.getClass().getName(), t0); }
    }

    public ItemStack workstationStack(ResourceLocation recipeId) {
        if (recipeId == null) return ItemStack.EMPTY;
        refreshFluidRecipeCache(recipeId);
        return workstationCache.computeIfAbsent(recipeId, this::resolveWorkstationStack);
    }

    /** 绑定实机名称优先，其次为当前预览工作站，最后回退到对应递归/机器类型标签。 */
    public static String workstationLabel(@Nullable PlanStep step, @Nullable RecipePreviewRenderer preview) {
        if (step == null) return "";
        if (step.modType() != null) {
            String bound = PlanMachineLabels.findBoundMachineLabel(step.modType().id(), step.recipeId());
            if (bound != null && !bound.isBlank()) return bound;
        }
        if (preview != null) {
            var name = preview.workstationName(step.recipeId());
            if (name.isPresent()) {
                String text = name.get().getString();
                if (!text.isBlank()) return text;
            }
        }
        return step.modType() != null ? PlanMachineLabels.formatMachineLabel(step)
                : Component.translatable("rsi.plan.workspace.recursive_crafting").getString();
    }

    public Optional<Component> workstationName(ResourceLocation recipeId) {
        ItemStack stack = workstationStack(recipeId);
        return !stack.isEmpty() ? Optional.of(stack.getHoverName()) : categoryTitle(recipeId);
    }

    private ItemStack resolveWorkstationStack(ResourceLocation recipeId) {
        ItemStack custom = RecipePreviewHooks.workstationStack(recipeId);
        if (!custom.isEmpty()) return custom;
        if (isGoetyRitualRecipe(recipeId)) { ItemStack s = stackOf(GOETY_DARK_ALTAR); if (!s.isEmpty()) return s; }
        if ("rs_integration".equals(recipeId.getNamespace()) && recipeId.getPath().startsWith("vanilla_brewing/")) return new ItemStack(Items.BREWING_STAND);
        if ("rs_integration".equals(recipeId.getNamespace()) && recipeId.getPath().startsWith("gem_cutting/")) { ItemStack s = stackOf(APOTHEOSIS_GEM_TABLE); if (!s.isEmpty()) return s; }
        if (isVirtualMarketRecipe(recipeId)) { ItemStack s = stackOf(FFB_MARKET); if (!s.isEmpty()) return s; }
        if (mc.level == null) return ItemStack.EMPTY;
        Recipe<?> vanilla = resolveRecipe(recipeId);
        if (vanilla == null) return ItemStack.EMPTY;
        IJeiRuntime jei = currentJeiRuntime();
        if (jei != null) {
            try {
                Optional<IRecipeCategory<?>> cat = findHandlingCategory(jei, vanilla);
                if (cat.isPresent()) {
                    Optional<ItemStack> catalyst = jei.getRecipeManager().createRecipeCatalystLookup(cat.get().getRecipeType()).get()
                            .map(typed -> typed.getIngredient(VanillaTypes.ITEM_STACK).orElse(ItemStack.EMPTY))
                            .filter(s -> !s.isEmpty()).findFirst();
                    if (catalyst.isPresent()) return catalyst.get().copy();
                }
            } catch (RuntimeException | LinkageError ignored) {}
        }
        try { ItemStack toast = vanilla.getToastSymbol(); if (toast != null && !toast.isEmpty()) return toast.copy(); }
        catch (RuntimeException ignored) {}
        return ItemStack.EMPTY;
    }

    public Optional<Component> categoryTitle(ResourceLocation recipeId) {
        Component custom = RecipePreviewHooks.categoryTitle(recipeId);
        if (custom != null) return Optional.of(custom);
        if (isVirtualMarketRecipe(recipeId)) return Optional.of(Component.translatable("block.farmingforblockheads.market"));
        if (currentJeiRuntime() == null || mc.level == null) return Optional.empty();
        refreshFluidRecipeCache(recipeId);
        return titleCache.computeIfAbsent(recipeId, this::lookupCategoryTitle);
    }

    private Optional<Component> lookupCategoryTitle(ResourceLocation recipeId) {
        IJeiRuntime jei = resolveJeiRuntime();
        Recipe<?> vanilla = jei == null || mc.level == null ? null : resolveRecipe(recipeId);
        if (vanilla == null) return Optional.empty();
        long t0 = RecipeBrowserSlowCallDiagnostics.begin();
        try { return findHandlingCategory(jei, vanilla).map(IRecipeCategory::getTitle); }
        catch (Exception e) { return Optional.empty(); }
        finally { RecipeBrowserSlowCallDiagnostics.finish("JEI", "category_title_lookup", recipeId, vanilla.getClass().getName(), t0); }
    }

    // ── Candidate Search Metadata & Embedded Area Renderer ──────

    public CandidateDetails candidateDetails(ResourceLocation id, ItemStack fallback) {
        long t0 = RecipeBrowserSlowCallDiagnostics.begin();
        try {
            refreshFluidRecipeCache(id);
            return candidateCache.computeIfAbsent(id, ignored -> buildCandidateDetails(id, fallback));
        } finally {
            RecipeBrowserSlowCallDiagnostics.finish("RecipeBrowser", "candidate_details_build", id, "candidate-cache", t0);
        }
    }

    private CandidateDetails buildCandidateDetails(ResourceLocation id, ItemStack fallback) {
        Recipe<?> recipe = resolveRecipe(id);
        if (recipe == null) return new CandidateDetails(id.getPath(), id.toString());
        List<ItemStack> inputs = previewInputs(recipe);
        ItemStack output = previewOutput(recipe, fallback);
        String name = inputs.isEmpty() ? output.getHoverName().getString()
                : inputs.get(0).getHoverName().getString() + " → " + output.getHoverName().getString();
        if (LongTravailCrownRecipes.isRecipeId(id) && recipe instanceof CraftingRecipe crown && crown.getIngredients().size() > 4) {
            ItemStack[] flowers = crown.getIngredients().get(4).getItems();
            if (flowers.length > 0 && !flowers[0].isEmpty()) name = flowers[0].getHoverName().getString() + " → " + output.getHoverName().getString();
        }
        String custom = RecipePreviewHooks.customCandidateName(id, recipe);
        if (custom != null) name = custom;
        StringBuilder sb = new StringBuilder(id.toString()).append(' ').append(name);
        for (ItemStack in : inputs) {
            sb.append(' ').append(in.getHoverName().getString());
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(in.getItem());
            if (itemId != null) sb.append(' ').append(itemId);
        }
        sb.append(' ').append(output.getHoverName().getString()).append(" x").append(Math.max(1, output.getCount()));
        return new CandidateDetails(name, sb.toString(), Math.max(1, output.getCount()));
    }

    public int previewWidthHint(ResourceLocation id) {
        var cached = cache.get(id);
        if (cached != null && cached.isPresent() && cached.get().getRect().getWidth() > 0) return cached.get().getRect().getWidth();
        Recipe<?> recipe = resolveRecipe(id);
        return recipe == null ? 0 : previewColumns(previewInputsMeasured(id, recipe, "preview_width_input_expand").size()) * 22 + 42;
    }

    public PreviewBounds previewBounds(ResourceLocation id) {
        var layout = getDrawable(id);
        if (layout.isPresent()) {
            var r = layout.get().getRect();
            if (r.getWidth() > 0 && r.getHeight() > 0) return new PreviewBounds(r.getWidth(), r.getHeight());
        }
        Recipe<?> recipe = resolveRecipe(id);
        if (recipe == null) return new PreviewBounds(1, 1);
        List<ItemStack> inputs = previewInputsMeasured(id, recipe, "preview_bounds_input_expand");
        int cols = previewColumns(inputs.size());
        return new PreviewBounds(cols * 22 + 42, Math.max(1, (inputs.size() + cols - 1) / cols) * 22);
    }

    public ItemStack renderRecipeInArea(GuiGraphics g, Font font, ResourceLocation id, int x, int y, int width, int height,
                                        int mx, int my, ItemStack fallback) {
        var layout = getDrawable(id);
        if (layout.isPresent()) {
            var d = layout.get();
            long t0 = RecipeBrowserSlowCallDiagnostics.begin();
            try {
                int rw = Math.max(1, d.getRect().getWidth()), rh = Math.max(1, d.getRect().getHeight());
                float scale = Math.min(1f, Math.min(width / (float) rw, height / (float) rh));
                int left = x + (int) ((width - rw * scale) / 2), top = y + (int) ((height - rh * scale) / 2);
                int lx = (int) Math.floor((mx - left) / scale), ly = (int) Math.floor((my - top) / scale);
                d.setPosition(0, 0);
                g.pose().pushPose();
                try {
                    g.enableScissor(x, y, x + width, y + height);
                    g.pose().translate(left, top, 0); g.pose().scale(scale, scale, 1);
                    d.drawRecipe(g, lx, ly);
                } finally { g.disableScissor(); g.pose().popPose(); }
                if (mx < x || mx >= x + width || my < y || my >= y + height) return ItemStack.EMPTY;
                ItemStack item = d.getIngredientUnderMouse(lx, ly, VanillaTypes.ITEM_STACK).orElse(ItemStack.EMPTY);
                return !item.isEmpty() ? item : d.getIngredientUnderMouse(lx, ly, ForgeTypes.FLUID_STACK).map(FluidTokenItem::token).orElse(ItemStack.EMPTY);
            } finally { RecipeBrowserSlowCallDiagnostics.finish("JEI", "candidate_card_draw", id, d.getClass().getName(), t0); }
        }

        Recipe<?> recipe = resolveRecipe(id);
        if (recipe == null) {
            g.drawString(font, Component.translatable("rsi.plan.recipe_picker.no_preview"), x + 2, y + 4, 0xFF8CA898, false);
            return ItemStack.EMPTY;
        }
        List<ItemStack> inputs = previewInputsMeasured(id, recipe, "fallback_preview_input_expand");
        int cols = previewColumns(inputs.size()), rows = Math.max(1, (inputs.size() + cols - 1) / cols);
        int nw = cols * 22 + 42, nh = rows * 22;
        float scale = Math.min(1f, Math.min(width / (float) nw, height / (float) nh));
        int left = x + (int) ((width - nw * scale) / 2), top = y + (int) ((height - nh * scale) / 2);
        double lx = (mx - left) / scale, ly = (my - top) / scale;
        ItemStack hovered = ItemStack.EMPTY;
        g.pose().pushPose();
        try {
            g.enableScissor(x, y, x + width, y + height);
            g.pose().translate(left, top, 0); g.pose().scale(scale, scale, 1);
            for (int i = 0; i < inputs.size(); i++) {
                int sx = (i % cols) * 22, sy = (i / cols) * 22;
                renderPreviewSlot(g, font, inputs.get(i), sx, sy);
                if (lx >= sx && lx < sx + 18 && ly >= sy && ly < sy + 18) hovered = inputs.get(i);
            }
            int ox = cols * 22 + 24, oy = (nh - 18) / 2;
            g.drawString(font, "→", cols * 22 + 4, oy + 4, 0xFFB8D1C0, false);
            ItemStack out = previewOutput(recipe, fallback);
            renderPreviewSlot(g, font, out, ox, oy);
            if (lx >= ox && lx < ox + 18 && ly >= oy && ly < oy + 18) hovered = out;
        } finally { g.disableScissor(); g.pose().popPose(); }
        return hovered;
    }

    // ── Utilities ───────────────────────────────────────────────

    static boolean isFluidContainerRecipe(ResourceLocation id) { return id != null && "rs_integration".equals(id.getNamespace()) && id.getPath().startsWith("fluid_container/"); }
    static boolean isVirtualMarketRecipe(ResourceLocation id) { return id != null && "farmingforblockheads".equals(id.getNamespace()) && id.getPath().startsWith("market/"); }

    private boolean isGoetyRitualRecipe(ResourceLocation id) {
        if (id == null || !"goety".equals(id.getNamespace()) || mc.level == null) return false;
        Recipe<?> r = mc.level.getRecipeManager().byKey(id).orElse(null);
        return r != null && "com.Polarice3.Goety.common.crafting.RitualRecipe".equals(r.getClass().getName());
    }

    private static ItemStack stackOf(ResourceLocation id) {
        try { Item item = ForgeRegistries.ITEMS.getValue(id); return item == null || item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item); }
        catch (RuntimeException ignored) { return ItemStack.EMPTY; }
    }

    private static boolean renderItemStackIcon(GuiGraphics gfx, ItemStack stack, int x, int y, int size) {
        if (stack == null || stack.isEmpty()) return false;
        gfx.pose().pushPose();
        try {
            gfx.pose().translate(x, y, 0);
            float scale = size / 16.0f;
            gfx.pose().scale(scale, scale, 1.0f);
            gfx.renderItem(stack, 0, 0);
            return true;
        } catch (RuntimeException ignored) { return false; }
        finally { gfx.pose().popPose(); }
    }

    @Nullable private Recipe<?> resolveRecipe(ResourceLocation id) {
        if (mc.level == null) return null;
        Recipe<?> r = mc.level.getRecipeManager().byKey(id).orElse(null);
        if (r != null) return r;
        try {
            Recipe<?> provided = RecipePreviewHooks.resolveRecipe(mc.level, id);
            if (provided != null) return provided;
            if (isFluidContainerRecipe(id)) return FluidContainerClientCatalog.resolve(mc.level, id);
        } catch (RuntimeException | LinkageError ignored) {}
        return null;
    }

    private static int previewColumns(int n) { return n <= 0 ? 1 : Math.max(1, Math.min(9, (int) Math.ceil(Math.sqrt(n)))); }

    private static void renderPreviewSlot(GuiGraphics g, Font font, ItemStack stack, int x, int y) {
        g.fill(x, y, x + 18, y + 18, 0xFF4C8060);
        g.fill(x + 1, y + 1, x + 17, y + 17, 0xFF14251B);
        FluidTokenRenderer.render(g, stack, x + 1, y + 1);
        if (stack.getCount() > 1) {
            String c = Integer.toString(stack.getCount());
            g.drawString(font, c, x + 18 - font.width(c), y + 10, 0xFFFFFFFF, true);
        }
    }

    private List<ItemStack> previewInputsMeasured(ResourceLocation id, Recipe<?> recipe, String stage) {
        long t0 = RecipeBrowserSlowCallDiagnostics.begin();
        try { return previewInputs(recipe); }
        finally { RecipeBrowserSlowCallDiagnostics.finish("RecipeBrowser", stage, id, recipe.getClass().getName(), t0); }
    }

    private static List<ItemStack> previewInputs(Recipe<?> recipe) {
        List<ItemStack> custom = RecipePreviewHooks.customPreviewInputs(recipe);
        if (custom != null) return custom;
        List<ItemStack> out = new ArrayList<>();
        for (Ingredient ing : recipe.getIngredients()) { ItemStack[] items = ing.getItems(); if (items.length > 0) out.add(items[0]); }
        return out;
    }

    private ItemStack previewOutput(Recipe<?> recipe, ItemStack fallback) {
        ItemStack out = recipe.getResultItem(mc.level.registryAccess());
        if (out.isEmpty()) out = ModRecipeHandlers.tryGetResultItem(recipe, mc.level.registryAccess());
        return out.isEmpty() ? fallback : out;
    }
}
