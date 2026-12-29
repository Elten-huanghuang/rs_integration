package com.huanghuang.rsintegration.feature.pattern;

import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 阶段一只读结果：不生成可执行图，展示有界的待交付净需求。 */
public final class PatternPendingPreview {
    private static final int MAX_VISIBLE_DEMANDS = 32;

    private PatternPendingPreview() {}

    public static IntegrationDiagnostic unverified() { return IntegrationDiagnostic.patternUnsupported(); }

    public static PlanResponse root(ResourceLocation recipe, ItemStack output, int repeat,
                                    @Nullable ResourceLocation dimension, @Nullable BlockPos pos,
                                    @Nullable ItemStack base, @Nullable ItemStack clicked,
                                    @Nullable StorageReference storage, PatternBoundary boundary) {
        long count = Math.multiplyExact((long) output.getCount(), repeat);
        return response(recipe, output, repeat, dimension, pos, base, clicked, storage,
                List.of(diagnostic(boundary, count)));
    }

    public static PlanResponse result(ResourceLocation recipe, ItemStack output, int repeat,
                                      @Nullable ResourceLocation dimension, @Nullable BlockPos pos,
                                      @Nullable ItemStack base, @Nullable ItemStack clicked,
                                      @Nullable StorageReference storage, PatternStamp stamp, PureRecipePlanner.Result result) {
        var grouping = PatternDemandGroups.collect(stamp, result);
        List<IntegrationDiagnostic> diagnostics = new ArrayList<>();
        if (grouping.overflowed()) {
            diagnostics.add(IntegrationDiagnostic.patternOverflow(itemId(grouping.overflowTarget())));
        } else {
            for (var group : grouping.groups()) {
                if (diagnostics.size() == MAX_VISIBLE_DEMANDS) break;
                diagnostics.add(diagnostic(group.target(), group.amount(), false));
            }
            for (var row : grouping.unverified()) {
                if (diagnostics.size() == MAX_VISIBLE_DEMANDS) break;
                diagnostics.add(diagnostic(row.boundary().target(), row.amount(), true));
            }
            int rows = Math.addExact(grouping.groups().size(), grouping.unverified().size());
            if (rows > MAX_VISIBLE_DEMANDS) {
                diagnostics.add(IntegrationDiagnostic.patternMore(rows - MAX_VISIBLE_DEMANDS));
            }
        }
        if (diagnostics.isEmpty()) diagnostics.add(unverified());
        return response(recipe, output, repeat, dimension, pos, base, clicked, storage, diagnostics);
    }

    private static IntegrationDiagnostic diagnostic(PatternBoundary boundary, long quantity) {
        return diagnostic(boundary.target(), quantity, boundary.unknown());
    }

    private static IntegrationDiagnostic diagnostic(@Nullable PatternTarget target, long quantity, boolean unknown) {
        return IntegrationDiagnostic.patternPending(itemId(target), quantity, unknown);
    }

    private static String itemId(@Nullable PatternTarget target) {
        return target == null ? "?" : BuiltInRegistries.ITEM.getKey(target.item()).toString();
    }

    private static PlanResponse response(ResourceLocation recipe, ItemStack output, int repeat,
                                         @Nullable ResourceLocation dimension, @Nullable BlockPos pos,
                                         @Nullable ItemStack base, @Nullable ItemStack clicked,
                                         @Nullable StorageReference storage,
                                         List<IntegrationDiagnostic> diagnostics) {
        // 只有根目标卡片，没有虚构的样板父子图或库存。确认/部分准备都由既有不支持状态阻止。
        return new PlanResponse(false, "", output.copy(),
                List.of(new PlanStep(recipe, output.copy(), repeat, List.of())),
                Map.of(), List.of(), recipe.toString(), null,
                dimension == null ? null : dimension.toString(), pos == null ? 0 : pos.getX(),
                pos == null ? 0 : pos.getY(), pos == null ? 0 : pos.getZ(),
                List.of(), repeat, null, null, null, 0L, false, false, false, base, Set.of(),
                Map.of(), clicked, null, true, List.of(), Map.of(), storage, List.of(),
                PlanOutcome.UNSUPPORTED_SEMANTICS, diagnostics);
    }
}
