package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.CaptureBudget;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotFoodValues.Candidate;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.sihenzhang.crockpot.base.FoodValues;
import com.sihenzhang.crockpot.recipe.CrockPotRecipes;
import com.sihenzhang.crockpot.recipe.FoodValuesDefinition;
import com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/** 主线程冻结配方和库存语义；求解只消费一次请求的快照。 */
public final class CrockPotCategoryPlanning {
    private static volatile boolean hookRegistered;

    private CrockPotCategoryPlanning() {}

    static void registerCategoryHook() {
        if (hookRegistered) return;
        hookRegistered = true;
        com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.registerCategoryProvider(
                new com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.CategoryRecipeProvider() {
                    @Override public boolean hasCategoryConstraints(Recipe<?> recipe) {
                        return CrockPotRecipeHandler.hasCategoryConstraints(recipe);
                    }
                    @Override public boolean isReady() {
                        return CrockPotFoodValues.isReady();
                    }
                    @Override
                    public List<IngredientSpec> captureFromEndpoint(
                            Recipe<?> recipe, ItemStack target, CraftStorageEndpoint endpoint,
                            ServerPlayer player, net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos) {
                        return ingredients(capture(
                                MaterialAccess.EXTERNAL, recipe, target, endpoint, player, level,
                                CrockPotInventory.planningSlots(level, pos)));
                    }
                    @Override
                    public List<IngredientSpec> captureFromStock(
                            Recipe<?> recipe, ItemStack target, Map<StackKey, Long> available,
                            net.minecraft.server.level.ServerLevel level) {
                        return ingredients(capture(recipe, target, available, level, CrockPotRecipeHandler.INPUT_SLOT_COUNT));
                    }
                });
    }

    private record Fixed(IngredientSpec spec, List<MaterialKey> options) {}
    private record Term(List<Fixed> fixed, float[] mins, float[] maxs) {}

    public static final class Context {
        private final MaterialKey target;
        private final int slots;
        private final List<Term> terms;
        private final List<Candidate> candidates;
        private final Map<MaterialKey, Integer> stock;
        private final Map<MaterialKey, float[]> values;

        private Context(MaterialKey target, int slots, List<Term> terms, List<Candidate> candidates,
                        Map<MaterialKey, Integer> stock, Map<MaterialKey, float[]> values) {
            this.target = target;
            this.slots = slots;
            this.terms = terms;
            this.candidates = candidates;
            this.stock = stock;
            this.values = values;
        }
    }

    @Nullable
    public static Context capture(MaterialAccess access, Recipe<?> recipe, @Nullable ItemStack target,
                                  @Nullable CraftStorageEndpoint endpoint, ServerPlayer player,
                                  Level level, int slots) {
        requireCaptureThread(level);
        if (endpoint == null) return null;
        var snapshot = access.snapshot(player, endpoint).snapshot().orElse(null);
        if (snapshot == null) return null;
        Map<StackKey, Long> stock = new LinkedHashMap<>();
        for (var item : snapshot.items()) {
            stock.merge(StackKey.of(item.stack(), true), Math.min(Integer.MAX_VALUE, item.amount()),
                    (a, b) -> Math.min(Integer.MAX_VALUE, a + b));
        }
        return capture(recipe, target, stock, level, slots);
    }

    @Nullable
    public static Context capture(Recipe<?> recipe, @Nullable ItemStack target, Map<StackKey, Long> available,
                                  Level level, int slots) {
        return capture(recipe, target, available, level, slots, () -> {});
    }

    @Nullable
    private static Context capture(Recipe<?> recipe, @Nullable ItemStack target, Map<StackKey, ? extends Number> available,
                                   Level level, int slots, Runnable checkpoint) {
        requireCaptureThread(level);
        if (slots <= 0 || !CrockPotFoodValues.isReady()) return null;
        ItemStack output = CrockPotRecipeHandler.declaredOutput(recipe, level.registryAccess());
        if (output.isEmpty()) return null;
        if (target != null && !target.isEmpty() && (!ItemStack.isSameItem(target, output)
                || target.hasTag() && !ItemStack.isSameItemSameTags(target, output))) return null;

        Ingredient preferred = CrockPotRecipeHandler.resolveFillerIngredient();
        var foodItems = CrockPotFoodValues.cataloguedItems(level, checkpoint);
        Map<MaterialKey, Integer> stock = new LinkedHashMap<>();
        Map<Item, List<MaterialKey>> stockByItem = new HashMap<>();
        Map<MaterialKey, float[]> values = new HashMap<>();
        List<Candidate> candidates = new ArrayList<>();
        for (var entry : available.entrySet()) {
            checkpoint.run();
            if (entry.getValue() == null || entry.getValue().longValue() <= 0) continue;
            var stackKey = entry.getKey();
            if (stackKey.item() == Items.AIR) continue;
            MaterialKey key = new MaterialKey(stackKey.item(), stackKey.tag());
            stock.put(key, (int) Math.min(Integer.MAX_VALUE, entry.getValue().longValue()));
            stockByItem.computeIfAbsent(key.item(), ignored -> new ArrayList<>()).add(key);
            if (foodItems != null && !foodItems.contains(key.item())) continue;
            ItemStack stack = key.toStack(1);
            var foodValues = captureValues(key, stack, level, values);
            if (foodValues != null) candidates.add(new Candidate(key, foodValues,
                    preferred != null && IngredientMatcher.test(preferred, stack)));
        }
        List<Term> terms = new ArrayList<>();
        for (var term : CrockPotRecipeHandler.expandRequirements(recipe)) {
            List<Fixed> fixed = new ArrayList<>();
            for (var spec : term.fixed()) {
                if (spec.isEmpty()) continue;
                // 自定义材料谓词可能依赖模组状态，匹配也须留在捕获阶段。
                var options = new LinkedHashSet<MaterialKey>();
                var displayed = spec.ingredient().getItems();
                if (spec.ingredient().getClass() == Ingredient.class) {
                    // 原版 Ingredient 只按物品匹配；实际库存仍保留每个精确标签身份。
                    for (var option : displayed) {
                        checkpoint.run();
                        options.addAll(stockByItem.getOrDefault(option.getItem(), List.of()));
                    }
                } else {
                    for (var key : stock.keySet()) {
                        checkpoint.run();
                        if (IngredientMatcher.test(spec.ingredient(), key.toStack(1))) options.add(key);
                    }
                }
                for (ItemStack option : displayed) {
                    checkpoint.run();
                    if (option.isEmpty() || !IngredientMatcher.test(spec.ingredient(), option)) continue;
                    var key = MaterialKey.of(option);
                    options.add(key);
                    if (foodItems == null || foodItems.contains(key.item())) captureValues(key, option, level, values);
                }
                fixed.add(new Fixed(spec, List.copyOf(options)));
            }
            terms.add(new Term(fixed, term.mins().clone(), term.maxs().clone()));
        }
        return new Context(MaterialKey.of(output), slots, terms, candidates, stock, values);
    }

    static List<RecipeNode> freezeDependency(
            com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry entry, ServerPlayer player,
            Map<StackKey, ? extends Number> available, CaptureBudget budget) {
        if (!(entry.recipe() instanceof CrockPotCookingRecipe recipe)) return List.of();
        var level = player.serverLevel();
        var output = CrockPotRecipeHandler.declaredOutput(recipe, level.registryAccess());
        var context = capture(recipe, output, available, level, CrockPotRecipeHandler.INPUT_SLOT_COUNT, budget::checkpoint);
        if (context == null) return List.of();
        int minimum = CrockPotRecipeHandler.getMinimumPotTier(recipe);
        var tiers = AltarBindingRegistry.getBoundMachinesForRecipe(player, entry.modType(), recipe.getId()).stream()
                .map(machine -> CrockPotRecipeHandler.machinePotLevelFromBindingKey(machine.blockKey()))
                .filter(tier -> tier >= minimum).distinct().toList();
        // 未绑定时仍投影原生支持的等级，由通用绑定检查报告机器缺失。
        var eligibleTiers = tiers.isEmpty() ? minimum == 0 ? List.of(0, 1) : List.of(minimum) : tiers;
        return freezeDependency(entry, context, output, items -> eligibleTiers.stream().allMatch(tier -> {
            budget.checkpoint();
            return matchesPreparedRecipe(recipe, items, tier, level);
        }), budget);
    }

    static List<RecipeNode> freezeDependency(
            com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry entry, Context context, ItemStack output,
            Predicate<List<ItemStack>> nativeMatch, CaptureBudget budget) {
        return solve(context, nativeMatch, budget::checkpoint, true).stream().map(plan -> {
            var node = ImmutableRecipeGraphProjector.projectRecipe(
                    entry.recipe(), output, plan.ingredients(), entry.modType().id(), entry.recipeTypeId());
            if (node == null) return null;
            return node.withOutputAndInputs(node.output(), reserveFillers(node.inputs(), plan.fixed().size()));
        }).filter(Objects::nonNull).toList();
    }

    private static List<IngredientRef> reserveFillers(List<IngredientRef> inputs, int fixed) {
        var result = new ArrayList<>(inputs);
        // 固定材料可以补产；补位由本次库存选定，只分配实物，不继续查询生产配方。
        for (int i = fixed; i < result.size(); i++) {
            var port = result.get(i);
            result.set(i, port.withPolicy(false, port.slotBinding()));
        }
        return List.copyOf(result);
    }

    /** 与发料共用原生校验：最高优先级中只允许选中项有正权重。 */
    static boolean matchesPreparedRecipe(CrockPotCookingRecipe expected, List<ItemStack> materials, int tier, Level level) {
        List<ItemStack> singleItems = new ArrayList<>(CrockPotRecipeHandler.INPUT_SLOT_COUNT);
        for (ItemStack stack : materials) {
            for (int i = 0; i < stack.getCount(); i++) {
                if (singleItems.size() >= CrockPotRecipeHandler.INPUT_SLOT_COUNT) return false;
                singleItems.add(stack.copyWithCount(1));
            }
        }
        if (singleItems.size() != CrockPotRecipeHandler.INPUT_SLOT_COUNT) return false;
        var values = FoodValues.merge(singleItems.stream()
                .map(stack -> FoodValuesDefinition.getFoodValues(stack, level)).toList());
        var wrapper = new CrockPotCookingRecipe.Wrapper(singleItems, values, tier);
        var matches = level.getRecipeManager().getRecipesFor(
                CrockPotRecipes.CROCK_POT_COOKING_RECIPE_TYPE.get(), wrapper, level);
        return guaranteesRecipe(expected, matches);
    }

    static boolean guaranteesRecipe(CrockPotCookingRecipe expected, List<CrockPotCookingRecipe> matches) {
        return matches.stream().anyMatch(candidate -> candidate.getId().equals(expected.getId()) && candidate.getWeight() > 0)
                && matches.stream().noneMatch(candidate -> !candidate.getId().equals(expected.getId())
                        && (candidate.getPriority() > expected.getPriority()
                            || candidate.getPriority() == expected.getPriority() && candidate.getWeight() > 0));
    }

    private static void requireCaptureThread(Level level) {
        var server = level.getServer();
        if (server != null && !server.isSameThread()) {
            throw new IllegalStateException("烹饪锅材料上下文必须在服务器主线程捕获");
        }
    }

    private static float[] captureValues(MaterialKey key, ItemStack stack, Level level, Map<MaterialKey, float[]> values) {
        if (!values.containsKey(key)) {
            float[] result = CrockPotFoodValues.compute(stack, level);
            values.put(key, result == null ? null : result.clone());
        }
        return values.get(key);
    }

    public record Plan(MaterialKey target, List<IngredientSpec> fixed, List<ItemStack> filler) {
        public List<IngredientSpec> ingredients() {
            List<IngredientSpec> result = new ArrayList<>(fixed);
            Map<MaterialKey, Integer> grouped = new LinkedHashMap<>();
            for (ItemStack stack : filler) grouped.merge(MaterialKey.of(stack), 1, Integer::sum);
            grouped.forEach((key, count) -> result.add(new IngredientSpec(ingredient(key.toStack(1)), count)));
            return result;
        }
    }

    static Ingredient ingredient(ItemStack stack) {
        return StrictNBTIngredient.of(stack.copyWithCount(1));
    }

    @Nullable
    public static List<IngredientSpec> ingredients(@Nullable Context context) {
        Plan plan = solve(context);
        return plan == null ? null : plan.ingredients();
    }

    @Nullable
    public static Plan solve(@Nullable Context context) {
        var plans = solve(context, items -> true, () -> {}, false);
        return plans.isEmpty() ? null : plans.get(0);
    }

    private static List<Plan> solve(@Nullable Context context, Predicate<List<ItemStack>> legal,
                                    Runnable checkpoint, boolean tryAlternatives) {
        if (context == null) return List.of();
        List<Plan> plans = new ArrayList<>();
        for (Term term : context.terms) {
            findFixed(context, term, 0, context.slots, new HashMap<>(context.stock), new ArrayList<>(),
                    new float[CrockPotRecipeHandler.CAT_COUNT], legal, checkpoint, tryAlternatives, plans);
            if (!plans.isEmpty()) break;
        }
        return List.copyOf(plans);
    }

    private static void findFixed(Context context, Term term, int index, int slots,
                                  Map<MaterialKey, Integer> remaining, List<IngredientSpec> fixed, float[] values,
                                  Predicate<List<ItemStack>> legal, Runnable checkpoint, boolean tryAlternatives,
                                  List<Plan> plans) {
        checkpoint.run();
        if (index == term.fixed().size()) {
            var fixedItems = fixed.stream().map(spec -> spec.ingredient().getItems()[0].copyWithCount(spec.count())).toList();
            CrockPotFoodValues.findFillers(values, term.mins(), term.maxs(), slots, context.candidates, remaining,
                    filler -> {
                        var items = new ArrayList<>(fixedItems);
                        items.addAll(filler);
                        if (legal.test(items)) plans.add(new Plan(context.target, List.copyOf(fixed), List.copyOf(filler)));
                        return !plans.isEmpty();
                    }, checkpoint, tryAlternatives);
            return;
        }
        Fixed requirement = term.fixed().get(index);
        IngredientSpec spec = requirement.spec();
        if (spec.count() > slots) return;
        // 先试够数的现货，再试可由纯图补产的精确变体。
        for (boolean stocked : new boolean[]{true, false}) {
            for (MaterialKey pick : requirement.options()) {
                checkpoint.run();
                int stock = remaining.getOrDefault(pick, 0);
                if ((stock >= spec.count()) != stocked) continue;
                remaining.put(pick, Math.max(0, stock - spec.count()));
                fixed.add(new IngredientSpec(ingredient(pick.toStack(1)), spec.count(), spec.consumption()));
                float[] next = values.clone();
                float[] food = context.values.get(pick);
                if (food != null) for (int c = 0; c < next.length; c++) next[c] += food[c] * spec.count();
                findFixed(context, term, index + 1, slots - spec.count(), remaining, fixed, next,
                        legal, checkpoint, tryAlternatives, plans);
                fixed.remove(fixed.size() - 1);
                remaining.put(pick, stock);
                if (!plans.isEmpty() || !tryAlternatives) return;
            }
        }
    }
}
