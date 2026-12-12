package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import javax.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;

/**
 * 只复验最近一次整单确定性成功解。弱引用不保活目录、库存或计划；并发覆盖至多丢失一次命中。
 * 小库存必须完整相等。大库存逐一核对编译图的所有材料和库存切点；有 ANY 或标签时还须证明没有
 * 额外变体。未参与的库存由本次请求提供，绝不复用上次库存底座。
 */
final class DeterministicPlanReplay<R> {
    private volatile WeakReference<Entry<R>> latest = new WeakReference<>(null);
    private final BiFunction<R, Map<MaterialRef, Long>, R> rebase;

    private record Entry<R>(ImmutableRecipeGraph graph, List<IngredientRef> roots, Set<MaterialRef> active,
                            int maxSteps, int maxStates, R result, Map<MaterialRef, Long> smallStock,
                            MaterialRef[] materials, long[] amounts, int requiredSize) {}

    DeterministicPlanReplay(BiFunction<R, Map<MaterialRef, Long>, R> rebase) {
        this.rebase = rebase;
    }

    @Nullable
    R tryReplay(ImmutableRecipeGraph graph, List<IngredientRef> roots, Set<MaterialRef> active,
            int maxSteps, int maxStates, Map<MaterialRef, ? extends Number> stock,
            long deadline, LongSupplier clock) {
        var last = latest.get();
        if (last == null || last.graph != graph || last.maxSteps != maxSteps || last.maxStates != maxStates
                || !last.active.equals(active) || !last.roots.equals(roots)) return null;
        if (expired(deadline, clock)) return null;
        int size = stock instanceof StockViews.FrozenStockMap frozen ? frozen.estimatedSize() : stock.size();
        boolean small = size <= 512;
        if (small != (last.smallStock != null)) return null;
        if (small) return last.smallStock.equals(stock) && !expired(deadline, clock) ? last.result : null;
        if (last.requiredSize >= 0 && (size != last.requiredSize || stock.size() != last.requiredSize)) return null;
        for (int i = 0; i < last.materials.length; i++) {
            if ((i & 63) == 0 && expired(deadline, clock)) return null;
            var value = stock.get(last.materials[i]);
            if ((value == null ? 0L : Math.max(0L, value.longValue())) != last.amounts[i]) return null;
        }
        if (expired(deadline, clock)) return null;
        var base = stock instanceof StockViews.FrozenStockMap frozen ? frozen : new StockViews.LazyLongStockView(stock);
        return rebase.apply(last.result, base);
    }

    private static boolean expired(long deadline, LongSupplier clock) {
        PlanningThreadContext.throwIfCancelled();
        return deadline != Long.MAX_VALUE && clock.getAsLong() - deadline >= 0L;
    }

    void remember(ImmutableRecipeGraph graph, List<IngredientRef> roots, Set<MaterialRef> active,
                  int maxSteps, int maxStates, Map<MaterialRef, Long> stock, R result,
                  DeterministicRecipePlanner.CompilationCache compilation) {
        if (graph.hasStatefulRecipes()
                || !graph.frozenVariants().isEmpty() || !graph.coProductsByItem().isEmpty()) return;
        boolean small = StockViews.estimatedSize(stock) <= 512;
        var keys = compilation.orderMaterials();
        if (keys.isEmpty()) return;
        MaterialRef[] materials = small ? null : keys.toArray(MaterialRef[]::new);
        long[] amounts = small ? null : new long[materials.length];
        int positive = 0;
        if (!small) {
            for (int i = 0; i < materials.length; i++) {
                if ((i & 63) == 0) PlanningThreadContext.throwIfCancelled();
                amounts[i] = stock.getOrDefault(materials[i], 0L);
                if (amounts[i] > 0) positive++;
            }
            // 所有正库存键都在已核对集合内，才能排除未观察到的变体。
            if (compilation.verifyAllVariants() && (StockViews.estimatedSize(stock) != positive || stock.size() != positive)) return;
        }
        latest = new WeakReference<>(new Entry<>(graph, roots, active, maxSteps, maxStates, result,
                small ? stock : null, materials, amounts, compilation.verifyAllVariants() ? positive : -1));
    }
}
