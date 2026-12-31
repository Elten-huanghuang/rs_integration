package com.huanghuang.rsintegration.feature.pattern;

import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 原生样板只读结果：不生成可执行图，分别展示需求、原生报告、共享外部材料核对。 */
public final class PatternPendingPreview {
    private static final int MAX_VISIBLE_DEMANDS = 32;
    private static final int MAX_VISIBLE_NATIVE_ROWS = 96;
    private static final int MAX_VISIBLE_CONFLICTS = 16;

    private PatternPendingPreview() {}

    public static IntegrationDiagnostic unverified() { return IntegrationDiagnostic.patternUnsupported(); }

    /** 根要求新制作的全部数量；根现货不参与扣减。沿用同一精确组与消费端记录。 */
    public static PatternDemandGroups.Grouping rootGrouping(PatternStamp stamp, ItemStack output, int repeat,
                                                            PatternBoundary boundary) {
        return PatternDemandGroups.collect(stamp, rootPlan(output, repeat, boundary));
    }

    public static PureRecipePlanner.Result rootPlan(ItemStack output, int repeat, PatternBoundary boundary) {
        long count = Math.multiplyExact((long) output.getCount(), repeat);
        return PureRecipePlanner.pendingFreshOutput(rootDemand(output, count, boundary), Map.of());
    }

    private static IngredientRef rootDemand(ItemStack output, long count, PatternBoundary boundary) {
        return new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(output, true)),
                count, NbtMatchMode.STACK_IDENTITY).withPatternBoundary(boundary);
    }

    public static PlanResponse root(ResourceLocation recipe, ItemStack output, int repeat,
                                    @Nullable ResourceLocation dimension, @Nullable BlockPos pos,
                                    @Nullable ItemStack base, @Nullable ItemStack clicked,
                                    @Nullable StorageReference storage, PatternBoundary boundary) {
        long count = Math.multiplyExact((long) output.getCount(), repeat);
        return response(recipe, output, repeat, dimension, pos, base, clicked, storage,
                List.of(diagnostic(boundary, count, rootDemand(output, count, boundary))));
    }

    public static PlanResponse result(ResourceLocation recipe, ItemStack output, int repeat,
                                      @Nullable ResourceLocation dimension, @Nullable BlockPos pos,
                                      @Nullable ItemStack base, @Nullable ItemStack clicked,
                                      @Nullable StorageReference storage, PatternStamp stamp, PureRecipePlanner.Result result) {
        return result(recipe, output, repeat, dimension, pos, base, clicked, storage,
                PatternDemandGroups.collect(stamp, result));
    }

    public static PlanResponse result(ResourceLocation recipe, ItemStack output, int repeat,
                                      @Nullable ResourceLocation dimension, @Nullable BlockPos pos,
                                      @Nullable ItemStack base, @Nullable ItemStack clicked,
                                      @Nullable StorageReference storage, PatternDemandGroups.Grouping grouping) {
        List<IntegrationDiagnostic> diagnostics = new ArrayList<>();
        if (grouping.overflowed()) {
            diagnostics.add(IntegrationDiagnostic.patternOverflow(itemId(grouping.overflowTarget())));
        } else {
            for (var group : grouping.groups()) {
                if (diagnostics.size() == MAX_VISIBLE_DEMANDS) break;
                diagnostics.add(IntegrationDiagnostic.patternPending(itemId(group.target()), group.amount(), false));
            }
            for (var row : grouping.unverified()) {
                if (diagnostics.size() == MAX_VISIBLE_DEMANDS) break;
                diagnostics.add(diagnostic(row.boundary(), row.amount(), row.demand()));
            }
            int rows = Math.addExact(grouping.groups().size(), grouping.unverified().size());
            if (rows > MAX_VISIBLE_DEMANDS) {
                diagnostics.add(IntegrationDiagnostic.patternMore(rows - MAX_VISIBLE_DEMANDS));
            }
        }
        if (diagnostics.isEmpty()) diagnostics.add(unverified());
        return response(recipe, output, repeat, dimension, pos, base, clicked, storage, diagnostics);
    }

    /** 原生显示汇总与真实合计取料分开。任一信息失效都不得授予执行资格。 */
    public static PlanResponse withNativeResults(PlanResponse base, PatternPreviewBatch batch) {
        requireReadOnly(base);
        var report = base.withDiagnostics(nativeDiagnostics(base, batch, false));
        var gaps = draftGaps(batch);
        return gaps.isEmpty() ? report : report.withMaterialAvailability(gaps);
    }

    /** 仅填充禁止执行的草稿。联合模拟有实测缺额时优先用它，不与子单重复相加。 */
    private static Map<IngredientKey, PlanResponse.Availability> draftGaps(PatternPreviewBatch batch) {
        Map<IngredientKey, PlanResponse.Availability> gaps = new LinkedHashMap<>();
        var stock = batch.stock();
        if (stock.status() == PatternBatchStock.Status.CONFLICT) {
            for (var entry : stock.deficits().entrySet()) {
                FrozenKey key = entry.getKey();
                IngredientKey display = conflictKey(key);
                if (display == null) continue;
                long deficit = entry.getValue();
                long available = Math.max(0L, stock.required().getOrDefault(key, deficit) - deficit);
                addGap(gaps, display, deficit, available);
                if (gaps.size() >= MAX_VISIBLE_NATIVE_ROWS) break;
            }
        } else {
            for (var entry : batch.entries()) {
                if (entry.preview().status() != NativePatternPreview.Status.MISSING) continue;
                for (var row : entry.preview().rows()) {
                    if (!row.missing() || row.toCraft() <= 0) continue;
                    // RS 已将不足量写入缺料行的 toCraft，不能再减 available，也不能计入普通待制作行。
                    IngredientKey key = row.gapKey();
                    if (key == null && !row.fluid() && row.variant().isEmpty()) {
                        var stack = new ItemStack(BuiltInRegistries.ITEM.get(row.resourceId()));
                        if (!stack.isEmpty()) key = IngredientKey.of(stack);
                    }
                    if (key != null) addGap(gaps, key, row.toCraft(), row.available());
                }
            }
        }
        return Map.copyOf(gaps);
    }

    @Nullable
    private static IngredientKey conflictKey(FrozenKey key) {
        if (key.payloadBytes() > NativePatternPreview.MAX_GAP_TAG_BYTES) return null;
        try {
            ItemStack stack = key.kind() == FrozenKey.Kind.FLUID
                    ? FluidTokenItem.token(key.fluidStack(1)) : key.itemStack(1);
            return stack.isEmpty() ? null : IngredientKey.of(stack);
        } catch (RuntimeException | LinkageError unsupportedDisplay) {
            return null;
        }
    }

    private static void addGap(Map<IngredientKey, PlanResponse.Availability> gaps, IngredientKey key,
                               long missing, long available) {
        var previous = gaps.get(key);
        if (previous != null) {
            // 各子单可能看到了同一批库存，不能重复累计可用量。
            available = Math.max(available, previous.available());
            missing = SaturatingLongMath.add(missing, previous.missingCount());
        }
        gaps.put(key, new PlanResponse.Availability(SaturatingLongMath.add(available, missing), available, missing));
    }

    /** 仅供确认服务提交经过证书核验的完整 DAG；最终许可仍由服务端决定。 */
    public static PlanResponse certifiedResponse(PlanResponse base, PatternPreviewBatch batch, PlanGraphView graph) {
        requireReadOnly(base);
        if (batch.incomplete() || batch.stock().status() != PatternBatchStock.Status.VERIFIED
                || graph == null || graph.nodes().isEmpty() || graph.hasUnresolvedDemands()) {
            throw new IllegalArgumentException("原生委托图尚不可确认");
        }
        return new PlanResponse(true, base.targetName(), base.targetResult(), List.of(),
                base.materials(), base.missing(), base.recipeId(), base.executionModTypeId(), base.executionDim(),
                base.executionPosX(), base.executionPosY(), base.executionPosZ(), base.modWarnings(),
                base.repeatCount(), base.embersCode(), base.embersAspectNames(), base.embersInputNames(), base.embersSeed(),
                base.embersCanInfer(), base.embersCodeFromCache(), base.executionMachineSupportsGui(), base.baseItem(),
                base.boundMachineTypes(), base.leftovers(), base.clickedOutput(), graph, false, base.machineCandidates(),
                base.stepIssues(), base.storageReference(), base.storageNetworks(), PlanOutcome.READY,
                nativeDiagnostics(base, batch, true));
    }

    private static List<IntegrationDiagnostic> nativeDiagnostics(PlanResponse base, PatternPreviewBatch batch,
                                                                  boolean certified) {
        var diagnostics = certified ? new ArrayList<IntegrationDiagnostic>() : new ArrayList<>(base.diagnostics());
        if (!certified && batch.initialUse() != null) {
            var sources = batch.initialUse().sources();
            if (!sources.storageNetwork()) {
                diagnostics.add(IntegrationDiagnostic.patternNetworkOnlyRequired());
            }
        }
        var network = base.storageReference();
        if (network != null) {
            diagnostics.add(IntegrationDiagnostic.patternPreviewNetwork(network.backendId().value(), network.networkId()));
        }
        var entries = batch.entries();
        int visible = Math.min(MAX_VISIBLE_DEMANDS, entries.size());
        int perGroup = Math.min(12, MAX_VISIBLE_NATIVE_ROWS / Math.max(1, visible));
        for (int i = 0; i < visible; i++) {
            var entry = entries.get(i);
            var preview = entry.preview();
            int group = i + 1;
            diagnostics.add(IntegrationDiagnostic.patternPreviewGroup(group, itemId(entry.target()), entry.amount(),
                    entry.target().tagKind().name(), preview.status().name(), preview.calculationNanos(),
                    preview.externalVerified(), certified));
            int rowCount = Math.min(perGroup, preview.rows().size());
            for (int j = 0; j < rowCount; j++) {
                var row = preview.rows().get(j);
                diagnostics.add(IntegrationDiagnostic.patternPreviewRow(group, j + 1, row.fluid(),
                        row.resourceId().toString(), row.variant(), row.available(), row.missing(), row.toCraft()));
            }
            long omitted = (long) preview.omittedRows() + preview.rows().size() - rowCount;
            if (omitted > 0L) diagnostics.add(IntegrationDiagnostic.patternPreviewRowsOmitted(group, omitted));
        }
        if (entries.size() > visible) diagnostics.add(IntegrationDiagnostic.patternMore(entries.size() - visible));

        var stock = batch.stock();
        diagnostics.add(IntegrationDiagnostic.patternPreviewStock(stock.status().name(), stock.detail().name(), certified));
        // 随身来源勾选本身不影响执行。只在真实分配过且核验过时，展示普通路线需要补入同网的数量。
        if (!certified && batch.initialUse() != null
                && batch.initialUse().sources().storageNetwork()
                && (stock.status() == PatternBatchStock.Status.VERIFIED || stock.status() == PatternBatchStock.Status.CONFLICT)) {
            int rows = 0;
            for (var line : batch.initialUse().lines().entrySet()) {
                long carried = line.getValue().amount() - stock.sameNetworkRsi().getOrDefault(line.getKey(), 0L);
                if (carried <= 0L) continue;
                if (++rows <= MAX_VISIBLE_CONFLICTS) {
                    var key = line.getKey();
                    diagnostics.add(IntegrationDiagnostic.patternCarriedInput(
                            key.resourceId().toString(), conflictTagKind(key), carried));
                }
            }
            if (rows > MAX_VISIBLE_CONFLICTS) {
                diagnostics.add(IntegrationDiagnostic.patternCarriedInputsOmitted(rows - MAX_VISIBLE_CONFLICTS));
            }
        }
        // 只有权威外部物料核验确实指出短缺时，才显示真实缺额；绝不从上面的展示行计算。
        if (stock.status() == PatternBatchStock.Status.CONFLICT) {
            int rows = 0;
            for (var deficit : stock.deficits().entrySet()) {
                if (rows == MAX_VISIBLE_CONFLICTS) break;
                FrozenKey key = deficit.getKey();
                diagnostics.add(IntegrationDiagnostic.patternPreviewConflict(++rows, key.kind() == FrozenKey.Kind.FLUID,
                        key.resourceId().toString(), conflictTagKind(key), deficit.getValue()));
            }
            if (stock.deficits().size() > rows) {
                diagnostics.add(IntegrationDiagnostic.patternPreviewConflictsOmitted(stock.deficits().size() - rows));
            }
        }
        if (batch.incomplete()) diagnostics.add(IntegrationDiagnostic.patternPreviewIncomplete());
        if (certified) diagnostics.replaceAll(row -> new IntegrationDiagnostic(
                row.code(), IntegrationDiagnostic.Severity.INFO, row.arguments()));
        return List.copyOf(diagnostics);
    }

    private static String conflictTagKind(FrozenKey key) {
        try {
            // 精确键用于账本；界面仅显示轻量标签类别。大 NBT 不为展示再复制。
            if (key.payloadBytes() > 8192) return "UNKNOWN";
            var tag = key.kind() == FrozenKey.Kind.FLUID ? key.fluidStack(1).getTag() : key.itemStack(1).getTag();
            return tag == null ? "ABSENT" : tag.isEmpty() ? "EMPTY" : "TAGGED";
        } catch (RuntimeException | LinkageError unsupportedDisplay) {
            return "UNKNOWN";
        }
    }

    /** 失败仍返回原只读结果，不把异常伪装为成功的原生计划。 */
    public static PlanResponse withFailure(PlanResponse base, IntegrationDiagnostic failure) {
        requireReadOnly(base);
        var diagnostics = new ArrayList<>(base.diagnostics());
        diagnostics.add(failure);
        return base.withDiagnostics(diagnostics);
    }

    private static void requireReadOnly(PlanResponse base) {
        if (base.success() || !base.executionBlocked() || base.outcome() != PlanOutcome.UNSUPPORTED_SEMANTICS
                || base.graph() != null || base.diagnostics().stream().noneMatch(IntegrationDiagnostic::patternReadOnly)) {
            throw new IllegalArgumentException("原生报告只可附加于已禁止执行的样板预览");
        }
    }

    private static IntegrationDiagnostic diagnostic(PatternBoundary boundary, long quantity, IngredientRef demand) {
        // 只发送材料标识，不传原始 NBT，也不把展示用的候选当作可执行目标。
        if (boundary.target() == null) {
            for (int i = 0; i < demand.alternatives().size(); i++) {
                var candidate = demand.alternatives().get(i);
                if (!PatternDependencyBoundaries.staticItem(candidate, demand.modeAt(i))) {
                    return IntegrationDiagnostic.patternUnsupportedInput(candidate.resourceId(), quantity, candidate.isFluid());
                }
            }
        }
        String id = boundary.target() == null ? demand.alternatives().get(0).resourceId().toString()
                : itemId(boundary.target());
        return switch (boundary.reason()) {
            case LOOKUP_UNVERIFIED -> IntegrationDiagnostic.patternLookupUnverified(id, quantity);
            case ACTIVE_CONSTRAINT -> IntegrationDiagnostic.patternActiveConstraint(id, quantity);
            default -> IntegrationDiagnostic.patternPending(id, quantity, boundary.unknown());
        };
    }

    private static String itemId(PatternTarget target) {
        return BuiltInRegistries.ITEM.getKey(target.item()).toString();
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
