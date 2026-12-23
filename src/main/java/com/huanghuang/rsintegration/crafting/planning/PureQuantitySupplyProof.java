package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.ResourceKind;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** 构造非负整数权重，只有所有生产者均不增重时才用库存总重量证明数量不足。 */
public final class PureQuantitySupplyProof {
    private static final int MAX_REVISITS = 64;
    private record Family(ResourceKind kind, ResourceLocation id) {
        static Family of(MaterialRef material) {
            return new Family(material.kind(), material.resourceId());
        }
    }

    private final RecipeProducerIndex producers;
    private final Runnable check;
    private final TerminalReverseRecipePolicy terminalReverse;
    private final Map<Family, Long> weights = new HashMap<>();
    private final ArrayDeque<Family> pending = new ArrayDeque<>();
    private final Set<Family> queued = new HashSet<>();
    private final Map<RecipeNode, Integer> visits = new IdentityHashMap<>();

    private PureQuantitySupplyProof(RecipeProducerIndex producers, Runnable check,
            @Nullable TerminalReverseRecipePolicy terminalReverse) {
        this.producers = producers;
        this.check = check;
        this.terminalReverse = terminalReverse;
    }

    @Nullable
    static IngredientRef findMissingRoot(Supplier<RecipeProducerIndex> producers, Map<MaterialRef, Long> stock,
            List<IngredientRef> roots, Runnable check, boolean allowUnseeded,
            @Nullable TerminalReverseRecipePolicy terminalReverse) {
        if (roots.stream().noneMatch(root -> root.role() == DemandRole.CONSUMED && root.count() > 1L)) {
            return null;
        }
        // 根端口的变换也可能向后续根返还材料，交给原搜索处理。
        for (var root : roots) {
            check.run();
            if (root.transition() != null) return null;
        }
        for (var root : roots) {
            check.run();
            if (root.role() != DemandRole.CONSUMED || root.count() <= 1L) continue;
            var proof = new PureQuantitySupplyProof(producers.get(), check, terminalReverse);
            for (var alternative : root.alternatives()) proof.raise(Family.of(alternative), 1L);
            if (!proof.close()) continue;
            var missing = proof.firstShortage(stock, roots, allowUnseeded);
            if (missing != null) return missing;
        }
        return null;
    }

    private void raise(Family family, long weight) {
        check.run();
        if (weight <= weights.getOrDefault(family, 0L)) return;
        weights.put(family, weight);
        if (queued.add(family)) pending.addLast(family);
    }

    private boolean close() {
        while (!pending.isEmpty()) {
            check.run();
            Family family = pending.removeFirst();
            queued.remove(family);
            // 替换及耐久变换的余物不在普通产出桶中，不能漏算这些供给。
            if (producers.hasTransitionOutput(family.id())) return false;
            for (var bucket : List.of(producers.producers(family.id()),
                    producers.coProductProducers(family.id()))) {
                for (var recipe : bucket) {
                    check.run();
                    if (terminalReverse != null && terminalReverse.rejects(recipe, check)) continue;
                    if (!relax(recipe)) return false;
                }
            }
        }
        // 独立重验全部约束。忽略 NBT、槽位、锁材及催化剂消耗，只会放宽可供给量。
        for (var recipe : visits.keySet()) {
            check.run();
            BigInteger consumed = BigInteger.ZERO;
            for (var input : recipe.inputs()) {
                check.run();
                if (consumed(input)) {
                    consumed = consumed.add(value(input).multiply(BigInteger.valueOf(input.count())));
                }
            }
            if (outputValue(recipe).compareTo(consumed) > 0) return false;
        }
        return true;
    }

    private boolean relax(RecipeNode recipe) {
        BigInteger output = outputValue(recipe);
        if (output.signum() == 0) return true;
        if (recipe.dynamicIdentityTargetable() || recipe.outputNbtCopy() != null
                || visits.merge(recipe, 1, Integer::sum) > MAX_REVISITS) return false;
        BigInteger count = BigInteger.ZERO;
        for (var input : recipe.inputs()) {
            check.run();
            if (consumed(input)) count = count.add(BigInteger.valueOf(input.count()));
        }
        if (count.signum() == 0) return false;
        // 给每份实耗投入分摊产物重量，每个替代项都必须覆盖该份重量。
        // 整数向上取整可能无法收敛，超额时放弃证明，绝不据此判缺料。
        BigInteger required = output.add(count).subtract(BigInteger.ONE).divide(count);
        if (required.bitLength() > 63) return false;
        for (var input : recipe.inputs()) {
            check.run();
            if (!consumed(input)) continue;
            for (var alternative : input.alternatives()) {
                raise(Family.of(alternative), required.longValue());
            }
        }
        return true;
    }

    private static boolean consumed(IngredientRef input) {
        return input.role() == DemandRole.CONSUMED && input.transition() == null;
    }

    private BigInteger outputValue(RecipeNode recipe) {
        BigInteger value = BigInteger.ZERO;
        for (var output : recipe.guaranteedOutputs().entrySet()) {
            check.run();
            value = value.add(BigInteger.valueOf(weights.getOrDefault(Family.of(output.getKey()), 0L))
                    .multiply(BigInteger.valueOf(output.getValue())));
        }
        return value;
    }

    private BigInteger value(IngredientRef input) {
        long minimum = Long.MAX_VALUE;
        for (var alternative : input.alternatives()) {
            check.run();
            minimum = Math.min(minimum, weights.getOrDefault(Family.of(alternative), 0L));
        }
        return BigInteger.valueOf(minimum);
    }

    @Nullable
    private IngredientRef firstShortage(Map<MaterialRef, Long> stock, List<IngredientRef> roots, boolean allowUnseeded) {
        BigInteger available = BigInteger.ZERO;
        if (stock instanceof StockViews.FrozenStockMap frozen && frozen.estimatedSize() > 512 && weights.size() <= 128) {
            for (var entry : weights.entrySet()) {
                check.run();
                long w = entry.getValue();
                if (w <= 0L) continue;
                Family family = entry.getKey();
                for (MaterialRef variant : frozen.variantsOf(family.kind(), family.id())) {
                    check.run();
                    Long count = stock.get(variant);
                    if (count != null && count > 0L) {
                        available = available.add(BigInteger.valueOf(w).multiply(BigInteger.valueOf(count)));
                    }
                }
            }
        } else {
            for (var entry : stock.entrySet()) {
                check.run();
                if (entry.getValue() > 0L) {
                    available = available.add(BigInteger.valueOf(weights.getOrDefault(Family.of(entry.getKey()), 0L))
                            .multiply(BigInteger.valueOf(entry.getValue())));
                }
            }
        }
        // 常规数量预检保留无种子环的诊断；只有已准备进入拆批枚举时才检查零供给。
        if (!allowUnseeded && available.signum() == 0) return null;
        // 同一套守恒权重下，所有实耗根共享库存，不能把同一份铁同时算作铁锭和铁粒。
        for (var root : roots) {
            check.run();
            if (!consumed(root)) continue;
            available = available.subtract(value(root).multiply(BigInteger.valueOf(root.count())));
            if (available.signum() < 0) return root;
        }
        return null;
    }
}
