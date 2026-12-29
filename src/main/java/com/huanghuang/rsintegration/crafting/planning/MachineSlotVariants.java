package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;

/** 只枚举能成为同一实物堆叠的身份；试选和回退由搜索帧负责。 */
public final class MachineSlotVariants {
    private MachineSlotVariants() {}

    /** 单次加工只取一个物品，缺料草稿不可能把不同堆叠混入同一机器槽。 */
    static boolean singleUnitSlot(RecipeNode recipe, long batches) {
        if (batches != 1 || recipe.inputs().size() != 1 || recipe.hasInputTransitions()) return false;
        var input = recipe.inputs().get(0);
        return input.slotBinding() != null && input.count() == 1 && input.patternBoundary() == null;
    }

    static List<MaterialRef> collect(ImmutableRecipeGraph graph, IngredientRef ingredient,
                                     Stream<MaterialRef> stocked, ToLongFunction<MaterialRef> stock,
                                     Runnable checkpoint) {
        Set<MaterialRef> possible = new LinkedHashSet<>();
        Set<ResourceLocation> visited = new HashSet<>();
        var order = new LinkedHashMap<ResourceLocation, Integer>();
        for (MaterialRef template : ingredient.alternatives()) {
            checkpoint.run();
            order.putIfAbsent(template.resourceId(), order.size());
            addIfExact(possible, template, ingredient);
            if (!ingredient.recursive() || !visited.add(template.itemId())) continue;
            for (MaterialRef output : PlanningLookupCache.outputVariants(graph, template.itemId())) {
                checkpoint.run();
                addIfExact(possible, output, ingredient);
            }
        }
        stocked.forEach(material -> {
            checkpoint.run();
            addIfExact(possible, material, ingredient);
        });
        List<MaterialRef> ordered = new ArrayList<>(possible);
        ordered.sort((left, right) -> {
            checkpoint.run();
            int byStock = Long.compare(stock.applyAsLong(right), stock.applyAsLong(left));
            if (byStock != 0) return byStock;
            int byAlternative = Integer.compare(order.get(left.resourceId()), order.get(right.resourceId()));
            return byAlternative == 0 ? left.nbt().compareTo(right.nbt()) : byAlternative;
        });
        return ordered;
    }

    private static void addIfExact(Set<MaterialRef> possible, MaterialRef material, IngredientRef ingredient) {
        if (material.runtimeNbt() || material.constrainedNbt()) return;
        if (!ingredient.mixedModes()) {
            if (ingredient.nbtMatchMode() == NbtMatchMode.EXACT
                    ? ingredient.alternatives().contains(material)
                    : ImmutableRecipeGraphProjector.matchesIngredient(material, ingredient)) possible.add(material);
            return;
        }
        for (int i = 0; i < ingredient.alternatives().size(); i++) {
            MaterialRef expected = ingredient.alternatives().get(i);
            NbtMatchMode mode = ingredient.modeAt(i);
            if (mode == NbtMatchMode.EXACT ? material.equals(expected)
                    : ImmutableRecipeGraphProjector.matchesAlternative(material, expected, mode)) {
                possible.add(material);
                return;
            }
        }
    }
}
