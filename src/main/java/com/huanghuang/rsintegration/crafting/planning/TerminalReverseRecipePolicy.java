package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Set;

/** 识别终端和中间配方把产物等量换回自身原料的闭环。 */
final class TerminalReverseRecipePolicy {
    private final MaterialRef input;
    private final MaterialRef terminal;
    private final List<RecipeNode> terminalRecipes;

    private TerminalReverseRecipePolicy(MaterialRef input, MaterialRef terminal, List<RecipeNode> terminalRecipes) {
        this.input = input;
        this.terminal = terminal;
        this.terminalRecipes = terminalRecipes;
    }

    @Nullable
    static TerminalReverseRecipePolicy forOrder(ImmutableRecipeGraph graph, List<IngredientRef> roots,
            Set<MaterialRef> activeOutputs) {
        if (roots.size() != 1 || activeOutputs.size() != 1 || !simple(roots.get(0))) return null;
        var input = roots.get(0).alternatives().get(0);
        var terminal = activeOutputs.iterator().next();
        if (terminal.equals(input) || !plain(terminal)) return null;
        return new TerminalReverseRecipePolicy(input, terminal,
                graph.recipesByOutput().getOrDefault(terminal, List.of()));
    }

    boolean rejects(RecipeNode recipe, Runnable check) {
        if (!recipe.output().equals(input)) return false;
        long terminalCost = conversionInput(recipe, terminal, check);
        if (terminalCost == 0L) return false;
        for (RecipeNode forward : terminalRecipes) {
            check.run();
            if (forward.output().equals(terminal) && forward.outputCount() == terminalCost
                    && conversionInput(forward, input, check) == recipe.outputCount()) return true;
        }
        return false;
    }

    static boolean reverses(RecipeNode recipe, RecipeNode consumer, Runnable check) {
        if (!plain(recipe.output()) || !plain(consumer.output())) return false;
        return conversionInput(recipe, consumer.output(), check) == consumer.outputCount()
                && conversionInput(consumer, recipe.output(), check) == recipe.outputCount();
    }

    private static long conversionInput(RecipeNode recipe, MaterialRef input, Runnable check) {
        if (recipe.dynamicIdentityTargetable() || recipe.outputNbtCopy() != null
                || recipe.hasFluidOutputs() || !recipe.magicCosts().isEmpty()
                || recipe.guaranteedOutputs().size() != 1) return 0L;
        // 原版方块配方有九个独立同材槽；只有全部端口等价才能归并为单输入。
        for (IngredientRef port : recipe.inputs()) {
            check.run();
            if (!simple(port) || !port.alternatives().get(0).equals(input)) return 0L;
        }
        var inputs = PureDemandNormalizer.mergeEquivalent(recipe.inputs());
        return inputs.size() == 1 ? inputs.get(0).count() : 0L;
    }

    private static boolean simple(IngredientRef input) {
        return input.transition() == null && DeterministicRecipePlanner.supported(input)
                && plain(input.alternatives().get(0));
    }

    private static boolean plain(MaterialRef material) {
        return material.isItem() && material.nbt().isEmpty() && !material.runtimeNbt() && !material.constrainedNbt();
    }
}
