package com.huanghuang.rsintegration.mods.goety.magic;

import com.huanghuang.rsintegration.crafting.batch.CraftPrerequisiteChecks.TotalsContext;
import com.huanghuang.rsintegration.crafting.batch.CraftPrerequisiteChecks.TotalsResult;
import com.huanghuang.rsintegration.magic.MagicResourceKind;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import net.minecraft.world.item.crafting.Recipe;
import java.util.List;
import java.util.ArrayList;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.mods.goety.GoetySoulTotemCrafting;
import net.minecraft.world.item.crafting.CraftingRecipe;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;

/**
 * 灵魂预览的展示口径。
 *
 * <p>预览与执行共用 {@link SoulPlanPreview#estimate}，这里只负责把同一个数翻成
 * 玩家看得懂的文案，不再各自算一遍可用量——那正是「预览说够、执行拿不到」的来源。</p>
 */
public final class SoulPlanWarnings {
    private SoulPlanWarnings() {}

    /**
     * 灵魂计划提示；{@code total <= 0} 时返回 null。
     *
     * <p>可达时给出「总需求 / 后端可用 / 后端承担 / 机器与 Arca 补足」；
     * 不可达时只说总需求，因为后端量未知，显示 0 会被读成「一份都没有」。</p>
     */
    @Nullable
    public static Component describe(
            ServerPlayer player, @Nullable CraftStorageEndpoint endpoint, long total) {
        if (total <= 0) return null;
        SoulPlanPreview.Estimate estimate = SoulPlanPreview.estimate(player, endpoint, total);
        if (!estimate.reachable()) {
            return Component.translatable(
                    "rsi.goety.warn.total_ritual_souls_required",
                    String.format("%,d", total));
        }
        return Component.translatable(
                "rsi.goety.warn.soul_plan",
                String.format("%,d", total),
                String.format("%,d", estimate.authoritativeOrZero()),
                String.format("%,d", estimate.backendShare()),
                String.format("%,d", estimate.fallbackShare()));
    }

    public static TotalsResult totals(TotalsContext context) {
        List<Component> warnings = new ArrayList<>();
        var player = context.binding().player();
        var planningEndpoint = context.binding().endpoint();
        long totalGoetyRitualSouls =
                context.plannedCosts().getOrDefault(MagicResourceKind.SOUL, -1L);
        long totalGoetyTotemSouls = 0L;
        boolean insufficient = false;
        if (totalGoetyRitualSouls < 0L) {
            totalGoetyRitualSouls = 0L;
        }
        for (PlanStep step : context.steps()) {
            Recipe<?> stepRecipe = context.recipe(step);
            if (stepRecipe == null) continue;
            long executions = Math.max(1, step.batches());
            if (context.plannedCosts().getOrDefault(
                    MagicResourceKind.SOUL, -1L) < 0L) {
                long ritualCost = (long) MagicResourceCostCatalog.goetyRitualSoulCost(
                        stepRecipe) * executions;
                totalGoetyRitualSouls = SaturatingLongMath.add(
                        totalGoetyRitualSouls, ritualCost);
            }
            long totemCost = (long) (stepRecipe instanceof CraftingRecipe crafting
                    ? GoetySoulTotemCrafting.soulCostPerCraft(crafting) : 0) * executions;
            totalGoetyTotemSouls = SaturatingLongMath.add(
                    totalGoetyTotemSouls, totemCost);
        }
        if (totalGoetyRitualSouls > 0) {
            // 预览与执行共用 SoulPlanPreview，避免两边独立估算产生偏差。
            SoulPlanPreview.Estimate estimate = SoulPlanPreview.estimate(
                    player, planningEndpoint, (int) Math.min(
                            Integer.MAX_VALUE, totalGoetyRitualSouls));
            RSIntegrationMod.debug(
                    "[RSI-Goety] soul plan recipe={} class={} batches={} total={} endpoint={} source={} available={}",
                    context.recipeId(), context.binding().recipe().getClass().getName(),
                    Math.max(1, context.repeatCount()), totalGoetyRitualSouls,
                    planningEndpoint == null ? "none"
                            : planningEndpoint.session().reference()
                            .backendId().value(),
                    estimate.source(), estimate.legacyAvailable());
            Component warning = describe(
                    player, planningEndpoint, (int) Math.min(
                            Integer.MAX_VALUE, totalGoetyRitualSouls));
            if (warning != null) warnings.add(warning);
        }
        if (totalGoetyTotemSouls > 0) {
            int availableTotemSouls =
                    GoetySoulTotemCrafting.maxAvailableSouls(context.available());
            if (availableTotemSouls < totalGoetyTotemSouls) {
                insufficient = true;
                warnings.add(Component.translatable(
                        "rsi.goety.warn.totem_souls_insufficient",
                        String.format("%,d", totalGoetyTotemSouls),
                        String.format("%,d", availableTotemSouls)));
            } else {
                warnings.add(Component.translatable(
                        "rsi.goety.warn.total_totem_souls_required",
                        String.format("%,d", totalGoetyTotemSouls),
                        String.format("%,d", availableTotemSouls)));
            }
        }
        return new TotalsResult(warnings, insufficient);
    }
}
