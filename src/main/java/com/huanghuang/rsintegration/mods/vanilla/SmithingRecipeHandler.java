package com.huanghuang.rsintegration.mods.vanilla;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.batch.VanillaSmithingSupport;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.server.ServerLifecycleHooks;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.SimpleContainer;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.common.crafting.CompoundIngredient;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class SmithingRecipeHandler implements ModRecipeHandler {

    public static void registerTrimTargets() {
        var handler = new SmithingRecipeHandler();
        DynamicTargetRecipeProvider.register(SmithingTrimRecipe.class::isInstance, handler::freezeTrim,
                (recipe, registries, outputs, carried) ->
                        handler.trimVariants((SmithingTrimRecipe) recipe, registries, carried));
    }

    List<DynamicTargetRecipeProvider.Variant> trimVariants(SmithingTrimRecipe recipe,
            RegistryAccess registries, List<ItemStack> carried) {
        var slots = getIngredients(recipe);
        if (slots == null || slots.size() != 3) return List.of();
        var bases = new LinkedHashMap<StackKey, ItemStack>();
        for (ItemStack stack : carried) {
            if (recipe.isBaseIngredient(stack)) bases.putIfAbsent(StackKey.of(stack, true), stack);
        }
        for (ItemStack stack : slots.get(1).ingredient().getItems()) {
            bases.putIfAbsent(StackKey.of(stack, true), stack);
        }
        var templates = slots.get(0).ingredient().getItems();
        var additions = slots.get(2).ingredient().getItems();
        if (!bases.isEmpty() && (long) bases.size() * templates.length * additions.length > 8_192) {
            throw new DynamicTargetRecipeProvider.FreezeLimit();
        }
        var result = new ArrayList<DynamicTargetRecipeProvider.Variant>();
        for (ItemStack base : bases.values()) {
            for (ItemStack template : templates) {
                for (ItemStack addition : additions) {
                    ItemStack output = assembleTrim(recipe, template, base, addition, registries);
                    if (!output.isEmpty()) result.add(new DynamicTargetRecipeProvider.Variant(base.copyWithCount(1), output));
                }
            }
        }
        return List.copyOf(result);
    }

    @Nullable
    private DynamicTargetRecipeProvider.Target freezeTrim(
            Recipe<?> recipe, @Nullable ItemStack requested, @Nullable ServerLevel level, @Nullable ItemStack base) {
        var trim = (SmithingTrimRecipe) recipe;
        boolean exactTarget = requested != null && !requested.isEmpty()
                && requested.getTagElement("Trim") != null;
        if (!exactTarget && (base == null || base.isEmpty())) return null;
        // 显式底材优先。点击成品时可以反推出尚未镶饰的底材。
        ItemStack source = base == null || base.isEmpty() ? requested.copyWithCount(1) : base.copyWithCount(1);
        if (base == null || base.isEmpty()) source.removeTagKey("Trim");
        if (!trim.isBaseIngredient(source)) return null;
        var server = level == null ? ServerLifecycleHooks.getCurrentServer() : level.getServer();
        if (server == null) return null;
        return freezeTrimInputs(trim, source, exactTarget ? requested : null, server.registryAccess());
    }

    @Nullable
    DynamicTargetRecipeProvider.Target freezeTrimInputs(SmithingTrimRecipe recipe, ItemStack source,
            @Nullable ItemStack requested, RegistryAccess registries) {
        var slots = getIngredients(recipe);
        if (slots == null || slots.size() != 3 || !recipe.isBaseIngredient(source)) return null;
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        var templates = new LinkedHashSet<StackKey>();
        var additions = new LinkedHashSet<StackKey>();
        ItemStack selected = requested;
        for (ItemStack template : slots.get(0).ingredient().getItems()) {
            for (ItemStack addition : slots.get(2).ingredient().getItems()) {
                budget.checkpoint();
                ItemStack produced = assembleTrim(recipe, template, source, addition, registries);
                if (produced.isEmpty()) continue;
                if (selected == null) selected = produced;
                if (!ItemStack.isSameItemSameTags(produced, selected)) continue;
                // 原版模板只决定图案，添加物只决定材料，匹配到同一成品的选择可独立使用。
                templates.add(StackKey.of(template, true));
                additions.add(StackKey.of(addition, true));
            }
        }
        if (templates.isEmpty()) return null;
        return new DynamicTargetRecipeProvider.Target(selected.copyWithCount(1), List.of(
                new IngredientSpec(exactAlternatives(templates), 1),
                new IngredientSpec(StrictNBTIngredient.of(source.copyWithCount(1)), 1),
                new IngredientSpec(exactAlternatives(additions), 1)), List.of());
    }

    private static ItemStack assembleTrim(SmithingTrimRecipe recipe, ItemStack template, ItemStack base,
                                          ItemStack addition, RegistryAccess registries) {
        return recipe.assemble(new SimpleContainer(template.copyWithCount(1), base.copyWithCount(1),
                addition.copyWithCount(1)), registries);
    }

    static ItemStack assembleSelectedTrim(SmithingTrimRecipe recipe, List<ItemStack> extracted,
                                          RegistryAccess registries, @Nullable ItemStack target, int operations) {
        if (target == null || target.isEmpty() || extracted.size() != 3 || operations <= 0) return ItemStack.EMPTY;
        ItemStack template = extracted.get(0);
        ItemStack base = extracted.get(1);
        ItemStack addition = extracted.get(2);
        if (template.getCount() != operations || base.getCount() != operations || addition.getCount() != operations
                || !recipe.isTemplateIngredient(template) || !recipe.isBaseIngredient(base)
                || !recipe.isAdditionIngredient(addition)) return ItemStack.EMPTY;
        var actual = assembleTrim(recipe, template, base, addition, registries);
        return ItemStack.isSameItemSameTags(actual, target) ? actual : ItemStack.EMPTY;
    }

    private static Ingredient exactAlternatives(LinkedHashSet<StackKey> options) {
        Ingredient[] variants = options.stream().map(StackKey::toStack)
                .map(StrictNBTIngredient::of).toArray(Ingredient[]::new);
        return variants.length == 1 ? variants[0] : CompoundIngredient.of(variants);
    }

    // 保持旧入口兼容；升级配方的底材、锁和组装规则由核心共用实现维护。
    @Nullable
    public static DynamicTargetRecipeProvider.Target freezeTransformInputs(SmithingTransformRecipe recipe,
            ItemStack base, @Nullable ItemStack requested, Map<String, ItemStack> locks, RegistryAccess registries) {
        return VanillaSmithingSupport.freezeTransformInputs(recipe, base, requested, locks, registries);
    }

    @Override
    public ModType modType() { return ModType.byId("smithing"); }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return recipe instanceof SmithingTransformRecipe
                || recipe instanceof SmithingTrimRecipe;
    }

    @Override
    public int claimPriority() {
        return CLAIM_PRIORITY_VANILLA_FAMILY;
    }

    /**
     * 锻造有固定的模板、底材、添加物槽序；CraftTweaker 的通用配料列表不保证这个顺序。
     */
    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return recipe.getResultItem(access);
    }

    @Override
    public boolean useClickedPrimaryOutput(Recipe<?> recipe, ItemStack declared, ItemStack clicked) {
        return clicked.hasTag() || ModRecipeHandler.super.useClickedPrimaryOutput(recipe, declared, clicked);
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        return recipe instanceof SmithingTransformRecipe || recipe instanceof SmithingTrimRecipe;
    }

    @Override
    public boolean supportsBackgroundPlanning(Recipe<?> recipe) {
        // 升级配方复制底材标签，求解前可以从快照绑定成品。
        // 纹饰则由 registerTrimTargets 按底材和纹样冻结。
        return recipe instanceof SmithingTransformRecipe && ModRecipeHandler.super.supportsBackgroundPlanning(recipe);
    }

    @Override
    public Integer getPrimaryOutputNbtSourceInput(Recipe<?> recipe) {
        return recipe.getClass() == SmithingTransformRecipe.class ? 1 : null;
    }

    public static ItemStack selectAvailableBase(SmithingTransformRecipe recipe,
                                                Map<StackKey, ? extends Number> available,
                                                int needed) {
        return VanillaSmithingSupport.selectAvailableBase(recipe, available, needed);
    }

    public static ItemStack assembleTransform(SmithingTransformRecipe recipe,
                                              List<ItemStack> extracted,
                                              RegistryAccess access) {
        return VanillaSmithingSupport.assembleTransform(recipe, extracted, access);
    }

    public static ItemStack assembleWithBase(SmithingTransformRecipe recipe,
                                             ItemStack base, RegistryAccess access) {
        return VanillaSmithingSupport.assembleWithBase(recipe, base, access);
    }

    public static List<IngredientSpec> requireExactBase(SmithingTransformRecipe recipe,
                                                        List<IngredientSpec> specs,
                                                        @Nullable ItemStack base) {
        return VanillaSmithingSupport.requireExactBase(recipe, specs, base);
    }

    /** 先验证锁，再按显式底材和成品标签收窄同一槽位。 */
    @Nullable
    public static List<IngredientSpec> requireExecutionBase(SmithingTransformRecipe recipe,
            List<IngredientSpec> specs, @Nullable ItemStack base, @Nullable ItemStack output) {
        return VanillaSmithingSupport.requireExecutionBase(recipe, specs, base, output);
    }

    public static List<ScaledIngredientSpec> requireExactScaledBase(
            SmithingTransformRecipe recipe, List<ScaledIngredientSpec> specs,
            @Nullable ItemStack base) {
        return VanillaSmithingSupport.requireExactScaledBase(recipe, specs, base);
    }

    /**
     * 升级成品继承底材标签；下游指定了标签时，底材也必须满足同一标签。
     */
    public static List<IngredientSpec> requireDemandedOutputTag(
            SmithingTransformRecipe recipe, List<IngredientSpec> specs,
            @Nullable ItemStack demandedOutput) {
        return VanillaSmithingSupport.requireDemandedOutputTag(recipe, specs, demandedOutput);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        return VanillaSmithingSupport.extractIngredients(recipe);
    }
}
