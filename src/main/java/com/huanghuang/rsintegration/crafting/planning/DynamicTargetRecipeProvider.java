package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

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
        private static volatile List<Entry> providers = List.of();

        private Registry() {}

        private static synchronized void register(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider) {
            var updated = new ArrayList<>(providers);
            updated.add(new Entry(supports, provider));
            providers = List.copyOf(updated);
        }
    }
}
