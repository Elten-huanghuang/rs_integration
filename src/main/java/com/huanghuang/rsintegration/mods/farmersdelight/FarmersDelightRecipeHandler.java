package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.api.recipe.OutputSemantics;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.mods.goetydelight.GoetyDelightCookingPotSupport;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.CampfireRecipeSupport;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class FarmersDelightRecipeHandler extends AbstractRecipeHandler {

    private static final String COOKING_POT_CLASS = "vectorwing.farmersdelight.common.crafting.CookingPotRecipe";
    private static final String CUTTING_BOARD_CLASS = "vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe";
    private static final String DOUGH_CLASS = "vectorwing.farmersdelight.common.crafting.DoughRecipe";
    private static final TagKey<Item> WATER_BUCKETS = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath("forge", "buckets/water"));

    @Override
    public ModType modType() { return ModType.byId("farmersdelight"); }

    @Override
    public ModType modType(Recipe<?> recipe) {
        return GoetyDelightCookingPotSupport.isWorkstationRecipe(recipe)
                ? ModType.byId(ModIds.ID_FD_COOKING_POT) : modType();
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return isHandledCookingPotRecipe(recipe)
                || isDoughRecipe(recipe)
                || recipe instanceof CampfireCookingRecipe;
    }

    @Override
    public boolean isCompatibleBinding(Recipe<?> recipe, @Nullable String blockKey) {
        return (!FarmersSpellPotSupport.isRecipe(recipe) || FarmersSpellPotSupport.isPotBinding(blockKey))
                && GoetyDelightCookingPotSupport.isCompatibleBinding(recipe, blockKey);
    }

    public static boolean isCuttingBoardRecipe(@Nullable Recipe<?> recipe) {
        return recipe != null && CUTTING_BOARD_CLASS.equals(recipe.getClass().getName());
    }

    static boolean isDoughRecipe(@Nullable Recipe<?> recipe) {
        return recipe instanceof CraftingRecipe && DOUGH_CLASS.equals(recipe.getClass().getName());
    }

    /** 面团配方的材料，顺序即合成格槽位；水桶类物品按配方原样返还。 */
    static List<IngredientSpec> doughMaterials() {
        return List.of(
                new IngredientSpec(Ingredient.of(Items.WHEAT), 1),
                new IngredientSpec(Ingredient.of(WATER_BUCKETS), 1, DemandRole.CATALYST));
    }

    @Override
    public boolean preferHandlerIngredients() { return true; }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (isDoughRecipe(recipe) && recipe instanceof CraftingRecipe craftingRecipe) {
            return CraftingGridOperations.assembleCraftingOutput(
                    craftingRecipe, new ItemStack[]{new ItemStack(Items.WHEAT), new ItemStack(Items.WATER_BUCKET)}, access);
        }
        if (recipe instanceof CampfireCookingRecipe) return CampfireRecipeSupport.resolveOutput(recipe, access);
        if (isCuttingBoardRecipe(recipe)) {
            List<CuttingBoardResult> results = getCuttingBoardResults(recipe);
            return results.isEmpty() ? ItemStack.EMPTY : results.get(0).stack().copy();
        }
        return ModRecipeHandlers.probeResultItem(recipe, access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (isDoughRecipe(recipe)) return doughMaterials();
        if (recipe instanceof CampfireCookingRecipe) {
            Ingredient ing = recipe.getIngredients().get(0);
            return ing.isEmpty() ? null : List.of(new IngredientSpec(ing, 1));
        }
        if (isCuttingBoardRecipe(recipe)) {
            List<Ingredient> ingredients = recipe.getIngredients();
            if (ingredients.isEmpty() || ingredients.get(0).isEmpty()) return null;
            Ingredient toolIngredient = getCuttingBoardToolIngredient(recipe);
            return toolIngredient == null ? null : cuttingBoardIngredients(ingredients.get(0), toolIngredient);
        }
        if (isHandledCookingPotRecipe(recipe)) {
            List<Ingredient> ingredients = recipe.getIngredients();
            if (ingredients.isEmpty()) return null;
            List<IngredientSpec> specs = new ArrayList<>();
            for (Ingredient ing : ingredients) {
                if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
            }
            ResourceLocation school = FarmersSpellPotSupport.requiredSchool(recipe);
            if (school != null) specs.add(FarmersSpellPotSupport.scrollSpec(school));
            if (specs.isEmpty()) return null;
            ItemStack container = FarmersSpellPotSupport.isRecipe(recipe)
                    ? getContainerItem(recipe, RegistryAccess.EMPTY) : getOutputContainer(recipe);
            return appendOutputContainerSpec(specs, container);
        }
        return null;
    }

    /** Get cook time for a CookingPotRecipe or CampfireCookingRecipe, in ticks. */
    public static int getCookTime(Recipe<?> recipe) {
        if (recipe instanceof CampfireCookingRecipe ccr) return ccr.getCookingTime();
        if (isCookingPotRecipe(recipe)
                && Reflect.call(Reflect.methodHandle(recipe.getClass(), "getCookTime"), recipe) instanceof Number n) {
            return n.intValue();
        }
        return 200;
    }

    /** Get the output container item for a CookingPotRecipe (e.g., bowl). */
    public static ItemStack getOutputContainer(Recipe<?> recipe) {
        if (!isCookingPotRecipe(recipe)) return ItemStack.EMPTY;
        if (Reflect.call(Reflect.methodHandle(recipe.getClass(), "getOutputContainer"), recipe)
                instanceof ItemStack container && !container.isEmpty()) {
            return withResultCount(container, recipe.getResultItem(RegistryAccess.EMPTY));
        }
        return ItemStack.EMPTY;
    }

    private static boolean isHandledCookingPotRecipe(Recipe<?> recipe) {
        return COOKING_POT_CLASS.equals(recipe.getClass().getName())
                || FarmersSpellPotSupport.isRecipe(recipe)
                || GoetyDelightCookingPotSupport.isWorkstationRecipe(recipe);
    }

    public static ItemStack getContainerItem(Recipe<?> recipe, @Nullable RegistryAccess access) {
        ItemStack declared = getOutputContainer(recipe);
        if (!declared.isEmpty()) return declared;
        if (!(recipe instanceof CraftingRecipe)) {
            try {
                ItemStack result = ModRecipeHandlers.tryGetResultItem(recipe, access);
                if (!result.isEmpty() && result.hasCraftingRemainingItem()) {
                    ItemStack rem = result.getCraftingRemainingItem();
                    if (!rem.isEmpty()) return rem.copyWithCount(Math.max(1, result.getCount()));
                }
            } catch (Exception e) {
                RsiCore.LOGGER.debug("[RSI-Recipe-CookingPot] meal-container fallback failed", e);
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean isCookingPotRecipe(Recipe<?> recipe) {
        return recipe != null && (isHandledCookingPotRecipe(recipe)
                || "net.yirmiri.dungeonsdelight.common.block.entity.container.MonsterPotRecipe"
                        .equals(recipe.getClass().getName()));
    }

    @Override
    public List<ItemStack> getSecondaryOutputs(Recipe<?> recipe, RegistryAccess access) {
        if (!isCuttingBoardRecipe(recipe)) return List.of();
        List<RecipeOutputSpec> results = cuttingBoardDeclaredOutputs(recipe);
        if (results.size() <= 1) return List.of();
        List<ItemStack> secondary = new ArrayList<>(results.size() - 1);
        for (RecipeOutputSpec result : results.subList(1, results.size())) {
            if (result.guaranteedMinimum() > 0L) {
                secondary.add(result.material().toStack((int) result.guaranteedMinimum()));
            }
        }
        return List.copyOf(secondary);
    }

    /** 保留每个原生结果条目的概率与数量，预览和执行使用同一份结构化合同。 */
    static List<RecipeOutputSpec> cuttingBoardDeclaredOutputs(Recipe<?> recipe) {
        List<CuttingBoardResult> results = getCuttingBoardResults(recipe);
        List<RecipeOutputSpec> outputs = new ArrayList<>(results.size());
        for (int index = 0; index < results.size(); index++) {
            CuttingBoardResult result = results.get(index);
            int count = result.stack().getCount();
            String group = "cutting:" + recipe.getId() + ":" + index;
            OutputProbability probability = result.chance() >= 1.0F
                    ? OutputProbability.guaranteed()
                    : Float.isFinite(result.chance())
                    ? OutputProbability.probabilistic(Math.max(0.0D, result.chance()), 16, group)
                    : OutputProbability.dynamic(null, 16, group);
            int guaranteed = probability.isGuaranteed() ? count : 0;
            outputs.add(RecipeOutputSpec.item(MaterialKey.of(result.stack()),
                    guaranteed, guaranteed, count,
                    index == 0 ? OutputKind.PRIMARY : OutputKind.SECONDARY,
                    probability, false, null));
        }
        return List.copyOf(outputs);
    }

    private record CuttingBoardResult(ItemStack stack, float chance) {}

    private static List<CuttingBoardResult> getCuttingBoardResults(Recipe<?> recipe) {
        if (!isCuttingBoardRecipe(recipe)) return List.of();
        if (!(Reflect.call(Reflect.methodHandle(recipe.getClass(), "getRollableResults"), recipe)
                instanceof List<?> list) || list.isEmpty()) return List.of();
        List<CuttingBoardResult> outputs = new ArrayList<>(list.size());
        for (Object value : list) {
            if (value == null) continue;
            Class<?> vc = value.getClass();
            if (Reflect.call(Reflect.methodHandle(vc, "getStack"), value) instanceof ItemStack itemStack
                    && !itemStack.isEmpty()
                    && Reflect.call(Reflect.methodHandle(vc, "getChance"), value) instanceof Number number) {
                outputs.add(new CuttingBoardResult(itemStack.copy(), number.floatValue()));
            }
        }
        return List.copyOf(outputs);
    }

    @Override
    public boolean hasDeterministicPrimaryOutput(Recipe<?> recipe) {
        return !isCuttingBoardRecipe(recipe) || OutputSemantics.hasDeterministicPrimary(cuttingBoardDeclaredOutputs(recipe));
    }

    public static List<IngredientSpec> appendOutputContainerSpec(
            List<IngredientSpec> inputSpecs, ItemStack container) {
        List<IngredientSpec> specs = new ArrayList<>(inputSpecs.size() + 1);
        specs.addAll(inputSpecs);
        if (container != null && !container.isEmpty()) {
            specs.add(new IngredientSpec(Ingredient.of(container.copyWithCount(1)), container.getCount()));
        }
        return List.copyOf(specs);
    }

    static ItemStack withResultCount(ItemStack container, ItemStack result) {
        if (container == null || container.isEmpty()) return ItemStack.EMPTY;
        int count = result == null || result.isEmpty() ? container.getCount() : result.getCount();
        return container.copyWithCount(Math.max(1, count));
    }

    static List<IngredientSpec> cuttingBoardIngredients(Ingredient input, Ingredient tool) {
        if (input == null || input.isEmpty() || tool == null || tool.isEmpty()) return List.of();
        return List.of(
                new IngredientSpec(input, 1, DemandRole.CONSUMED),
                new IngredientSpec(tool, 1, InputConsumption.durability(1L)));
    }

    @Nonnull
    @Override
    public List<ScaledIngredientSpec> getRecursiveScaledIngredients(
            Recipe<?> recipe, @Nullable List<ScaledIngredientSpec> ingredients) {
        if (!isCuttingBoardRecipe(recipe)) return ingredients == null ? List.of() : ingredients;
        if (ingredients == null || ingredients.isEmpty()) return List.of();
        return ingredients.stream().filter(spec -> spec != null && !spec.isEmpty()).toList();
    }

    /** 砧板输入和耐久工具都进入递归图；执行阶段仍按实际耐久消耗结算。 */
    public static List<IngredientSpec> cuttingBoardGraphIngredients(List<IngredientSpec> specs) {
        if (specs == null || specs.isEmpty()) return List.of();
        return specs.stream().filter(spec -> spec != null && !spec.isEmpty()).toList();
    }

    @Nullable
    public static Ingredient getCuttingBoardToolIngredient(Recipe<?> recipe) {
        if (!isCuttingBoardRecipe(recipe)) return null;
        return Reflect.call(Reflect.methodHandle(recipe.getClass(), "getTool"), recipe)
                instanceof Ingredient ingredient && !ingredient.isEmpty() ? ingredient : null;
    }
}
