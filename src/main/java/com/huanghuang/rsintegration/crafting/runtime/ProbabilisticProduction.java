package com.huanghuang.rsintegration.crafting.runtime;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;

import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.recipe.ProductionCompletionPolicy;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Objects;

/** 每个递归目标独立计数，只在真实产物结算后增加进度。 */
public final class ProbabilisticProduction {
    private final ProductionTarget target;
    private final int maxAttempts;
    private int attempts;
    private long produced;

    public ProbabilisticProduction(ProductionTarget target, int maxAttempts) {
        this.target = Objects.requireNonNull(target, "target");
        if (maxAttempts <= 0) throw new IllegalArgumentException("attempt budget must be positive");
        this.maxAttempts = maxAttempts;
    }

    public ProductionTarget target() { return target; }
    public int attempts() { return attempts; }
    public long produced() { return produced; }
    public long remaining() { return Math.max(0L, target.quantity() - produced); }
    public int maxAttempts() { return maxAttempts; }
    public boolean complete() {
        return ProductionCompletionPolicy.TARGET_QUANTITY.isComplete(
                target.quantity(), produced, attempts, maxAttempts);
    }
    public boolean hasAttemptBudget() { return attempts < maxAttempts; }

    public void started() {
        if (!hasAttemptBudget()) throw new IllegalStateException("probabilistic attempt budget exhausted");
        attempts++;
    }

    public void published(long quantity) {
        produced = SaturatingLongMath.add(produced, quantity);
    }

    public void settle(List<ItemStack> outputs) {
        settle(outputs, List.of());
    }

    public void settle(
            List<ItemStack> outputs,
            List<CollectedOutput> reportedResources
    ) {
        settle(outputs, reportedResources, List.of());
    }

    public void settle(
            List<ItemStack> outputs,
            List<CollectedOutput> reportedResources,
            List<CollectedOutput> observedProduction
    ) {
        for (ItemStack output : outputs) {
            if (target.material() != null && MaterialMatcher.matchesOutputDeclaration(target.material(), output)) {
                produced = SaturatingLongMath.add(produced, output.getCount());
            }
        }
        for (CollectedOutput output : reportedResources) {
            addFluidProgress(output);
        }
        for (CollectedOutput output : observedProduction) {
            addFluidProgress(output);
        }
    }

    private void addFluidProgress(CollectedOutput output) {
        if (target.matchesFluid(output)) {
            produced = SaturatingLongMath.add(
                    produced, output.amount());
        }
    }
}
