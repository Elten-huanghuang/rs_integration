package com.huanghuang.rsintegration.mods.isscsw;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.crafting.CompoundIngredient;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

final class IssCswRecipeHandler extends SimpleModRecipeHandler {
    public static final String SPELL_FORGE_TYPE = "iss_csw_spell_forge";
    static final String RECIPE_CLASS = "org.xszb.interlace_spellweaves.recipe.SpellMixRecipe";

    IssCswRecipeHandler() {
        super(ModType.byId(SPELL_FORGE_TYPE));
    }

    @Override public boolean canHandle(Recipe<?> recipe) { return recipe.getClass().getName().equals(RECIPE_CLASS); }
    @Override public boolean preferHandlerIngredients() { return true; }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return callItemStackMethod(recipe, "getResult");
    }

    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        Class<?> cls = recipe.getClass();
        if (!(Reflect.read(Reflect.getterHandle(cls, "mainspell"), recipe) instanceof Ingredient main)
                || !(Reflect.read(Reflect.getterHandle(cls, "addition1"), recipe) instanceof Ingredient[] first)
                || first.length == 0
                || !(Reflect.read(Reflect.getterHandle(cls, "addition2"), recipe) instanceof Ingredient[] second)
                || second.length == 0) {
            return null;
        }
        return List.of(new IngredientSpec(normalizeIngredient(main), 1),
                new IngredientSpec(compound(first), 1),
                new IngredientSpec(compound(second), 1));
    }

    private static Ingredient compound(Ingredient[] alternatives) {
        return CompoundIngredient.of(Arrays.stream(alternatives)
                .map(IssCswRecipeHandler::normalizeIngredient)
                .toArray(Ingredient[]::new));
    }

    /** Give ISS CSW's SpellScrollIngredient real display values while retaining its spell-aware matcher. */
    static Ingredient normalizeIngredient(Ingredient original) {
        if (!original.isEmpty() || original.getItems().length == 0) return original;
        ItemStack[] displays = Arrays.stream(original.getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .map(ItemStack::copy)
                .toArray(ItemStack[]::new);
        return displays.length == 0 ? original : new DelegatingDisplayIngredient(original, displays);
    }

    private static final class DelegatingDisplayIngredient extends Ingredient {
        private final Ingredient delegate;

        private DelegatingDisplayIngredient(Ingredient delegate, ItemStack[] displays) {
            super(Stream.of(displays).map(ItemValue::new));
            this.delegate = delegate;
        }

        @Override
        public boolean test(@Nullable ItemStack stack) {
            if (stack == null) return false;
            try {
                return delegate.test(stack);
            } catch (RuntimeException ignored) {
                // Guard against ISS CSW dereferencing a missing spell container on tagless scrolls.
                return false;
            }
        }
    }
}
