package com.huanghuang.rsintegration.mods.thaumcraft.client;

import com.huanghuang.rsintegration.util.ModIds;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.recipe.BasicEmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.render.EmiRenderable;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.WidgetHolder;
import dev.tc4port.thaumcraft.api.aspect.AspectApi;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.recipe.ArcaneCraftingRecipe;
import dev.tc4port.thaumcraft.recipe.ArcaneRecipe;
import dev.tc4port.thaumcraft.recipe.CrucibleRecipe;
import dev.tc4port.thaumcraft.recipe.InfusionRecipe;
import dev.tc4port.thaumcraft.recipe.WandAssemblyRecipe;
import dev.tc4port.thaumcraft.registry.TCBlocks;
import dev.tc4port.thaumcraft.registry.TCRecipes;
import net.minecraft.client.Minecraft;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 纯 EMI（未安装 JEI）模式下的神秘时代 4 独立配方页与 RSI 一键合成挂接。
 *
 * <p>同时安装 JEI 与 EMI 时由 JEMI 自动桥接 TC4 原生 {@code ThaumcraftJeiPlugin}，本类不会注册重复类别；
 * 仅在纯 EMI 环境下注册 {@code thaumcraft:arcane}、{@code thaumcraft:crucible}、
 * {@code thaumcraft:infusion} 三个标准类别，并通过 {@link BasicEmiRecipe#getBackingRecipe()}
 * 暴露原始配方供 {@code EmiCraftButtonResolver} 自动挂载合成按钮。</p>
 */
public final class TcEmiSupport {
    private static final ResourceLocation ARCANE_CATEGORY_ID =
            new ResourceLocation(ModIds.THAUMCRAFT, "arcane");
    private static final ResourceLocation CRUCIBLE_CATEGORY_ID =
            new ResourceLocation(ModIds.THAUMCRAFT, "crucible");
    private static final ResourceLocation INFUSION_CATEGORY_ID =
            new ResourceLocation(ModIds.THAUMCRAFT, "infusion");

    private TcEmiSupport() {}

    public static void register(EmiRegistry registry) {
        EmiStack worktableIcon = EmiStack.of(new ItemStack(TCBlocks.ARCANE_WORKTABLE.get()));
        EmiStack crucibleIcon = EmiStack.of(new ItemStack(TCBlocks.CRUCIBLE.get()));
        EmiStack thaumatoriumIcon = EmiStack.of(new ItemStack(TCBlocks.THAUMATORIUM.get()));
        EmiStack matrixIcon = EmiStack.of(new ItemStack(TCBlocks.RUNIC_MATRIX.get()));

        EmiRecipeCategory arcaneCategory = namedCategory(
                ARCANE_CATEGORY_ID, worktableIcon, "mod.rs_integration.thaumcraft_arcane");
        EmiRecipeCategory crucibleCategory = namedCategory(
                CRUCIBLE_CATEGORY_ID, crucibleIcon, "mod.rs_integration.thaumcraft_crucible");
        EmiRecipeCategory infusionCategory = namedCategory(
                INFUSION_CATEGORY_ID, matrixIcon, "mod.rs_integration.thaumcraft_infusion");

        registry.addCategory(arcaneCategory);
        registry.addWorkstation(arcaneCategory, worktableIcon);

        registry.addCategory(crucibleCategory);
        registry.addWorkstation(crucibleCategory, crucibleIcon);
        registry.addWorkstation(crucibleCategory, thaumatoriumIcon);

        registry.addCategory(infusionCategory);
        registry.addWorkstation(infusionCategory, matrixIcon);

        registry.addDeferredRecipes(consumer -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) return;
            RecipeManager manager = mc.level.getRecipeManager();
            RegistryAccess access = mc.level.registryAccess();

            for (ArcaneCraftingRecipe recipe : manager.getAllRecipesFor(TCRecipes.ARCANE.get())) {
                if (recipe instanceof WandAssemblyRecipe) continue;
                ItemStack result = recipe.getResultItem(access);
                if (result.isEmpty()) continue;
                consumer.accept(new ArcaneEmiRecipe(arcaneCategory, recipe, result));
            }
            for (CrucibleRecipe recipe : manager.getAllRecipesFor(TCRecipes.CRUCIBLE.get())) {
                ItemStack result = recipe.getResultItem(access);
                if (result.isEmpty()) continue;
                consumer.accept(new CrucibleEmiRecipe(crucibleCategory, recipe, result));
            }
            for (InfusionRecipe recipe : manager.getAllRecipesFor(TCRecipes.INFUSION.get())) {
                ItemStack result = recipe.result();
                if (result == null || result.isEmpty()) continue;
                consumer.accept(new InfusionEmiRecipe(infusionCategory, recipe, result));
            }
        });
    }

    private static EmiRecipeCategory namedCategory(ResourceLocation id, EmiRenderable icon,
                                                   String translationKey) {
        return new EmiRecipeCategory(id, icon) {
            @Override
            public Component getName() {
                return Component.translatable(translationKey);
            }
        };
    }

    private static List<Component> formatAspectLines(Map<AspectId, Integer> aspects, int perLine) {
        if (aspects == null || aspects.isEmpty()) return List.of();
        List<Component> lines = new ArrayList<>();
        MutableComponent current = null;
        int count = 0;
        for (Map.Entry<AspectId, Integer> entry : aspects.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) continue;
            MutableComponent token = AspectApi.tooltipName(entry.getKey())
                    .append(Component.literal(" x" + entry.getValue()));
            if (current == null) {
                current = token;
            } else {
                current.append(Component.literal("  ")).append(token);
            }
            count++;
            if (count >= perLine) {
                lines.add(current);
                current = null;
                count = 0;
            }
        }
        if (current != null) {
            lines.add(current);
        }
        return lines;
    }

    private static final class ArcaneEmiRecipe extends BasicEmiRecipe {
        private final ArcaneCraftingRecipe recipe;
        private final List<EmiIngredient> gridSlots = new ArrayList<>(9);
        private final EmiStack outputStack;
        private final List<Component> visLines;

        ArcaneEmiRecipe(EmiRecipeCategory category, ArcaneCraftingRecipe recipe, ItemStack result) {
            super(category, recipe.getId(), 150, 78);
            this.recipe = recipe;
            this.outputStack = EmiStack.of(result);
            this.outputs.add(outputStack);
            this.visLines = formatAspectLines(recipe.vis(), 3);

            for (int i = 0; i < 9; i++) {
                gridSlots.add(EmiStack.EMPTY);
            }
            NonNullList<Ingredient> raw = recipe.getIngredients();
            if (recipe instanceof ArcaneRecipe shaped) {
                int w = Math.max(1, Math.min(3, shaped.width()));
                int h = Math.max(1, Math.min(3, shaped.height()));
                for (int row = 0; row < h; row++) {
                    for (int col = 0; col < w; col++) {
                        int srcIdx = row * w + col;
                        if (srcIdx < raw.size()) {
                            EmiIngredient ing = EmiIngredient.of(raw.get(srcIdx), 1);
                            gridSlots.set(row * 3 + col, ing);
                            if (!ing.isEmpty()) this.inputs.add(ing);
                        }
                    }
                }
            } else {
                for (int i = 0; i < Math.min(9, raw.size()); i++) {
                    EmiIngredient ing = EmiIngredient.of(raw.get(i), 1);
                    gridSlots.set(i, ing);
                    if (!ing.isEmpty()) this.inputs.add(ing);
                }
            }
        }

        @Override
        @Nullable
        public Recipe<?> getBackingRecipe() {
            return recipe;
        }

        @Override
        public void addWidgets(WidgetHolder widgets) {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    widgets.addSlot(gridSlots.get(row * 3 + col), 8 + col * 18, 4 + row * 18);
                }
            }
            widgets.addText(Component.literal("->"), 74, 26, 0x404040, false);
            widgets.addSlot(outputStack, 102, 22).recipeContext(this);
            for (int i = 0; i < Math.min(2, visLines.size()); i++) {
                widgets.addText(visLines.get(i), 6, 61 + i * 9, 0x404040, false);
            }
        }
    }

    private static final class CrucibleEmiRecipe extends BasicEmiRecipe {
        private final CrucibleRecipe recipe;
        private final EmiIngredient catalyst;
        private final EmiStack outputStack;
        private final List<Component> aspectLines;

        CrucibleEmiRecipe(EmiRecipeCategory category, CrucibleRecipe recipe, ItemStack result) {
            super(category, recipe.getId(), 150, 62);
            this.recipe = recipe;
            NonNullList<Ingredient> raw = recipe.getIngredients();
            this.catalyst = raw.isEmpty() ? EmiStack.EMPTY : EmiIngredient.of(raw.get(0), 1);
            if (!catalyst.isEmpty()) this.inputs.add(catalyst);
            this.outputStack = EmiStack.of(result);
            this.outputs.add(outputStack);
            this.aspectLines = formatAspectLines(recipe.aspects(), 3);
        }

        @Override
        @Nullable
        public Recipe<?> getBackingRecipe() {
            return recipe;
        }

        @Override
        public void addWidgets(WidgetHolder widgets) {
            widgets.addSlot(catalyst, 24, 10);
            widgets.addText(Component.literal("->"), 62, 14, 0x404040, false);
            widgets.addSlot(outputStack, 98, 10).recipeContext(this);
            for (int i = 0; i < Math.min(3, aspectLines.size()); i++) {
                widgets.addText(aspectLines.get(i), 6, 35 + i * 9, 0x404040, false);
            }
        }
    }

    private static final class InfusionEmiRecipe extends BasicEmiRecipe {
        private final InfusionRecipe recipe;
        private final EmiIngredient central;
        private final List<EmiIngredient> pedestals = new ArrayList<>();
        private final EmiStack outputStack;
        private final List<Component> aspectLines;

        InfusionEmiRecipe(EmiRecipeCategory category, InfusionRecipe recipe, ItemStack result) {
            super(category, recipe.getId(), 160, 92);
            this.recipe = recipe;
            this.central = EmiIngredient.of(recipe.central(), 1);
            if (!central.isEmpty()) this.inputs.add(central);
            for (Ingredient ing : recipe.pedestalComponents()) {
                EmiIngredient emi = EmiIngredient.of(ing, 1);
                pedestals.add(emi);
                if (!emi.isEmpty()) this.inputs.add(emi);
            }
            this.outputStack = EmiStack.of(result);
            this.outputs.add(outputStack);
            this.aspectLines = formatAspectLines(recipe.aspects(), 3);
        }

        @Override
        @Nullable
        public Recipe<?> getBackingRecipe() {
            return recipe;
        }

        @Override
        public void addWidgets(WidgetHolder widgets) {
            widgets.addSlot(central, 8, 6);
            widgets.addText(Component.literal("->"), 38, 10, 0x404040, false);
            widgets.addSlot(outputStack, 62, 6).recipeContext(this);
            if (recipe.instability() > 0) {
                widgets.addText(Component.literal("~" + recipe.instability()), 104, 10, 0x8B2E2E, false);
            }
            int cols = 8;
            for (int i = 0; i < Math.min(16, pedestals.size()); i++) {
                int x = 6 + (i % cols) * 18;
                int y = 30 + (i / cols) * 18;
                widgets.addSlot(pedestals.get(i), x, y);
            }
            int aspectTop = pedestals.size() > cols ? 68 : 52;
            for (int i = 0; i < Math.min(2, aspectLines.size()); i++) {
                widgets.addText(aspectLines.get(i), 6, aspectTop + i * 9, 0x404040, false);
            }
        }
    }
}
