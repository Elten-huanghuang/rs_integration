package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class BiomancyRecipeHandler extends SimpleModRecipeHandler {

    enum Kind {
        DIGESTER("DigestingRecipe"),
        BIO_LAB("BioBrewingRecipe"),
        DECOMPOSER("DecomposingRecipe"),
        BIO_FORGE("BioForgingRecipe");

        private final String recipeClassName;

        Kind(String recipeClassName) {
            this.recipeClassName = recipeClassName;
        }
    }

    private final Kind kind;

    BiomancyRecipeHandler(String typeId, Kind kind) {
        super(ModType.byId(typeId));
        this.kind = kind;
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return matchesKind(recipe, kind);
    }

    static boolean matchesKind(Recipe<?> recipe, Kind kind) {
        return Reflect.forName("com.github.elenterius.biomancy.crafting.recipe." + kind.recipeClassName)
                .map(c -> c.isInstance(recipe)).orElse(false);
    }

    @Override public boolean preferHandlerIngredients() { return true; }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (kind == Kind.DECOMPOSER) {
            if (call(recipe, "getOutputs") instanceof List<?> list) {
                for (Object output : list) {
                    ItemStack guaranteed = guaranteedOutput(output);
                    if (!guaranteed.isEmpty()) return guaranteed;
                }
            }
            return ItemStack.EMPTY;
        }
        return recipe.getResultItem(access).copy();
    }

    static ItemStack guaranteedOutput(Object output) {
        Object range = call(output, "getCountRange");
        if (range == null) return ItemStack.EMPTY;
        Object minimum = switch (range.getClass().getSimpleName()) {
            case "ConstantValue" -> call(range, "value");
            case "UniformRange" -> call(range, "min");
            default -> null;
        };
        if (!(minimum instanceof Number number) || number.intValue() <= 0) return ItemStack.EMPTY;
        return call(output, "getItemStack") instanceof ItemStack stack && !stack.isEmpty()
                ? stack.copyWithCount(number.intValue()) : ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<IngredientSpec> ingredients = new ArrayList<>();
        switch (kind) {
            case DIGESTER -> addIngredient(ingredients, call(recipe, "getIngredient"), 1);
            case BIO_LAB, BIO_FORGE -> {
                if (call(recipe, "getIngredientQuantities") instanceof Iterable<?> values) {
                    for (Object value : values) addIngredientStack(ingredients, value);
                }
                if (kind == Kind.BIO_LAB) {
                    Object reactant = call(recipe, "getReactant");
                    if (reactant instanceof Ingredient ingredient) addIngredient(ingredients, ingredient, 1);
                    else if (reactant != null) addIngredientStack(ingredients, reactant);
                }
            }
            case DECOMPOSER -> addIngredientStack(ingredients, call(recipe, "getIngredientQuantity"));
        }
        return ingredients.isEmpty() ? null : List.copyOf(ingredients);
    }

    @Override public boolean hasDeterministicPrimaryOutput(Recipe<?> recipe) { return kind != Kind.DECOMPOSER; }

    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        // 分解产物取决于随机轮次；点选按操作次数执行，不先承诺固定产量。
        return kind == Kind.DECOMPOSER ? TerminalMode.ATTEMPTS : null;
    }

    @Override
    public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) {
        return kind == Kind.BIO_LAB || kind == Kind.BIO_FORGE
                || kind == Kind.DIGESTER && recipe.getClass().getSimpleName().equals("StaticDigestingRecipe");
    }

    @Override
    public int terminalBatchLimit(Recipe<?> recipe) {
        return usesFrozenTerminalPrefix(recipe) ? 1 : Integer.MAX_VALUE;
    }

    @Nullable
    @Override
    public FrozenTerminalPlan freezeTerminal(Recipe<?> recipe, ServerPlayer player,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position, int operations,
            List<ScaledIngredientSpec> inputs, Map<StackKey, Long> available) {
        return usesFrozenTerminalPrefix(recipe) ? BiomancyTerminalPlanning.freeze(player, recipe, modType(),
                dimension, position, operations, inputs, available) : null;
    }

    private static void addIngredientStack(List<IngredientSpec> result, @Nullable Object value) {
        if (value == null) return;
        Object count = call(value, "count");
        addIngredient(result, call(value, "ingredient"), count instanceof Number number ? number.intValue() : 1);
    }

    private static void addIngredient(List<IngredientSpec> result, @Nullable Object value, int count) {
        if (value instanceof Ingredient ingredient && !ingredient.isEmpty() && count > 0) {
            result.add(new IngredientSpec(ingredient, count));
        }
    }

    @Nullable
    private static Object call(@Nullable Object receiver, String methodName) {
        return receiver == null ? null : Reflect.call(Reflect.methodHandle(receiver.getClass(), methodName), receiver);
    }
}
