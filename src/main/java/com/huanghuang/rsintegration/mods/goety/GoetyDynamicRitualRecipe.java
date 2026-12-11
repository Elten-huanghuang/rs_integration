package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.registries.ForgeRegistries;
import com.huanghuang.rsintegration.reflection.probes.GoetyReflection;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Goety 附魔仪式的 JSON 只声明书，实际产物等级由中心物品决定。 */
public final class GoetyDynamicRitualRecipe {
    private GoetyDynamicRitualRecipe() {}

    static void registerTargets() {
        DynamicTargetRecipeProvider.register(GoetyDynamicRitualRecipe::isSupported,
                (recipe, output, level, base) -> GoetyDynamicRitualRecipe.freezeTarget(recipe, output, level),
                (recipe, registries, shown, carried) -> displayVariants(recipe));
    }

    private static List<DynamicTargetRecipeProvider.Variant> displayVariants(Recipe<?> recipe) {
        Enchantment enchantment = enchantment(recipe);
        if (enchantment == null) return List.of();
        int max = enchantment.getMaxLevel();
        if (max > 64) throw new DynamicTargetRecipeProvider.FreezeLimit();
        var variants = new ArrayList<DynamicTargetRecipeProvider.Variant>();
        for (int level = 1; level <= max; level++) {
            variants.add(new DynamicTargetRecipeProvider.Variant(buildOutput(enchantment, level)));
        }
        return List.copyOf(variants);
    }

    @Nullable
    private static DynamicTargetRecipeProvider.Target freezeTarget(
            Recipe<?> recipe, @Nullable ItemStack requested, @Nullable ServerLevel level) {
        ItemStack target = validatedOutput(recipe, requested);
        if (target.isEmpty()) return null;
        List<IngredientSpec> terminalInputs = buildMaterials(recipe, target);
        List<RecipeNode> candidates = level == null ? List.of() : freezePredecessors(recipe, target);
        return terminalInputs.isEmpty() || candidates == null ? null
                : new DynamicTargetRecipeProvider.Target(target, terminalInputs, candidates);
    }

    @Nullable
    private static List<RecipeNode> freezePredecessors(Recipe<?> recipe, ItemStack target) {
        return freezePredecessors(recipe, enchantment(recipe), target);
    }

    @Nullable
    static List<RecipeNode> freezePredecessors(Recipe<?> recipe, Enchantment enchantment, ItemStack target) {
        int level = inferTargetLevel(enchantment, target);
        // 避免异常的自定义附魔等级让主线程扫描无界；较大的合法目标走明确的预算诊断。
        if (level > 64) throw new DynamicTargetRecipeProvider.FreezeLimit();
        var type = recipe.getType() == null ? null : ForgeRegistries.RECIPE_TYPES.getKey(recipe.getType());
        if (type == null) type = new ResourceLocation("goety", "ritual");
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        List<RecipeNode> nodes = new ArrayList<>();
        for (int current = 1; current < level; current++) {
            budget.checkpoint();
            ItemStack output = buildOutput(enchantment, current);
            List<IngredientSpec> inputs = materialsWithCentre(recipe, buildInput(enchantment, current, output));
            RecipeNode node = ImmutableRecipeGraphProjector.projectRecipe(recipe, output, inputs, "goety", type);
            if (node == null) return null;
            nodes.add(node.withBoundExecutionOutput());
        }
        budget.checkpoint();
        return List.copyOf(nodes);
    }

    public static boolean isSupported(@Nullable Recipe<?> recipe) {
        if (recipe == null || !"com.Polarice3.Goety.common.crafting.RitualRecipe".equals(recipe.getClass().getName())) return false;
        Object ritual = Reflect.invoke(recipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        boolean enchantRitual = ritual != null
                && ((GoetyReflection.enchantItemRitualClass != null
                    && GoetyReflection.enchantItemRitualClass.isInstance(ritual))
                    || ritual.getClass().getName().endsWith("EnchantItemRitual"));
        if (!enchantRitual) return false;
        return Reflect.invoke(recipe, GoetyReflection.M_GET_ENCHANTMENT)
                .map(Enchantment.class::isInstance).orElse(false);
    }

    /** 未指定具体产物时按一级处理。 */
    public static int inferTargetLevel(Recipe<?> recipe, @Nullable ItemStack requestedOutput) {
        if (!isSupported(recipe)) return 0;
        return inferTargetLevel(enchantment(recipe), requestedOutput);
    }

    static int inferTargetLevel(Enchantment enchantment, @Nullable ItemStack requestedOutput) {
        if (enchantment == null) return 0;
        if (requestedOutput == null || requestedOutput.isEmpty()) return 1;
        if (!requestedOutput.is(Items.ENCHANTED_BOOK)) return 0;
        int level = EnchantmentHelper.getEnchantments(requestedOutput)
                .getOrDefault(enchantment, 0);
        return level >= 1 && level <= enchantment.getMaxLevel() ? level : 0;
    }

    public static ItemStack buildOutput(Recipe<?> recipe, int level) {
        if (!isSupported(recipe)) return ItemStack.EMPTY;
        return buildOutput(enchantment(recipe), level);
    }

    static ItemStack buildOutput(Enchantment enchantment, int level) {
        if (enchantment == null) return ItemStack.EMPTY;
        if (level < 1 || level > enchantment.getMaxLevel()) return ItemStack.EMPTY;
        return EnchantedBookItem.createForEnchantment(new EnchantmentInstance(enchantment, level));
    }

    public static ItemStack buildInput(Recipe<?> recipe, int level,
                                       @Nullable ItemStack requestedOutput) {
        if (!isSupported(recipe) || level < 1) return ItemStack.EMPTY;
        return buildInput(enchantment(recipe), level, requestedOutput);
    }

    static ItemStack buildInput(Enchantment enchantment, int level,
                                @Nullable ItemStack requestedOutput) {
        if (enchantment == null || level < 1) return ItemStack.EMPTY;
        if (level == 1) return new ItemStack(Items.BOOK);
        if (requestedOutput == null || requestedOutput.isEmpty()
                || !requestedOutput.is(Items.ENCHANTED_BOOK)) return ItemStack.EMPTY;
        Map<Enchantment, Integer> enchantments = EnchantmentHelper.getEnchantments(requestedOutput);
        if (enchantments.getOrDefault(enchantment, 0) != level) return ItemStack.EMPTY;
        enchantments.put(enchantment, level - 1);
        ItemStack input = new ItemStack(Items.ENCHANTED_BOOK);
        EnchantmentHelper.setEnchantments(enchantments, input);
        return input;
    }

    public static ItemStack validatedOutput(Recipe<?> recipe, @Nullable ItemStack requestedOutput) {
        int level = inferTargetLevel(recipe, requestedOutput);
        if (level == 0) return ItemStack.EMPTY;
        ItemStack canonical = buildOutput(recipe, level);
        if (requestedOutput == null || requestedOutput.isEmpty()) return canonical;
        // 只接受仪式可保证的标准产物；客户端附加的名称、描述或附魔不能参与兑现。
        return ItemStack.isSameItemSameTags(canonical, requestedOutput)
                ? canonical : ItemStack.EMPTY;
    }

    /** 同一配方可满足不同等级的精确需求。 */
    public static ItemStack matchingOutput(Recipe<?> recipe, Ingredient demand) {
        if (!isSupported(recipe) || demand == null || demand.isEmpty()) return ItemStack.EMPTY;
        return matchingOutput(enchantment(recipe), demand);
    }

    static ItemStack matchingOutput(Enchantment enchantment, Ingredient demand) {
        if (enchantment == null || demand == null || demand.isEmpty()) return ItemStack.EMPTY;
        for (ItemStack option : demand.getItems()) {
            int level = inferTargetLevel(enchantment, option);
            if (level == 0) continue;
            ItemStack canonical = buildOutput(enchantment, level);
            if (!canonical.isEmpty() && demand.test(canonical)) return canonical;
        }
        return ItemStack.EMPTY;
    }

    /** 中心物品排在第一槽，其余为底座配料。 */
    public static List<IngredientSpec> buildMaterials(Recipe<?> recipe,
                                                       @Nullable ItemStack requestedOutput) {
        if (!isSupported(recipe)) return List.of();
        int level = inferTargetLevel(recipe, requestedOutput);
        ItemStack centre = buildInput(recipe, level, requestedOutput);
        return materialsWithCentre(recipe, centre);
    }

    private static List<IngredientSpec> materialsWithCentre(Recipe<?> recipe, ItemStack centre) {
        if (centre.isEmpty()) return List.of();
        List<IngredientSpec> specs = new ArrayList<>();
        specs.add(new IngredientSpec(StrictNBTIngredient.of(centre), 1, DemandRole.CONSUMED));
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) specs.add(new IngredientSpec(ingredient, 1, DemandRole.CONSUMED));
        }
        return List.copyOf(specs);
    }

    public static Ingredient activationIngredient(Recipe<?> recipe,
                                                   @Nullable ItemStack requestedOutput) {
        if (!isSupported(recipe)) return Ingredient.EMPTY;
        int level = inferTargetLevel(recipe, requestedOutput);
        ItemStack centre = buildInput(recipe, level, requestedOutput);
        return centre.isEmpty() ? Ingredient.EMPTY : StrictNBTIngredient.of(centre);
    }

    private static Enchantment enchantment(Recipe<?> recipe) {
        return Reflect.<Enchantment>invoke(recipe, GoetyReflection.M_GET_ENCHANTMENT).orElse(null);
    }
}
