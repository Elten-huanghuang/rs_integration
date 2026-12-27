package com.huanghuang.rsintegration.crafting.recipe.ops;
import com.huanghuang.rsintegration.crafting.recipe.CraftTweakerRecipeInputs;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridLayout;
import com.huanghuang.rsintegration.crafting.recipe.CraftingIngredientRoles;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

/** 按实际投入或配方模板重建工作台，用于组装产物和获取余物。 */
public final class CraftingGridOperations {
    private CraftingGridOperations() {}

    /** 提取不含自定义优先处理器分派的原版/CT/KubeJS 工作台原料。 */
    public static List<IngredientSpec> extractRawCraftingIngredientSpecs(CraftingRecipe recipe) {
        List<IngredientSpec> craftTweakerSpecs = CraftTweakerRecipeInputs.tryExtractCraftTweakerSpecs(recipe);
        if (craftTweakerSpecs != null) return craftTweakerSpecs;
        List<IngredientSpec> kubeJsSpecs = KubeJsCraftingSemantics.extractSpecs(recipe);
        if (kubeJsSpecs != null) return kubeJsSpecs;
        return recipe.getIngredients().stream()
                .map(ingredient -> ingredient.isEmpty()
                        ? IngredientSpec.EMPTY
                        : new IngredientSpec(ingredient, 1, CraftingIngredientRoles.craftingDemandRole(ingredient)))
                .toList();
    }

    public static Ingredient ingredientOf(ItemStack stack, boolean strictNbt) {
        if (strictNbt && stack.hasTag()) {
            return StrictNBTIngredient.of(stack.copy());
        }
        if (stack.hasTag()) {
            return Ingredient.of(new ItemStack(stack.getItem()));
        }
        return Ingredient.of(stack.copy());
    }

    /** 在同一个工作台中验证匹配（含第三方配方的冲突检查）并组装。 */
    public static ItemStack assembleMatchingCraftingOutput(CraftingRecipe recipe,
                                                           ItemStack[] consumed,
                                                           Level level) {
        var container = buildContainer(recipe, consumed, dummyMenu());
        return recipe.matches(container, level)
                ? recipe.assemble(container, level.registryAccess()) : ItemStack.EMPTY;
    }

    /** 带玩家上下文验证工作台匹配并组装，禁止在匹配或阶段校验失败时返回产物。 */
    public static ItemStack assembleMatchingCraftingOutput(CraftingRecipe recipe,
                                                           ItemStack[] consumed,
                                                           @Nullable ServerPlayer player,
                                                           Level level) {
        if (!KubeJsCraftingSemantics.hasRequiredStage(recipe, player)) return ItemStack.EMPTY;
        AbstractContainerMenu menu = player != null && player.inventoryMenu != null
                ? player.inventoryMenu : dummyMenu();
        var container = buildContainer(recipe, consumed, menu);
        return recipe.matches(container, level)
                ? recipe.assemble(container, level.registryAccess()) : ItemStack.EMPTY;
    }

    private static AbstractContainerMenu dummyMenu() {
        return new AbstractContainerMenu(null, -1) {
            @Override public ItemStack quickMoveStack(Player p, int i) { return ItemStack.EMPTY; }
            @Override public boolean stillValid(Player p) { return false; }
        };
    }

    private static TransientCraftingContainer buildContainer(CraftingRecipe recipe,
                                                             ItemStack[] consumed,
                                                             AbstractContainerMenu menu) {
        var container = new TransientCraftingContainer(menu, 3, 3);
        for (int i = 0; i < consumed.length && i < 9; i++) {
            if (consumed[i] != null && !consumed[i].isEmpty()) {
                container.setItem(CraftingGridLayout.craftingGridSlot(recipe, i),
                        consumed[i].copy());
            }
        }
        return container;
    }

    /** 按实际消耗的物品计算工作台残留物，确保耐久损耗正确生效。 */
    public static List<ItemStack> getRecipeRemainders(CraftingRecipe recipe, ItemStack[] consumed) {
        List<ItemStack> result = new ArrayList<>();
        for (ItemStack remainder : getRecipeRemaindersBySpec(recipe, consumed)) {
            if (!remainder.isEmpty()) result.add(remainder);
        }
        return result;
    }

    /** 返回与配方材料槽位一一对应的残留物列表。 */
    public static List<ItemStack> getRecipeRemaindersBySpec(
            CraftingRecipe recipe, ItemStack[] consumed) {
        return getRecipeRemaindersBySpec(
                recipe, consumed, RecipeIngredients.extractCraftingIngredientSpecs(recipe));
    }

    /** 动态配方没有静态材料槽，使用这次执行选出的规格计算余物。 */
    public static List<ItemStack> getRecipeRemaindersBySpec(
            CraftingRecipe recipe, ItemStack[] consumed, List<IngredientSpec> specs) {
        return CraftingGridLayout.computeRemaindersBySpec(recipe, consumed, specs);
    }

    /** 按配方模板物品计算残留物；有实际消耗物品时优先使用带 consumed 的重载。 */
    public static List<ItemStack> getRecipeRemainders(CraftingRecipe recipe) {
        List<IngredientSpec> specs = RecipeIngredients.extractCraftingIngredientSpecs(recipe);
        AbstractContainerMenu menu = dummyMenu();
        var container = new TransientCraftingContainer(menu, 3, 3);
        for (int i = 0; i < Math.min(specs.size(), 9); i++) {
            Ingredient ing = specs.get(i).ingredient();
            if (!ing.isEmpty()) {
                ItemStack[] items = ing.getItems();
                if (items.length > 0 && !items[0].isEmpty()) {
                    container.setItem(CraftingGridLayout.craftingGridSlot(recipe, i), items[0].copy());
                }
            }
        }
        NonNullList<ItemStack> allRemainders = recipe.getRemainingItems(container);
        List<ItemStack> result = new ArrayList<>();
        for (ItemStack r : allRemainders) {
            if (!r.isEmpty()) result.add(r.copy());
        }
        return result;
    }

    /** 用实际消耗的物品组装工作台产物，保留依赖输入 NBT 的数据。 */
    public static ItemStack assembleCraftingOutput(CraftingRecipe recipe, ItemStack[] consumed,
                                                    ServerPlayer player) {
        if (!KubeJsCraftingSemantics.hasRequiredStage(recipe, player)) return ItemStack.EMPTY;
        return assembleCraftingOutput(recipe, consumed,
                player.serverLevel().registryAccess(), player.inventoryMenu);
    }

    public static ItemStack assembleCraftingOutput(CraftingRecipe recipe, ItemStack[] consumed,
                                                    RegistryAccess registryAccess) {
        return assembleCraftingOutput(recipe, consumed, registryAccess, dummyMenu());
    }

    private static ItemStack assembleCraftingOutput(CraftingRecipe recipe, ItemStack[] consumed,
                                                     RegistryAccess registryAccess,
                                                     AbstractContainerMenu menu) {
        return recipe.assemble(buildContainer(recipe, consumed, menu), registryAccess);
    }

    public static boolean isCraftingRecipeAvailable(CraftingRecipe recipe,
                                                     @Nullable ServerPlayer player) {
        return KubeJsCraftingSemantics.hasRequiredStage(recipe, player);
    }

    public static boolean hasFixedWear(CraftingRecipe recipe, int specIndex, IngredientSpec spec) {
        return wearReturnsAtLimit(recipe) || KubeJsCraftingSemantics.hasFixedWear(recipe, specIndex, spec);
    }

    public static boolean wearReturnsAtLimit(CraftingRecipe recipe) {
        return recipe.getClass().getName().startsWith("com.blamejared.crafttweaker.api.recipe.type.CT");
    }

    @Nullable
    public static ItemStack fixedInputReplacement(CraftingRecipe recipe, int specIndex) {
        if (recipe.getClass().getName().startsWith("com.blamejared.crafttweaker.api.recipe.type.CT")) {
            return CraftTweakerRecipeInputs.fixedReplacement(recipe, specIndex);
        }
        try {
            return KubeJsCraftingSemantics.fixedReplacement(recipe, specIndex);
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    public static boolean isFixedCraftingGrid(CraftingRecipe recipe) {
        Class<?> type = recipe.getClass();
        return type == ShapedRecipe.class || type == ShapelessRecipe.class
                || KubeJsCraftingSemantics.isFixedGrid(recipe);
    }
}
