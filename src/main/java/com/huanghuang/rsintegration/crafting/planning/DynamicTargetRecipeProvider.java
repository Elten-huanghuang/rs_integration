package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.RecipeIndex;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Function;

/** 主线程按请求目标取候选。各模组负责自己的规则，后台只得到冻结节点。 */
@FunctionalInterface
public interface DynamicTargetRecipeProvider {
    @Nullable
    Target freeze(Recipe<?> recipe, @Nullable ItemStack output, @Nullable ServerLevel level,
                  @Nullable ItemStack base);

    @Nullable
    default Target freeze(Recipe<?> recipe, @Nullable ItemStack output, @Nullable ServerLevel level) {
        return freeze(recipe, output, level, null);
    }

    /** 确认与卡片展示只需验证选中产物及其单步材料。 */
    @Nullable
    default Target freeze(Recipe<?> recipe, @Nullable ItemStack output) {
        return freeze(recipe, output, null);
    }

    record Target(ItemStack output, List<IngredientSpec> terminalInputs, List<RecipeNode> candidates) {
        public Target {
            output = output.copy();
            terminalInputs = List.copyOf(terminalInputs);
            candidates = List.copyOf(candidates);
        }

        @Override
        public ItemStack output() {
            return output.copy();
        }
    }

    /** 限制一次主线程投影及其绑定扫描；超限时整份局部图作废。 */
    final class CaptureBudget {
        private final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(100);
        private int visited;

        public void checkpoint() {
            PlanningThreadContext.throwIfCancelled();
            if (++visited > 20_000 || System.nanoTime() - deadline >= 0) throw new FreezeLimit();
        }
    }

    final class FreezeLimit extends RuntimeException {
        public FreezeLimit() {
            super(null, null, false, false);
        }
    }

    static void register(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider) {
        Registry.register(supports, provider);
    }

    /** 库存相关的候选与点选目标共用主线程冻结边界，均不写回全局配方目录。 */
    @FunctionalInterface
    interface Dependency {
        List<RecipeNode> freeze(RecipeIndex.Entry entry, ServerPlayer player,
                                Map<StackKey, ? extends Number> stock, CaptureBudget budget);
    }

    static void registerDependency(Predicate<Recipe<?>> supports, Dependency provider) {
        Registry.registerDependency(supports, provider);
    }

    @Nullable
    static Function<ResourceLocation, List<RecipeNode>> dependencyLookup(
            ServerPlayer player, Map<StackKey, ? extends Number> stock, CaptureBudget budget) {
        var providers = Registry.dependencies;
        if (providers.isEmpty()) return null;
        var index = RecipeIndex.get(player.serverLevel());
        var outputs = RecipeIndex.pureIncompatibleOutputIds(player.serverLevel());
        return id -> {
            if (!outputs.contains(id)) return List.of();
            var item = BuiltInRegistries.ITEM.getOptional(id).orElse(null);
            if (item == null) return List.of();
            List<RecipeNode> nodes = new ArrayList<>();
            for (var entry : index.getOrDefault(item, List.of())) {
                for (var registered : providers) {
                    if (registered.supports().test(entry.recipe())) {
                        budget.checkpoint();
                        for (var node : registered.provider().freeze(entry, player, stock, budget)) {
                            if (node.output().itemId().equals(id)) nodes.add(node);
                        }
                        break;
                    }
                }
            }
            return nodes;
        };
    }

    @Nullable
    static DynamicTargetRecipeProvider find(Recipe<?> recipe) {
        PlanningThreadContext.requireMainThread("动态配方目标");
        for (var entry : Registry.providers) {
            if (entry.supports().test(recipe)) return entry.provider();
        }
        return null;
    }

    final class Registry {
        private record Entry(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider) {}
        private record DependencyEntry(Predicate<Recipe<?>> supports, Dependency provider) {}
        private static volatile List<Entry> providers = List.of();
        private static volatile List<DependencyEntry> dependencies = List.of();

        private Registry() {}

        private static synchronized void register(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider) {
            var updated = new ArrayList<>(providers);
            updated.add(new Entry(supports, provider));
            providers = List.copyOf(updated);
        }

        private static synchronized void registerDependency(Predicate<Recipe<?>> supports, Dependency provider) {
            var updated = new ArrayList<>(dependencies);
            updated.add(new DependencyEntry(supports, provider));
            dependencies = List.copyOf(updated);
        }
    }
}
