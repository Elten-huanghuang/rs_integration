package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class EreAlchemyRecipeHandler extends AbstractRecipeHandler {

    static {
        registerRecipePrefixes(EreAlchemyRecipeHandler.class, "com.rekindled.embers.");
    }

    @Override public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) { return supportsIntermediateProjection(recipe); }
    @Override public ModType modType() { return ModType.byId(ModIds.ID_EMBERS_ALCHEMY); }
    @Override public int claimPriority() { return CLAIM_PRIORITY_MOD_FAMILY; }

    @Override
    public boolean supportsIntermediateProjection(Recipe<?> recipe) {
        // The tablet still needs the flat executor for locking and pedestal
        // placement, but its item/tablet inputs are stable graph dependencies.
        return true;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        // Guard against Embers recipes whose 'output' field is Either<ItemStack, Ingredient>.
        Object out = Reflect.read(Reflect.getterHandle(recipe.getClass(), "output"), recipe);
        return out instanceof ItemStack s && !s.isEmpty() ? s.copy() : ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        Class<?> cls = recipe.getClass();
        List<IngredientSpec> specs = new ArrayList<>();
        if (Reflect.read(Reflect.getterHandle(cls, "tablet"), recipe) instanceof Ingredient tablet && !tablet.isEmpty()) {
            specs.add(new IngredientSpec(tablet, 1));
        }
        if (Reflect.read(Reflect.getterHandle(cls, "inputs"), recipe) instanceof List<?> inputs) {
            for (Object o : inputs) {
                if (o instanceof Ingredient ing && !ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
            }
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override
    public List<IngredientSpec> getPlanningIngredients(
            Recipe<?> recipe, @Nullable ServerPlayer player, @Nullable List<IngredientSpec> ingredients) {
        return getPlanningIngredients(recipe, player, ingredients, false);
    }

    @SuppressWarnings("unchecked")
    public List<IngredientSpec> getPlanningIngredients(
            Recipe<?> recipe, @Nullable ServerPlayer player,
            @Nullable List<IngredientSpec> ingredients, boolean inferenceRequested) {
        if (ingredients == null) return List.of();
        if (player == null || ingredients.isEmpty()
                || ingredients.stream().anyMatch(spec -> spec.role() == DemandRole.CATALYST)) {
            return ingredients;
        }
        ServerLevel level = player.serverLevel();
        List<Ingredient> selected = new ArrayList<>();
        if (EreAlchemyDelegateMode.usesSeedCalculation(inferenceRequested)) {
            selected = EreAlchemyCalcDelegate.computeCode(recipe, level.getSeed());
        } else {
            // 未猜出的密码不能参与规划；首轮猜测的象征由推理代理单独预留。
            KnownCodeSavedData savedData = KnownCodeSavedData.get(level);
            savedData.setWorldSeed(level.getSeed());
            int[] code = savedData.getCode(recipe.getId().toString());
            Class<?> cls = recipe.getClass();
            List<Ingredient> aspects = Reflect.read(Reflect.getterHandle(cls, "aspects"), recipe) instanceof List<?> l
                    ? (List<Ingredient>) l : List.of();
            List<?> inputs = Reflect.read(Reflect.getterHandle(cls, "inputs"), recipe) instanceof List<?> l
                    ? l : List.of();
            if (code == null || code.length != inputs.size()) return ingredients;
            for (int index : code) {
                if (index < 0 || index >= aspects.size()) return ingredients;
                selected.add(aspects.get(index));
            }
        }
        List<IngredientSpec> planned = new ArrayList<>(ingredients);
        for (Ingredient aspect : selected) {
            planned.add(new IngredientSpec(aspect, 1, DemandRole.CATALYST));
        }
        return List.copyOf(planned);
    }
}
