package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;

/** 只枚举能成为同一实物堆叠的身份；试选和回退由搜索帧负责。 */
final class MachineSlotVariants {
    private MachineSlotVariants() {}

    static List<MaterialRef> collect(ImmutableRecipeGraph graph, IngredientRef ingredient,
                                     Stream<MaterialRef> stocked, ToLongFunction<MaterialRef> stock,
                                     Runnable checkpoint) {
        Set<MaterialRef> possible = new LinkedHashSet<>();
        Set<ResourceLocation> visited = new HashSet<>();
        for (MaterialRef template : ingredient.alternatives()) {
            checkpoint.run();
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
            return Long.compare(stock.applyAsLong(right), stock.applyAsLong(left));
        });
        return ordered;
    }

    private static void addIfExact(Set<MaterialRef> possible, MaterialRef material, IngredientRef ingredient) {
        if (!material.runtimeNbt() && !material.constrainedNbt()
                && ImmutableRecipeGraphProjector.matchesIngredient(material, ingredient)) {
            possible.add(material);
        }
    }
}
