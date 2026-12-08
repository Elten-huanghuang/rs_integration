package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.Map;

final class CraftingInputTransitions {
    private CraftingInputTransitions() {}

    @Nullable
    static IngredientRef project(CraftingRecipe recipe, int slot, IngredientSpec spec) {
        DemandRole role = spec.role();
        if (role == DemandRole.DURABILITY) {
            if (!CraftingGridOperations.hasFixedWear(recipe, slot, spec)) return null;
            return projectFixedWear(spec, CraftingGridOperations.wearReturnsAtLimit(recipe), false);
        }
        if (role == DemandRole.TRANSFORMED || role == DemandRole.CONTAINER_RETURNING) {
            ItemStack replacement = CraftingGridOperations.fixedInputReplacement(recipe, slot);
            if (replacement != null && spec.count() == 1) {
                var remainder = replacement.isEmpty() ? null : new FrozenInputTransition.Remainder(
                        ImmutableRecipeGraphProjector.material(replacement, true), replacement.getCount());
                IngredientRef input = ImmutableRecipeGraphProjector.projectIngredient(
                        spec.ingredient(), 1, DemandRole.TRANSFORMED);
                return input == null ? null : input.withTransition(
                        new FrozenInputTransition.Replace(remainder), DemandRole.TRANSFORMED);
            }
            if (KubeJsCraftingSemantics.isKubeJsRecipe(recipe)) return null;
        }
        return ImmutableRecipeGraphProjector.projectIngredient(spec);
    }

    @Nullable
    static IngredientRef projectFixedWear(IngredientSpec spec, boolean returnsAtLimit, boolean requiresExactDamage) {
        if (spec.role() != DemandRole.DURABILITY || spec.count() != 1
                || spec.consumption().unitsPerOperation() > Integer.MAX_VALUE) return null;
        Map<ResourceLocation, Integer> maximumDamage = new LinkedHashMap<>();
        for (ItemStack candidate : spec.ingredient().getItems()) {
            if (candidate.isEmpty()) continue;
            if (candidate.getMaxDamage() <= 0 || candidate.hasTag() && candidate.getTag().getBoolean("Unbreakable")) {
                if (requiresExactDamage) continue;
                return null;
            }
            maximumDamage.put(BuiltInRegistries.ITEM.getKey(candidate.getItem()), candidate.getMaxDamage());
        }
        if (maximumDamage.isEmpty()) return null;
        IngredientRef input = ImmutableRecipeGraphProjector.projectIngredient(spec.ingredient(), 1, DemandRole.DURABILITY);
        return input == null ? null : input.withTransition(new FrozenInputTransition.Wear(
                spec.consumption().unitsPerOperation(), maximumDamage, returnsAtLimit, requiresExactDamage), DemandRole.DURABILITY);
    }
}
