package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 配方输入倍率、角色对齐和有界库存消耗，不读取玩家或世界状态。 */
public final class CraftIngredientPlanMath {
    private CraftIngredientPlanMath() {}

    public static List<IngredientSpec> extractPlanIngredientSpecs(CraftingRecipe recipe) {
        List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(recipe);
        return specs == null || specs.isEmpty()
                ? RecipeIngredients.extractCraftingIngredientSpecs(recipe)
                : specs;
    }

    /**
     * 提取允许进入递归合成图的材料。运行时工具仍由代理单独预留，避免缺失时
     * 被通用规划器当成普通材料自动制作。
     */
    @Nullable
    public static List<IngredientSpec> extractSingleOperationRecursiveIngredientSpecs(
            Object recipe) {
        List<IngredientSpec> ingredients = RecipeIngredients.extractIngredientSpecs(recipe);
        if (!(recipe instanceof Recipe<?> typedRecipe)) return ingredients;
        var handler = ModRecipeHandlers.claimFor(typedRecipe).winner();
        if (handler == null || ingredients == null) return ingredients;
        return handler.getRecursiveScaledIngredients(typedRecipe, ingredients.stream()
                        .map(spec -> ScaledIngredientSpec.of(spec, spec.count()))
                        .toList()).stream()
                .map(spec -> new IngredientSpec(spec.ingredient(),
                        SaturatingLongMath.clampToInt(spec.count()), spec.consumption()))
                .toList();
    }

    public static List<ScaledIngredientSpec> scaleIngredientSpecs(
            List<IngredientSpec> specs, long executions) {
        List<ScaledIngredientSpec> scaled = new ArrayList<>(specs.size());
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) continue;
            scaled.add(ScaledIngredientSpec.of(spec,
                    RecipeConsumption.requiredCount(spec, executions)));
        }
        return List.copyOf(scaled);
    }

    public static List<ScaledIngredientSpec> scaleIngredientSpecs(
            Recipe<?> recipe, List<IngredientSpec> specs, long executions) {
        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler == null) return scaleIngredientSpecs(specs, executions);
        List<ScaledIngredientSpec> scaled = new ArrayList<>(specs.size());
        int inputIndex = 0;
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) continue;
            scaled.add(ScaledIngredientSpec.of(spec,
                    handler.requiredIngredientCountLong(
                            recipe, spec, inputIndex++, executions)));
        }
        return List.copyOf(scaled);
    }

    public static List<ScaledIngredientSpec> scaleTerminalIngredientSpecs(
            List<IngredientSpec> specs, ItemStack output, long executions) {
        return SelfAmplifyingRecipePolicy.scaleTargetInputsLong(
                specs, output, executions);
    }

    public static List<ScaledIngredientSpec> scaleTerminalIngredientSpecs(
            Recipe<?> recipe, List<IngredientSpec> specs, ItemStack output, long executions) {
        List<ScaledIngredientSpec> scaled =
                scaleTerminalIngredientSpecs(specs, output, executions);
        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler == null) return scaled;

        List<ScaledIngredientSpec> adjusted = new ArrayList<>(scaled.size());
        int scaledIndex = 0;
        int inputIndex = 0;
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) continue;
            ScaledIngredientSpec terminalSpec = scaled.get(scaledIndex++);
            long ordinaryCount = RecipeConsumption.requiredCount(spec, executions);
            long handlerCount = handler.requiredIngredientCountLong(
                    recipe, spec, inputIndex++, executions);
            adjusted.add(handlerCount == ordinaryCount
                    ? terminalSpec
                    : new ScaledIngredientSpec(terminalSpec.ingredient(), handlerCount,
                            terminalSpec.consumption()));
        }
        return List.copyOf(adjusted);
    }

    public static boolean useDirectTerminalPlan(DirectMaterialAllocator.Result allocation,
                                         List<ScaledIngredientSpec> scaledSpecs,
                                         ItemStack output) {
        return allocation.feasible() && scaledSpecs.stream().noneMatch(spec -> spec != null
                && (spec.role() == DemandRole.DURABILITY || spec.role() == DemandRole.TRANSFORMED))
                && !SelfAmplifyingRecipePolicy.isScaledSelfAmplifying(
                        scaledSpecs, output);
    }

    /**
     * 将已完成的直接材料分配固化为终端输入图，供预览缓存和确认执行共用。
     * 该图只包含初始库存分配，不包含额外生产节点。
     */
    public static CraftPlanGraph directTerminalInputGraph(
            List<ScaledIngredientSpec> specs,
            DirectMaterialAllocator.Result allocation) {
        if (!allocation.feasible()) {
            throw new IllegalArgumentException("direct terminal allocation must be feasible");
        }
        Map<Integer, List<RootAllocation>> allocationsByIngredient = new LinkedHashMap<>();
        for (DirectMaterialAllocator.Allocation fragment : allocation.allocations()) {
            ItemStack material = fragment.material().toStack();
            MaterialKey key = MaterialKey.of(material);
            allocationsByIngredient.computeIfAbsent(
                    fragment.ingredientIndex(), ignored -> new ArrayList<>())
                    .add(new RootAllocation(
                            new MaterialSource.InitialPool(key), key, fragment.count()));
        }

        List<RootDemand> roots = new ArrayList<>();
        for (int index = 0; index < specs.size(); index++) {
            ScaledIngredientSpec spec = specs.get(index);
            if (spec == null || spec.isEmpty()) continue;
            List<RootAllocation> allocations =
                    allocationsByIngredient.getOrDefault(index, List.of());
            long allocated = allocations.stream()
                    .mapToLong(RootAllocation::quantity)
                    .reduce(0L, SaturatingLongMath::add);
            if (allocated != spec.count()) {
                throw new IllegalArgumentException(
                        "direct terminal allocation mismatch at input " + index);
            }
            roots.add(new RootDemand(
                    spec.ingredient(),
                    spec.count(),
                    0L,
                    firstDisplayStack(spec.ingredient()),
                    allocations,
                    spec.consumption().demandRole()));
        }
        // 机器已备齐材料时允许空输入图；追加终端时仍校验其执行合同。
        CraftPlanGraph graph = new CraftPlanGraph(
                CraftPlanGraph.CURRENT_VERSION,
                List.of(),
                List.of(),
                roots,
                List.of(),
                List.of());
        CraftPlanValidator.validate(graph);
        return graph;
    }

    private static ItemStack firstDisplayStack(Ingredient ingredient) {
        try {
            for (ItemStack candidate : ingredient.getItems()) {
                if (candidate != null && !candidate.isEmpty()) {
                    return candidate.copyWithCount(1);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 自定义 Ingredient 无法展开时由根需求的原始谓词继续承载语义。
        }
        return ItemStack.EMPTY;
    }

    public static List<DemandRole> nonEmptyInputRoles(List<IngredientSpec> specs) {
        return specs.stream()
                .filter(spec -> !spec.isEmpty())
                .map(IngredientSpec::role)
                .toList();
    }

    public static List<DemandRole> nonEmptyScaledInputRoles(
            List<ScaledIngredientSpec> specs) {
        return specs.stream()
                .filter(spec -> !spec.isEmpty())
                .map(ScaledIngredientSpec::role)
                .toList();
    }

    public static List<DemandRole> alignInputRoles(
            List<Ingredient> displayed, List<IngredientSpec> specs) {
        if (displayed.size() == specs.size()) {
            return specs.stream().map(spec -> spec.isEmpty()
                    ? DemandRole.CONSUMED : spec.role()).toList();
        }

        List<DemandRole> nonEmpty = nonEmptyInputRoles(specs);
        List<DemandRole> aligned = new ArrayList<>(displayed.size());
        int roleIndex = 0;
        for (Ingredient ingredient : displayed) {
            if (ingredient.isEmpty()) {
                aligned.add(DemandRole.CONSUMED);
            } else {
                aligned.add(roleIndex < nonEmpty.size()
                        ? nonEmpty.get(roleIndex++) : DemandRole.CONSUMED);
            }
        }
        return List.copyOf(aligned);
    }

    public static Map<Item, Long> consumeIngredientCount(Ingredient ingredient, long amount,
                                                  Map<Item, ? extends Number> supplied) {
        Map<Item, Long> available = new LinkedHashMap<>();
        supplied.forEach((item, count) -> {
            if (item != null && count != null) {
                available.put(item, Math.max(0L, count.longValue()));
            }
        });
        return consumeIngredientCountInPlace(ingredient, amount, available,
                Collections.emptySet());
    }

    public static Map<Item, Long> consumeIngredientCountInPlace(
            Ingredient ingredient, long amount, Map<Item, Long> available) {
        return consumeIngredientCountInPlace(
                ingredient, amount, available, Collections.emptySet());
    }

    public static Map<Item, Long> consumeIngredientCountInPlace(
            Ingredient ingredient, long amount, Map<Item, Long> available,
            Set<Item> preferred) {
        if (ingredient == null || ingredient.isEmpty() || amount <= 0) return Map.of();

        List<Item> candidates = new ArrayList<>();
        Set<Item> seen = new HashSet<>();
        for (ItemStack stack : ingredient.getItems()) {
            if (!stack.isEmpty() && seen.add(stack.getItem())) candidates.add(stack.getItem());
        }
        candidates.sort((left, right) -> Long.compare(
                available.getOrDefault(right, 0L), available.getOrDefault(left, 0L)));

        Map<Item, Long> consumed = new LinkedHashMap<>();
        long remaining = amount;
        for (Item item : candidates) {
            long stocked = Math.max(0L, available.getOrDefault(item, 0L));
            if (stocked <= 0) continue;
            long take = Math.min(remaining, stocked);
            available.put(item, stocked - take);
            consumed.put(item, take);
            remaining -= take;
            if (remaining == 0) break;
        }
        return consumed;
    }
}
