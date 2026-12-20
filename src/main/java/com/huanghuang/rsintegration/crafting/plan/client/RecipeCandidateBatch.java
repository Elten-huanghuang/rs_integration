package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only comparison. Only the server-selected route has an actual material allocation. */
record RecipeCandidateBatch(long batches, long output, long surplus, boolean estimate, List<Input> inputs) {
    record Input(ItemStack stack, long quantity, DemandRole role, int variants) {}
    private record Port(IngredientKey key, DemandRole role) {}

    /** Include other consumers of the same producer, but never add stock edges to its workload. */
    static long demand(PlanTreeNode root, PlanTreeNode selected) {
        if (selected.step == null) return Math.max(0, selected.missingCount);
        if (selected.depth == 0) return selected.amount;
        return Math.max(selected.amount, producerDemand(root, selected));
    }

    private static long producerDemand(PlanTreeNode n, PlanTreeNode selected) {
        long count = 0;
        if (!n.cycle && n.step != null && selected.key.equals(n.key)
                && (n.step == selected.step || !Collections.disjoint(n.producerNodeIds, selected.producerNodeIds))) {
            count = n.amount;
        }
        for (PlanTreeNode child : n.children) {
            count = SaturatingLongMath.add(count, producerDemand(child, selected));
        }
        return count;
    }

    static RecipeCandidateBatch current(PlanTreeNode selected, long demand) {
        PlanStep step = selected.step;
        Map<Port, Long> counts = new LinkedHashMap<>();
        if (!selected.children.isEmpty() && !selected.viewTruncated) {
            for (PlanTreeNode child : selected.children) {
                counts.merge(new Port(child.key, child.demandRole), child.amount, SaturatingLongMath::add);
            }
        } else if (step.traceInputs() != null) {
            for (var input : step.traceInputs()) {
                counts.merge(new Port(IngredientKey.of(input.material()), input.role()), input.quantity(), SaturatingLongMath::add);
            }
        } else {
            for (int i = 0; i < step.inputs().size(); i++) {
                ItemStack stack = step.inputs().get(i);
                if (!stack.isEmpty()) counts.merge(new Port(IngredientKey.of(stack), step.inputRole(i)),
                        step.totalInputCount(i, step.batches()), SaturatingLongMath::add);
            }
        }
        List<Input> inputs = new ArrayList<>(counts.size());
        counts.forEach((port, qty) -> inputs.add(new Input(port.key().stack(1), qty, port.role(), 1)));
        long output = selected.productionAmount > 0 ? selected.productionAmount : step.totalOutputCount();
        return new RecipeCandidateBatch(step.batches(), output, Math.max(0L, output - demand), false, List.copyOf(inputs));
    }

    /**
     * Root switches keep the repeat count. Intermediate switches round up to meet the requested
     * quantity. Nonstandard recipes may have catalysts, fuel, or by-products unknown to this client.
     */
    static boolean supports(Recipe<?> recipe) {
        return recipe.getClass() == ShapedRecipe.class || recipe.getClass() == ShapelessRecipe.class
                || recipe.getClass() == StonecutterRecipe.class;
    }

    @Nullable
    static RecipeCandidateBatch estimate(PlanTreeNode selected, long demand, Recipe<?> recipe, ItemStack output) {
        if (!supports(recipe)) return null;
        if (output.isEmpty() || !selected.key.equals(IngredientKey.of(output))) return null;
        boolean root = selected.depth == 0 && selected.step != null;
        long batches = root ? selected.step.batches() : SaturatingLongMath.ceilDiv(demand, output.getCount());
        if (batches <= 0) return null;
        Map<IngredientKey, Long> counts = new LinkedHashMap<>();
        List<Input> inputs = new ArrayList<>();
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient.isEmpty()) continue;
            ItemStack[] items = ingredient.getItems();
            if (items.length == 0 || items[0].isEmpty() || items[0].getCount() != 1) return null;
            if (items.length == 1) counts.merge(IngredientKey.of(items[0]), batches, SaturatingLongMath::add);
            else inputs.add(new Input(items[0].copyWithCount(1), batches, DemandRole.CONSUMED, items.length));
        }
        counts.forEach((key, qty) -> inputs.add(new Input(key.stack(1), qty, DemandRole.CONSUMED, 1)));
        if (inputs.isEmpty()) return null;
        long total = SaturatingLongMath.multiply(batches, output.getCount());
        return new RecipeCandidateBatch(batches, total, root ? 0 : Math.max(0L, total - demand), true, List.copyOf(inputs));
    }
}
